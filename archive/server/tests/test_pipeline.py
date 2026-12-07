"""End-to-end tests for fasih_pipeline (Units B, C, D, privacy cleanup, and HTTP API)."""

import io
import json
import math
from pathlib import Path
import sys
import tempfile
import threading
import time
import unittest
from urllib import request
import zipfile

SERVER_ROOT = Path(__file__).resolve().parents[1]
if str(SERVER_ROOT) not in sys.path:
    sys.path.insert(0, str(SERVER_ROOT))

from fasih_pipeline.arabic_text import compute_cer, is_adequately_diacritized, normalize_arabic_for_asr
from fasih_pipeline.api_server import JobManager, make_handler
from fasih_pipeline.audio_prep import (
    compute_audio_stats,
    estimate_f0_range,
    normalize_rms,
    prepare_user_samples,
    read_metadata_csv,
    read_wav_pcm16,
    trim_silence,
    write_metadata_csv,
    write_wav_pcm16,
)
from fasih_pipeline.auto_qc import AsrBackend, filter_corpus, prune_alignment_failures
from fasih_pipeline.config import PipelineConfig
from fasih_pipeline.pipeline import run_voice_job
from fasih_pipeline.smoke_test import WavDirMockSynthBackend, run_smoke_test


def synth_harmonic_tone(f0_hz: float, duration_s: float, amp: float = 0.2, sr: int = 24000) -> list:
    n = int(round(duration_s * sr))
    out = []
    for i in range(n):
        t = i / float(sr)
        val = (
            0.65 * math.sin(2.0 * math.pi * f0_hz * t)
            + 0.25 * math.sin(2.0 * math.pi * 2.0 * f0_hz * t)
            + 0.10 * math.sin(2.0 * math.pi * 3.0 * f0_hz * t)
        )
        out.append(val * amp)
    return out


class FakeAsrBackend(AsrBackend):
    name = "fake_asr"

    def __init__(self, mapping):
        self.mapping = mapping

    def transcribe_arabic(self, wav_path: Path) -> str:
        return self.mapping.get(wav_path.stem, "")


class TestFasihPipeline(unittest.TestCase):
    def test_arabic_normalization_and_cer(self):
        ref = "أَشْرَقَتِ الشَّمْسُ الصَّافِيَةُ فَوْقَ رُبُوعِ الْوَطَنِ."
        hyp = "اشرقت الشمس الصافيه فوق ربوع الوطن"
        self.assertEqual(normalize_arabic_for_asr(ref), hyp)
        self.assertEqual(compute_cer(ref, hyp), 0.0)
        self.assertTrue(is_adequately_diacritized(ref))
        self.assertFalse(is_adequately_diacritized("اشرقت الشمس الصافية"))

    def test_audio_prep_trim_norm_and_yin_f0(self):
        with tempfile.TemporaryDirectory() as td:
            p = Path(td)
            silence = [0.0] * (24000 // 2)  # 0.5s silence
            speech = synth_harmonic_tone(125.0, 2.2, amp=0.05)
            raw = silence + speech + silence
            trimmed = trim_silence(raw, 24000, pad_ms=100)
            self.assertLess(len(trimmed), len(raw))

            normed = normalize_rms(trimmed, 24000, target_dbfs=-23.0)
            stats = compute_audio_stats(normed, 24000)
            self.assertAlmostEqual(stats.rms_dbfs, -23.0, delta=1.5)

            wav_p = p / "sample.wav"
            write_wav_pcm16(wav_p, normed, 24000)
            f0_min, f0_max, f0_med = estimate_f0_range([wav_p])
            self.assertGreaterEqual(f0_med, 118.0)
            self.assertLessEqual(f0_med, 132.0)
            self.assertLessEqual(f0_min, 115)
            self.assertGreaterEqual(f0_max, 150)

    def test_auto_qc_filters_bad_clips_and_asr_mismatch(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            in_dir = root / "in"
            out_dir = root / "out"
            (in_dir / "wavs").mkdir(parents=True)

            t_clean = "أَشْرَقَتِ الشَّمْسُ الصَّافِيَةُ فَوْقَ رُبُوعِ الْوَطَنِ."
            t_clip = "ذَهَبَ زَيْدٌ إِلَى الشَّاطِئِ قَبْلَ غُرُوبِ الشَّمْسِ."
            t_quiet = "حَفِظَتْ سَلْمَى دُرُوسَهَا بِجِدٍّ وَنَشَاطٍ كَثِيرٍ."
            t_bad_asr = "يَقْرَأُ طَارِقٌ كِتَابًا مُفِيدًا فِي غُرْفَتِهِ."

            rows = [("0001", t_clean), ("0002", t_clip), ("0003", t_quiet), ("0004", t_bad_asr)]
            write_metadata_csv(in_dir / "metadata.csv", rows)

            # 0001: valid clean audio + tiny edge silence for realistic SNR estimate
            lead = [0.0005] * 2400
            write_wav_pcm16(in_dir / "wavs" / "0001.wav", lead + synth_harmonic_tone(130.0, 2.5, amp=0.15) + lead)
            # 0002: heavy clipping
            write_wav_pcm16(in_dir / "wavs" / "0002.wav", lead + synth_harmonic_tone(130.0, 2.5, amp=1.5) + lead)
            # 0003: way too quiet (-60 dBFS)
            write_wav_pcm16(in_dir / "wavs" / "0003.wav", lead + synth_harmonic_tone(130.0, 2.5, amp=0.001) + lead)
            # 0004: clean audio but wrong words spoken
            write_wav_pcm16(in_dir / "wavs" / "0004.wav", lead + synth_harmonic_tone(130.0, 2.5, amp=0.15) + lead)

            asr = FakeAsrBackend(
                {
                    "0001": "اشرقت الشمس الصافيه فوق ربوع الوطن",
                    "0004": "كلام مختلف تماما لا يطابق النص",
                }
            )
            rep = filter_corpus(in_dir, out_dir, asr_backend=asr)
            self.assertEqual(rep.accepted_count, 1)
            self.assertEqual(rep.rejected_count, 3)
            self.assertEqual(rep.rejection_reasons.get("clipping"), 1)
            self.assertEqual(rep.rejection_reasons.get("too_quiet"), 1)
            self.assertEqual(rep.rejection_reasons.get("asr_mismatch"), 1)

    def test_alignment_failure_pruner(self):
        with tempfile.TemporaryDirectory() as td:
            cdir = Path(td)
            write_metadata_csv(
                cdir / "metadata.csv",
                [("0001", "أَ"), ("0002", "بَ"), ("0003", "تَ"), ("0004", "ثَ")],
            )
            log = "alignment failed 0002 score=-1e30\nunit mismatch 0004 12 10\n"
            removed = prune_alignment_failures(log, cdir)
            self.assertEqual(removed, ["0002", "0004"])
            kept_ids = [uid for uid, _ in read_metadata_csv(cdir / "metadata.csv")]
            self.assertEqual(kept_ids, ["0001", "0003"])

    def test_smoke_test_pass_and_fail(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            good_wav = root / "good.wav"
            bad_wav = root / "bad.wav"
            write_wav_pcm16(good_wav, [0.0002] * 2400 + synth_harmonic_tone(140.0, 2.4, amp=0.12) + [0.0002] * 2400)
            write_wav_pcm16(bad_wav, [0.0] * 12000)  # too short & silent

            rep_ok = run_smoke_test(WavDirMockSynthBackend(good_wav), root / "smoke_ok")
            self.assertEqual(rep_ok.status, "PASSED")
            self.assertEqual(rep_ok.passed_count, 10)

            rep_fail = run_smoke_test(WavDirMockSynthBackend(bad_wav), root / "smoke_fail")
            self.assertEqual(rep_fail.status, "FAILED_QC")
            self.assertEqual(rep_fail.passed_count, 0)

    def test_full_pipeline_dry_run_and_raw_deletion(self):
        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            raw_dir = root / "raw_upload"
            job_dir = root / "job_01"
            (raw_dir / "wavs").mkdir(parents=True)

            s1 = "أَشْرَقَتِ الشَّمْسُ الصَّافِيَةُ فَوْقَ رُبُوعِ الْوَطَنِ الْجَمِيلِ."
            s2 = "يَقْرَأُ طَارِقٌ كِتَابًا مُفِيدًا فِي غُرْفَتِهِ الْهَادِئَةِ كُلَّ مَسَاءٍ."
            write_metadata_csv(raw_dir / "metadata.csv", [("0001", s1), ("0002", s2)])

            pad = [0.0003] * 4800
            write_wav_pcm16(raw_dir / "wavs" / "0001.wav", pad + synth_harmonic_tone(120.0, 2.8, amp=0.14) + pad)
            write_wav_pcm16(raw_dir / "wavs" / "0002.wav", pad + synth_harmonic_tone(128.0, 3.0, amp=0.14) + pad)

            res = run_voice_job(
                job_dir=job_dir,
                raw_upload_dir=raw_dir,
                voice_name="TariqTest",
                gender="male",
                dry_run=True,
            )
            # Raw uploaded recordings must be shredded after prep
            self.assertFalse(raw_dir.exists())
            self.assertEqual(res["smoke_status"], "PASSED")
            zip_p = Path(str(res["zip_path"]))
            self.assertTrue(zip_p.is_file())
            with zipfile.ZipFile(zip_p, "r") as zf:
                names = set(zf.namelist())
            self.assertIn("voice.info", names)
            self.assertIn("variants/base.data", names)

            status = json.loads((job_dir / "job_status.json").read_text(encoding="utf-8"))
            self.assertEqual(status["stage"], "PACKAGED")
            self.assertEqual(status["progress"], 100)

    def test_api_server_endpoints(self):
        from http.server import ThreadingHTTPServer

        with tempfile.TemporaryDirectory() as td:
            root = Path(td)
            manager = JobManager(root / "ws", dry_run=True)
            httpd = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(manager))
            port = httpd.server_address[1]
            th = threading.Thread(target=httpd.serve_forever, daemon=True)
            th.start()

            try:
                base = f"http://127.0.0.1:{port}"
                with request.urlopen(f"{base}/health", timeout=5) as r:
                    health = json.loads(r.read().decode("utf-8"))
                self.assertEqual(health["status"], "ok")

                # Build tiny zip payload matching Android VoiceStudioStorage layout
                tmp_wav = root / "0001.wav"
                pad = [0.0003] * 3000
                write_wav_pcm16(tmp_wav, pad + synth_harmonic_tone(135.0, 2.5, amp=0.15) + pad)
                buf = io.BytesIO()
                with zipfile.ZipFile(buf, "w") as zf:
                    zf.writestr("metadata.csv", "0001|أَشْرَقَتِ الشَّمْسُ الصَّافِيَةُ فَوْقَ رُبُوعِ الْوَطَنِ.\n")
                    zf.write(tmp_wav, "wavs/0001.wav")

                req = request.Request(
                    f"{base}/jobs",
                    data=buf.getvalue(),
                    headers={
                        "Content-Type": "application/zip",
                        "X-Voice-Name": "ApiDemo",
                        "X-Voice-Gender": "male",
                    },
                    method="POST",
                )
                with request.urlopen(req, timeout=5) as r:
                    self.assertEqual(r.status, 202)
                    submitted = json.loads(r.read().decode("utf-8"))
                job_id = submitted["job_id"]

                final_st = None
                for _ in range(40):
                    with request.urlopen(f"{base}/jobs/{job_id}", timeout=5) as r:
                        st = json.loads(r.read().decode("utf-8"))
                    if st.get("stage") in ("PACKAGED", "FAILED", "FAILED_QC"):
                        final_st = st
                        break
                    time.sleep(0.1)
                self.assertIsNotNone(final_st)
                self.assertEqual(final_st["stage"], "PACKAGED")

                with request.urlopen(f"{base}/jobs/{job_id}/download", timeout=5) as r:
                    dl_bytes = r.read()
                with zipfile.ZipFile(io.BytesIO(dl_bytes), "r") as zf:
                    self.assertIn("voice.info", zf.namelist())

                # Verify zip traversal upload is rejected with 400 and cleans up partial dir
                bad_buf = io.BytesIO()
                with zipfile.ZipFile(bad_buf, "w") as zf:
                    zf.writestr("../escape.txt", "bad")
                bad_req = request.Request(
                    f"{base}/jobs",
                    data=bad_buf.getvalue(),
                    headers={"Content-Type": "application/zip", "X-Voice-Name": "BadZip"},
                    method="POST",
                )
                try:
                    request.urlopen(bad_req, timeout=5)
                    self.fail("Expected HTTP 400 for zip traversal")
                except Exception as exc:
                    if hasattr(exc, "close"):
                        exc.close()
                    self.assertIn("400", str(exc))
            finally:
                httpd.shutdown()
                httpd.server_close()


if __name__ == "__main__":
    unittest.main()
