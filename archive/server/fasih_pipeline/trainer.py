"""Wrapper around fasih-engine training scripts and Android voice ZIP packaging."""

from dataclasses import dataclass, asdict
import hashlib
import json
import os
from pathlib import Path
import subprocess
from typing import Dict, List, Optional
import zipfile

from .config import PipelineConfig


@dataclass
class TrainingResult:
    voice_name: str
    quality: str
    voice_dir: str
    zip_path: str
    zip_sha256: str
    zip_size_bytes: int
    f0_min_hz: int
    f0_max_hz: int
    dry_run: bool
    command: List[str]


def build_training_env(f0_min_hz: int, f0_max_hz: int, cfg: PipelineConfig) -> Dict[str, str]:
    """Builds Fasih-safe training environment variables without touching fasih-engine internals."""
    env = os.environ.copy()
    env.update(
        {
            "WORKERS": str(cfg.workers),
            "RHV_F0_MIN": str(f0_min_hz),
            "RHV_F0_MAX": str(f0_max_hz),
            "RHV_VOICED_OK": env.get("RHV_VOICED_OK", "h,Q"),
            "RHV_LF0_CLEAN": env.get("RHV_LF0_CLEAN", "1"),
            "RHV_PAU_SILENT": env.get("RHV_PAU_SILENT", "1"),
            "RHV_ALLAH": env.get("RHV_ALLAH", "1"),
            "RHV_FIX_VOICELESS": env.get("RHV_FIX_VOICELESS", "1"),
            "RHV_PAU_SCALE": env.get("RHV_PAU_SCALE", "1.0"),
        }
    )
    return env


def package_android_voice(voice_dir: Path, out_zip: Path) -> Dict[str, object]:
    """
    Packages a finished Fasih compact voice directory into {Name}_Android.zip
    matching Fasih-Android's expected layout (voice.info, voice.params, 24000/bpf.txt, variants/*).
    """
    out_zip.parent.mkdir(parents=True, exist_ok=True)
    tmp_zip = out_zip.with_suffix(".zip.tmp")

    with zipfile.ZipFile(tmp_zip, "w", zipfile.ZIP_DEFLATED) as zf:
        for path in sorted(voice_dir.rglob("*")):
            if not path.is_file():
                continue
            rel = path.relative_to(voice_dir).as_posix()
            # Keep compact/variant files; skip temporary intermediate pcm/labels if any
            if rel in ("audio.pcm", "unit_labels.txt"):
                continue
            zf.write(path, rel)

    tmp_zip.replace(out_zip)
    raw = out_zip.read_bytes()
    sha256 = hashlib.sha256(raw).hexdigest()
    return {"zip_path": str(out_zip), "sha256": sha256, "size_bytes": len(raw)}


def train_fasih_voice(
    voice_name: str,
    corpus_dir: Path,
    work_dir: Path,
    f0_min_hz: int,
    f0_max_hz: int,
    gender: str = "male",
    quality: str = "compact",
    config: Optional[PipelineConfig] = None,
    dry_run: bool = False,
) -> TrainingResult:
    """
    Executes fasih-engine's train_compact_voice.sh (or train_premium_voice.sh) with auto-calibrated
    F0 bounds and Fasih Arabic safety flags, then packages the output for Android.
    """
    cfg = config or PipelineConfig()
    engine_dir = Path(cfg.fasih_engine_dir)
    script_name = "train_premium_voice.sh" if quality == "premium" else "train_compact_voice.sh"
    script_path = engine_dir / script_name
    if not script_path.is_file():
        raise FileNotFoundError(f"Training script not found: {script_path}")

    work_dir.mkdir(parents=True, exist_ok=True)
    cmd = ["bash", str(script_path), voice_name, str(corpus_dir), str(work_dir), "Arabic", gender]
    env = build_training_env(f0_min_hz, f0_max_hz, cfg)

    voice_dir = work_dir / "voice" / voice_name
    out_zip = work_dir / f"{voice_name}_Android.zip"

    if dry_run:
        # Write deterministic placeholder structure for dry-run integration testing
        (voice_dir / "24000").mkdir(parents=True, exist_ok=True)
        (voice_dir / "variants").mkdir(parents=True, exist_ok=True)
        (voice_dir / "voice.info").write_text(
            f"name={voice_name}\nlanguage=Arabic\ngender={gender}\nformat=4\nrevision=1\n",
            encoding="utf-8",
        )
        (voice_dir / "voice.params").write_text("beta=0.300\ngain=0.7\n", encoding="utf-8")
        (voice_dir / "variants" / "gain.txt").write_text("0.7\n", encoding="utf-8")
        (voice_dir / "24000" / "bpf.txt").write_text("# dry-run\n", encoding="utf-8")
        (voice_dir / "variants" / "base.data").write_bytes(b"DRY_RUN_HTS_VOICE")
    else:
        rhv_build = Path(env.get("RHV_BUILD", str(engine_dir / "build" / "rhvoice" / "b")))
        if not rhv_build.is_dir():
            raise RuntimeError(
                f"RHVoice Linux build missing at {rhv_build}. Run 'bash unit/build_engine.sh' in {engine_dir} once."
            )
        log_path = work_dir / "train.log"
        with open(log_path, "a", encoding="utf-8") as log_f:
            proc = subprocess.run(
                cmd,
                cwd=str(engine_dir),
                env=env,
                stdout=log_f,
                stderr=subprocess.STDOUT,
                check=False,
            )
        if proc.returncode != 0:
            raise RuntimeError(f"{script_name} exited with code {proc.returncode}; check {log_path}")
        if not voice_dir.is_dir():
            raise RuntimeError(f"Expected trained voice directory missing: {voice_dir}")

    pkg_meta = package_android_voice(voice_dir, out_zip)
    res = TrainingResult(
        voice_name=voice_name,
        quality=quality,
        voice_dir=str(voice_dir),
        zip_path=str(pkg_meta["zip_path"]),
        zip_sha256=str(pkg_meta["sha256"]),
        zip_size_bytes=int(pkg_meta["size_bytes"]),
        f0_min_hz=f0_min_hz,
        f0_max_hz=f0_max_hz,
        dry_run=dry_run,
        command=cmd,
    )
    (work_dir / "training_result.json").write_text(
        json.dumps(asdict(res), ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    return res
