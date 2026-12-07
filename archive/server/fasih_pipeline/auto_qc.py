"""Automated corpus cleaning (Auto-QC) via acoustic gates, Arabic ASR CER, and alignment filtering."""

from collections import Counter
from dataclasses import dataclass, asdict
import json
from pathlib import Path
import re
import shlex
import shutil
import subprocess
from typing import Dict, List, Optional, Tuple

from .arabic_text import compute_cer, is_adequately_diacritized, normalize_arabic_for_asr
from .audio_prep import compute_audio_stats, read_metadata_csv, read_wav_pcm16, write_metadata_csv
from .config import PipelineConfig


class AsrBackend:
    name: str = "base"

    def transcribe_arabic(self, wav_path: Path) -> str:
        raise NotImplementedError


class NoOpAsrBackend(AsrBackend):
    """Skips ASR transcript check (acoustic + diacritic gates still execute)."""

    name = "none"

    def transcribe_arabic(self, wav_path: Path) -> str:
        return ""


class FasterWhisperAsrBackend(AsrBackend):
    """Uses faster-whisper on Linux CPU/GPU to verify synthesized Arabic pronunciation."""

    name = "faster_whisper"

    def __init__(self, model_size: str = "small", device: str = "auto", compute_type: str = "auto"):
        from faster_whisper import WhisperModel  # type: ignore

        self._model = WhisperModel(model_size, device=device, compute_type=compute_type)

    def transcribe_arabic(self, wav_path: Path) -> str:
        segments, _ = self._model.transcribe(str(wav_path), language="ar", beam_size=3, vad_filter=True)
        return " ".join(seg.text.strip() for seg in segments).strip()


class CommandAsrBackend(AsrBackend):
    """Runs an external ASR CLI command with {wav_path} that prints transcript to stdout."""

    name = "command_asr"

    def __init__(self, command_template: str, timeout_s: int = 60):
        self.command_template = command_template
        self.timeout_s = timeout_s

    def transcribe_arabic(self, wav_path: Path) -> str:
        cmd = [part.replace("{wav_path}", str(wav_path)) for part in shlex.split(self.command_template)]
        proc = subprocess.run(cmd, check=True, capture_output=True, text=True, timeout=self.timeout_s)
        return proc.stdout.strip()


@dataclass
class QcFilterReport:
    total_checked: int
    accepted_count: int
    rejected_count: int
    rejection_reasons: Dict[str, int]
    asr_backend: str


def check_utterance(
    uid: str,
    text: str,
    wav_path: Path,
    asr_backend: Optional[AsrBackend] = None,
    config: Optional[PipelineConfig] = None,
) -> Tuple[bool, str, Dict[str, float]]:
    """Checks one (id, text, wav) item against diacritic, acoustic, pacing, and optional ASR gates."""
    cfg = config or PipelineConfig()
    if not wav_path.is_file():
        return False, "missing_wav", {}
    if not is_adequately_diacritized(text, cfg.qc_min_diacritic_ratio):
        return False, "under_diacritized_text", {}

    samples, sr = read_wav_pcm16(wav_path)
    stats = compute_audio_stats(samples, sr)
    metrics: Dict[str, float] = {
        "duration_s": round(stats.duration_s, 3),
        "rms_dbfs": round(stats.rms_dbfs, 2),
        "snr_db": round(stats.snr_db, 2),
        "peak": round(stats.peak_linear, 4),
    }

    if stats.duration_s < cfg.qc_min_duration_s:
        return False, "too_short", metrics
    if stats.duration_s > cfg.qc_max_duration_s:
        return False, "too_long", metrics
    if stats.clipped_samples > 4 or stats.peak_linear >= cfg.max_peak_linear:
        return False, "clipping", metrics
    if stats.rms_dbfs < cfg.qc_min_rms_dbfs:
        return False, "too_quiet", metrics
    if stats.rms_dbfs > cfg.qc_max_rms_dbfs:
        return False, "too_loud", metrics
    if stats.snr_db < cfg.qc_min_snr_db:
        return False, "low_snr", metrics

    base_chars = len(normalize_arabic_for_asr(text).replace(" ", ""))
    if base_chars > 0:
        sec_per_char = stats.duration_s / float(base_chars)
        metrics["sec_per_char"] = round(sec_per_char, 4)
        if sec_per_char < cfg.qc_min_sec_per_char or sec_per_char > cfg.qc_max_sec_per_char:
            return False, "abnormal_speaking_rate", metrics

    if asr_backend is not None and not isinstance(asr_backend, NoOpAsrBackend):
        hyp = asr_backend.transcribe_arabic(wav_path)
        cer = compute_cer(text, hyp)
        metrics["asr_cer"] = round(cer, 4)
        if cer > cfg.qc_max_cer:
            return False, "asr_mismatch", metrics

    return True, "accepted", metrics


def filter_corpus(
    input_dir: Path,
    output_dir: Path,
    asr_backend: Optional[AsrBackend] = None,
    config: Optional[PipelineConfig] = None,
) -> QcFilterReport:
    """Copies only utterances passing Auto-QC into output_dir and writes qc_filter_report.json."""
    cfg = config or PipelineConfig()
    asr = asr_backend or NoOpAsrBackend()
    rows = read_metadata_csv(input_dir / "metadata.csv")
    out_wavs = output_dir / "wavs"
    out_wavs.mkdir(parents=True, exist_ok=True)

    accepted_rows: List[Tuple[str, str]] = []
    reasons: Counter = Counter()

    for uid, text in rows:
        src_wav = input_dir / "wavs" / f"{uid}.wav"
        ok, reason, _ = check_utterance(uid, text, src_wav, asr_backend=asr, config=cfg)
        if ok:
            shutil.copy2(src_wav, out_wavs / f"{uid}.wav")
            accepted_rows.append((uid, text))
        else:
            reasons[reason] += 1

    write_metadata_csv(output_dir / "metadata.csv", accepted_rows)
    report = QcFilterReport(
        total_checked=len(rows),
        accepted_count=len(accepted_rows),
        rejected_count=len(rows) - len(accepted_rows),
        rejection_reasons=dict(reasons),
        asr_backend=asr.name,
    )
    (output_dir / "qc_filter_report.json").write_text(
        json.dumps(asdict(report), ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    return report


_ALIGN_FAIL_RE = re.compile(r"(?:alignment failed|unit mismatch)\s+([A-Za-z0-9_.-]+)")


def prune_alignment_failures(align_log_text: str, corpus_dir: Path) -> List[str]:
    """
    Removes utterances flagged as failed by fasih-engine's align.py/train.py logs
    (e.g. score < -1e29 or unit mismatch) so retries succeed cleanly.
    """
    bad_ids = set(_ALIGN_FAIL_RE.findall(align_log_text))
    if not bad_ids:
        return []
    meta_path = corpus_dir / "metadata.csv"
    rows = read_metadata_csv(meta_path)
    kept = [(uid, txt) for uid, txt in rows if uid not in bad_ids]
    write_metadata_csv(meta_path, kept)
    return sorted(bad_ids)
