"""Configuration models for the automated Fasih voice training pipeline."""

from dataclasses import dataclass
from pathlib import Path
import os


def default_fasih_engine_dir() -> Path:
    here = Path(__file__).resolve()
    for parent in here.parents:
        candidate = parent / "native" / "fasih-engine"
        if candidate.is_dir():
            return candidate
    return here.parents[3] / "native" / "fasih-engine"


@dataclass
class PipelineConfig:
    sample_rate: int = 24000
    target_rms_dbfs: float = -23.0
    max_peak_linear: float = 0.985
    trim_pad_ms: int = 120

    # F0 auto-calibration bounds (Hz)
    f0_abs_min: int = 55
    f0_abs_max: int = 550
    f0_pad_low_hz: int = 20
    f0_pad_high_hz: int = 30

    # Auto-QC thresholds
    qc_min_duration_s: float = 1.0
    qc_max_duration_s: float = 18.0
    qc_min_sec_per_char: float = 0.03
    qc_max_sec_per_char: float = 0.28
    qc_min_rms_dbfs: float = -40.0
    qc_max_rms_dbfs: float = -6.0
    qc_min_snr_db: float = 16.0
    qc_max_cer: float = 0.12
    qc_min_diacritic_ratio: float = 0.35

    # Smoke test thresholds
    smoke_min_duration_s: float = 0.8
    smoke_max_duration_s: float = 20.0
    smoke_max_cer: float = 0.18
    smoke_min_pass_count: int = 9  # out of 10 smoke sentences

    # Privacy & quotas
    delete_raw_after_prep: bool = True
    max_jobs_per_day: int = int(os.environ.get("FASIH_MAX_JOBS_PER_DAY", "20"))
    max_upload_mb: int = int(os.environ.get("FASIH_MAX_UPLOAD_MB", "40"))

    fasih_engine_dir: Path = default_fasih_engine_dir()
    rhvoice_lib_path: str = os.environ.get("RHVOICE_LIB", "")
    workers: int = int(os.environ.get("WORKERS", "2"))
