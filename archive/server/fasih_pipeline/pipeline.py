"""End-to-end automated voice training job orchestrator (Units B -> C -> D)."""

import argparse
from dataclasses import asdict
import json
from pathlib import Path
import shutil
import time
from typing import Dict, Optional, Sequence, Tuple

from .audio_prep import prepare_user_samples, read_metadata_csv
from .auto_qc import AsrBackend, NoOpAsrBackend, filter_corpus
from .config import PipelineConfig
from .smoke_test import (
    LibRhvoiceSynthBackend,
    TtsSynthBackend,
    WavDirMockSynthBackend,
    run_smoke_test,
)
from .synthesizer import (
    PassthroughDemoBackend,
    VoiceCloneBackend,
    expand_corpus,
    load_target_prompts,
)
from .trainer import train_fasih_voice


def _write_status(job_dir: Path, stage: str, progress: int, extra: Optional[Dict[str, object]] = None) -> None:
    payload: Dict[str, object] = {
        "stage": stage,
        "progress": progress,
        "updated_at_epoch": int(time.time()),
    }
    if extra:
        payload.update(extra)
    tmp = job_dir / "job_status.json.tmp"
    tmp.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    tmp.replace(job_dir / "job_status.json")


def prepare_rhvoice_data_dir(voice_dir: Path, engine_dir: Path, stage_dir: Path) -> Path:
    """Stages a standard RHVoice data directory from a trained Fasih compact voice output."""
    voice_name = voice_dir.name
    v_dst = stage_dir / "voices" / voice_name / "24000"
    l_dst = stage_dir / "languages"
    v_dst.mkdir(parents=True, exist_ok=True)
    l_dst.mkdir(parents=True, exist_ok=True)

    ar_src = engine_dir / "lang" / "Arabic"
    ar_link = l_dst / "Arabic"
    if not ar_link.exists() and ar_src.is_dir():
        ar_link.symlink_to(ar_src)

    for fname in ("voice.info", "voice.params"):
        src = voice_dir / fname
        if src.is_file():
            shutil.copy2(src, stage_dir / "voices" / voice_name / fname)
    bpf = voice_dir / "24000" / "bpf.txt"
    if bpf.is_file():
        shutil.copy2(bpf, v_dst / "bpf.txt")
    base_data = voice_dir / "variants" / "base.data"
    voice_data = voice_dir / "24000" / "voice.data"
    if voice_data.is_file():
        shutil.copy2(voice_data, v_dst / "voice.data")
    elif base_data.is_file():
        shutil.copy2(base_data, v_dst / "voice.data")
    ms_gain = voice_dir / "variants" / "ms_gain.txt"
    if ms_gain.is_file():
        shutil.copy2(ms_gain, v_dst / "ms_gain.txt")
    return stage_dir


def run_voice_job(
    job_dir: Path,
    raw_upload_dir: Path,
    voice_name: str,
    gender: str = "male",
    quality: str = "compact",
    target_prompts_path: Optional[Path] = None,
    clone_backend: Optional[VoiceCloneBackend] = None,
    asr_backend: Optional[AsrBackend] = None,
    synth_backend: Optional[TtsSynthBackend] = None,
    config: Optional[PipelineConfig] = None,
    dry_run: bool = False,
) -> Dict[str, object]:
    """
    Runs Units B -> C -> D on a raw uploaded voice studio folder and returns final job report.
    Automatically deletes raw_upload_dir after preparation/expansion to honor privacy rules.
    """
    cfg = config or PipelineConfig()
    job_dir.mkdir(parents=True, exist_ok=True)
    clean_user_dir = job_dir / "01_clean_user"
    expanded_dir = job_dir / "02_expanded"
    qc_dir = job_dir / "03_qc_corpus"
    train_work_dir = job_dir / "04_train_work"
    smoke_dir = job_dir / "05_smoke"

    clone = clone_backend or PassthroughDemoBackend()
    asr = asr_backend or NoOpAsrBackend()

    try:
        # Unit B.1: Prepare user samples & auto-calibrate F0
        _write_status(job_dir, "PREPARING", 10)
        prep_summary = prepare_user_samples(raw_upload_dir, clean_user_dir, cfg)

        # Unit B.2: Expand corpus via pluggable zero-shot cloning backend
        _write_status(
            job_dir,
            "EXPANDING",
            30,
            {"f0_min_hz": prep_summary.f0_min_hz, "f0_max_hz": prep_summary.f0_max_hz},
        )
        if target_prompts_path is not None and target_prompts_path.is_file():
            prompts: Sequence[Tuple[str, str]] = load_target_prompts(target_prompts_path)
        else:
            prompts = read_metadata_csv(clean_user_dir / "metadata.csv")
        exp_summary = expand_corpus(clean_user_dir, prompts, expanded_dir, clone, cfg)
    finally:
        # Privacy by design: shred raw biometric recordings immediately after clean prep/expansion
        if cfg.delete_raw_after_prep and raw_upload_dir.exists():
            shutil.rmtree(raw_upload_dir, ignore_errors=True)

    # Unit B.3: Automated Auto-QC filter
    _write_status(job_dir, "FILTERING", 50)
    qc_report = filter_corpus(expanded_dir, qc_dir, asr_backend=asr, config=cfg)
    if qc_report.accepted_count == 0:
        _write_status(job_dir, "FAILED_QC", 100, {"error": "No utterances passed Auto-QC", "qc": asdict(qc_report)})
        raise RuntimeError("No utterances passed Auto-QC")

    # Unit C: Run fasih-engine training script + Android ZIP packager
    _write_status(job_dir, "TRAINING", 65)
    train_res = train_fasih_voice(
        voice_name=voice_name,
        corpus_dir=qc_dir,
        work_dir=train_work_dir,
        f0_min_hz=prep_summary.f0_min_hz,
        f0_max_hz=prep_summary.f0_max_hz,
        gender=gender,
        quality=quality,
        config=cfg,
        dry_run=dry_run,
    )

    # Unit D: Automated post-train smoke test on 10 hard Arabic sentences
    _write_status(job_dir, "SMOKE_TESTING", 85)
    if synth_backend is not None:
        smoke_synth = synth_backend
    elif dry_run:
        # Use first clean WAV as deterministic dry-run audio verification signal
        first_wav = sorted((qc_dir / "wavs").glob("*.wav"))[0]
        smoke_synth = WavDirMockSynthBackend(first_wav)
    else:
        rhv_lib = Path(cfg.rhvoice_lib_path) if cfg.rhvoice_lib_path else (
            cfg.fasih_engine_dir / "build" / "rhvoice" / "b" / "src" / "lib" / "libRHVoice.so"
        )
        staged_data = prepare_rhvoice_data_dir(Path(train_res.voice_dir), cfg.fasih_engine_dir, smoke_dir / "rhv_data")
        smoke_synth = LibRhvoiceSynthBackend(rhv_lib, staged_data, voice_name, cfg.fasih_engine_dir)

    smoke_report = run_smoke_test(smoke_synth, smoke_dir, asr_backend=asr, config=cfg)
    final_stage = "PACKAGED" if smoke_report.status == "PASSED" else "FAILED_QC"

    final_payload: Dict[str, object] = {
        "voice_name": voice_name,
        "quality": quality,
        "f0_min_hz": prep_summary.f0_min_hz,
        "f0_max_hz": prep_summary.f0_max_hz,
        "prep": asdict(prep_summary),
        "expansion": asdict(exp_summary),
        "auto_qc": asdict(qc_report),
        "training": asdict(train_res),
        "smoke_status": smoke_report.status,
        "smoke_passed": f"{smoke_report.passed_count}/{smoke_report.total_count}",
        "zip_path": train_res.zip_path if smoke_report.status == "PASSED" else "",
        "zip_sha256": train_res.zip_sha256 if smoke_report.status == "PASSED" else "",
    }
    _write_status(job_dir, final_stage, 100, final_payload)
    return final_payload


def main() -> None:
    parser = argparse.ArgumentParser(description="Run Fasih automated server voice training pipeline.")
    parser.add_argument("--raw-dir", required=True, type=Path, help="Folder with metadata.csv + wavs/")
    parser.add_argument("--job-dir", required=True, type=Path, help="Working/output directory for this job")
    parser.add_argument("--name", required=True, help="Latin voice name (e.g. Tariq)")
    parser.add_argument("--gender", choices=("male", "female"), default="male")
    parser.add_argument("--quality", choices=("compact", "premium"), default="compact")
    parser.add_argument("--prompts", type=Path, default=None, help="Target diacritized prompts TSV/CSV")
    parser.add_argument("--dry-run", action="store_true", help="Run full pipeline without invoking native C++ build")
    args = parser.parse_args()

    res = run_voice_job(
        job_dir=args.job_dir,
        raw_upload_dir=args.raw_dir,
        voice_name=args.name,
        gender=args.gender,
        quality=args.quality,
        target_prompts_path=args.prompts,
        dry_run=args.dry_run,
    )
    print(json.dumps(res, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
