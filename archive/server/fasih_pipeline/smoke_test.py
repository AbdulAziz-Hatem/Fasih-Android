"""Post-training automated voice acceptance gate (10 challenging Arabic sentences)."""

from ctypes import (
    CDLL,
    CFUNCTYPE,
    POINTER,
    Structure,
    byref,
    c_char_p,
    c_double,
    c_int,
    c_short,
    c_uint,
    c_void_p,
)
from dataclasses import dataclass, asdict
import json
from pathlib import Path
import shutil
import tempfile
from typing import Dict, List, Optional

from .arabic_text import compute_cer, prepare_for_engine
from .audio_prep import compute_audio_stats, read_wav_pcm16, write_wav_pcm16
from .auto_qc import AsrBackend, NoOpAsrBackend
from .config import PipelineConfig


SMOKE_TEST_SENTENCES: List[Dict[str, str]] = [
    {"id": "smoke_01", "text": "ثَلَاثُ سَاعَاتٍ وَخَمْسَ عَشْرَةَ دَقِيقَةً فِي الطَّرِيقِ."},
    {"id": "smoke_02", "text": "الْيَوْمُ السَّابِعُ مِنْ شَهْرِ دِيسَمْبِرَ أَلْفَانِ وَسِتَّةٌ وَعِشْرُونَ."},
    {"id": "smoke_03", "text": "ظَلَّ الضَّابِطُ يَرْقُبُ الصَّحْرَاءَ الطَّوِيلَةَ بِقُوَّةٍ وَصَبْرٍ."},
    {"id": "smoke_04", "text": "هَذِهِ هِيَ الْأَسْئِلَةُ الْمُهِمَّةُ وَالْهَدَفُ الْهَادِئُ."},
    {"id": "smoke_05", "text": "أَشْرَقَتِ الشَّمْسُ وَطَلَعَ الْقَمَرُ فَوْقَ الشَّاطِئِ بِشِدَّةٍ."},
    {"id": "smoke_06", "text": "هَذِهِ مَدِينَةٌ كَبِيرَةٌ وَجَمِيلَةٌ وَهَادِئَةٌ."},
    {"id": "smoke_07", "text": "مِنَ الصَّبْرِ وَالتَّعَاوُنِ يَتَحَقَّقُ النَّجَاحُ فِي الْعَمَلِ."},
    {"id": "smoke_08", "text": "كَتَبَ طَارِقٌ قِصَّةً قَصِيرَةً وَتَأَكَّدَ مِنْ دِقَّتِهَا."},
    {"id": "smoke_09", "text": "خَرَجَ حَسَنٌ عِنْدَ الْغُرُوبِ بِخُطًى ثَابِتَةٍ وَعَزْمٍ."},
    {"id": "smoke_10", "text": "هَلْ يَعْمَلُ هَذَا الصَّوْتُ بِوُضُوحٍ وَسُرْعَةٍ؟"},
]


class TtsSynthBackend:
    def synthesize_to_wav(self, text: str, out_wav: Path) -> None:
        raise NotImplementedError


class LibRhvoiceSynthBackend(TtsSynthBackend):
    """Synthesizes Arabic sentences directly via Fasih's compiled libRHVoice.so."""

    def __init__(self, lib_path: Path, data_dir: Path, voice_name: str, fasih_engine_dir: Optional[Path] = None):
        self.fasih_engine_dir = fasih_engine_dir
        self.voice_name = voice_name
        self._lib = CDLL(str(lib_path))

        SR_CB = CFUNCTYPE(c_int, c_int, c_void_p)
        SPEECH_CB = CFUNCTYPE(c_int, POINTER(c_short), c_uint, c_void_p)
        MARK_CB = CFUNCTYPE(c_int, c_char_p, c_void_p)
        WORD_CB = CFUNCTYPE(c_int, c_uint, c_uint, c_void_p)
        AUDIO_CB = CFUNCTYPE(c_int, c_char_p, c_void_p)
        DONE_CB = CFUNCTYPE(None, c_void_p)

        class Callbacks(Structure):
            _fields_ = [
                ("set_sample_rate", SR_CB),
                ("play_speech", SPEECH_CB),
                ("process_mark", MARK_CB),
                ("word_starts", WORD_CB),
                ("word_ends", WORD_CB),
                ("sentence_starts", WORD_CB),
                ("sentence_ends", WORD_CB),
                ("play_audio", AUDIO_CB),
                ("done", DONE_CB),
            ]

        class Init(Structure):
            _fields_ = [
                ("data_path", c_char_p),
                ("config_path", c_char_p),
                ("resource_paths", POINTER(c_char_p)),
                ("callbacks", Callbacks),
                ("options", c_uint),
            ]

        class Params(Structure):
            _fields_ = [
                ("voice_profile", c_char_p),
                ("absolute_rate", c_double),
                ("absolute_pitch", c_double),
                ("absolute_volume", c_double),
                ("relative_rate", c_double),
                ("relative_pitch", c_double),
                ("relative_volume", c_double),
                ("punctuation_mode", c_int),
                ("punctuation_list", c_char_p),
                ("capitals_mode", c_int),
                ("flags", c_int),
            ]

        self._Params = Params
        self._lib.RHVoice_new_tts_engine.argtypes = (POINTER(Init),)
        self._lib.RHVoice_new_tts_engine.restype = c_void_p
        self._lib.RHVoice_new_message.argtypes = (c_void_p, c_char_p, c_uint, c_int, POINTER(Params), c_void_p)
        self._lib.RHVoice_new_message.restype = c_void_p
        self._lib.RHVoice_speak.argtypes = (c_void_p,)
        self._lib.RHVoice_delete_message.argtypes = (c_void_p,)

        self._samples: List[float] = []
        self._sr = 24000

        def on_sr(sr, _ud):
            self._sr = int(sr)
            return 1

        def on_speech(samples_ptr, count, _ud):
            inv = 1.0 / 32768.0
            for idx in range(int(count)):
                self._samples.append(samples_ptr[idx] * inv)
            return 1

        self._cbs = Callbacks(
            SR_CB(on_sr),
            SPEECH_CB(on_speech),
            MARK_CB(lambda *_: 1),
            WORD_CB(lambda *_: 1),
            WORD_CB(lambda *_: 1),
            WORD_CB(lambda *_: 1),
            WORD_CB(lambda *_: 1),
            AUDIO_CB(lambda *_: 1),
            DONE_CB(lambda *_: None),
        )
        cfg_dir = tempfile.mkdtemp(prefix="rhv_cfg_")
        init_struct = Init(
            str(data_dir).encode("utf-8"),
            cfg_dir.encode("utf-8"),
            (c_char_p * 1)(None),
            self._cbs,
            0,
        )
        self._eng = self._lib.RHVoice_new_tts_engine(byref(init_struct))
        if not self._eng:
            raise RuntimeError("Failed to initialize libRHVoice engine for smoke test")

    def synthesize_to_wav(self, text: str, out_wav: Path) -> None:
        self._samples.clear()
        prepared = prepare_for_engine(text, self.fasih_engine_dir)
        payload = prepared.encode("utf-8")
        params = self._Params(self.voice_name.encode("utf-8"), 0, 0, 0, 1, 1, 1, 0, None, 0, 0)
        msg = self._lib.RHVoice_new_message(self._eng, payload, len(payload), 0, byref(params), None)
        if not msg:
            raise RuntimeError("RHVoice_new_message failed")
        try:
            self._lib.RHVoice_speak(msg)
        finally:
            self._lib.RHVoice_delete_message(msg)
        write_wav_pcm16(out_wav, self._samples, self._sr)


class WavDirMockSynthBackend(TtsSynthBackend):
    """Test/dry-run backend mapping smoke IDs or fallback wavs into output directory."""

    def __init__(self, source_wav: Path):
        self.source_wav = source_wav

    def synthesize_to_wav(self, text: str, out_wav: Path) -> None:
        out_wav.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(self.source_wav, out_wav)


@dataclass
class SmokeItemResult:
    id: str
    passed: bool
    reason: str
    duration_s: float
    rms_dbfs: float
    peak_linear: float
    asr_cer: Optional[float] = None


@dataclass
class SmokeTestReport:
    status: str  # "PASSED" or "FAILED_QC"
    passed_count: int
    total_count: int
    asr_backend: str
    items: List[SmokeItemResult]


def run_smoke_test(
    synth_backend: TtsSynthBackend,
    out_dir: Path,
    asr_backend: Optional[AsrBackend] = None,
    config: Optional[PipelineConfig] = None,
) -> SmokeTestReport:
    """
    Synthesizes the 10 hard Arabic reference sentences and verifies duration, loudness,
    clipping safety, and optional ASR intelligibility before releasing a voice.
    """
    cfg = config or PipelineConfig()
    asr = asr_backend or NoOpAsrBackend()
    wavs_dir = out_dir / "smoke_wavs"
    wavs_dir.mkdir(parents=True, exist_ok=True)

    results: List[SmokeItemResult] = []
    passed_count = 0

    for item in SMOKE_TEST_SENTENCES:
        sid = item["id"]
        text = item["text"]
        wav_path = wavs_dir / f"{sid}.wav"
        try:
            synth_backend.synthesize_to_wav(text, wav_path)
            samples, sr = read_wav_pcm16(wav_path)
            stats = compute_audio_stats(samples, sr)
        except Exception as exc:
            results.append(SmokeItemResult(sid, False, f"synth_error:{exc}", 0.0, -100.0, 0.0))
            continue

        reason = "ok"
        ok = True
        cer_val: Optional[float] = None

        if stats.duration_s < cfg.smoke_min_duration_s:
            ok, reason = False, "too_short"
        elif stats.duration_s > cfg.smoke_max_duration_s:
            ok, reason = False, "too_long"
        elif stats.clipped_samples > 4 or stats.peak_linear >= cfg.max_peak_linear:
            ok, reason = False, "clipping"
        elif stats.rms_dbfs < -42.0 or stats.rms_dbfs > -6.0:
            ok, reason = False, "bad_loudness"
        elif not isinstance(asr, NoOpAsrBackend):
            hyp = asr.transcribe_arabic(wav_path)
            cer_val = round(compute_cer(text, hyp), 4)
            if cer_val > cfg.smoke_max_cer:
                ok, reason = False, "asr_unintelligible"

        if ok:
            passed_count += 1
        results.append(
            SmokeItemResult(
                id=sid,
                passed=ok,
                reason=reason,
                duration_s=round(stats.duration_s, 3),
                rms_dbfs=round(stats.rms_dbfs, 2),
                peak_linear=round(stats.peak_linear, 4),
                asr_cer=cer_val,
            )
        )

    overall = "PASSED" if passed_count >= cfg.smoke_min_pass_count else "FAILED_QC"
    report = SmokeTestReport(
        status=overall,
        passed_count=passed_count,
        total_count=len(SMOKE_TEST_SENTENCES),
        asr_backend=asr.name,
        items=results,
    )
    (out_dir / "smoke_test_report.json").write_text(
        json.dumps(
            {
                "status": report.status,
                "passed_count": report.passed_count,
                "total_count": report.total_count,
                "asr_backend": report.asr_backend,
                "items": [asdict(x) for x in report.items],
            },
            ensure_ascii=False,
            indent=2,
        ),
        encoding="utf-8",
    )
    return report
