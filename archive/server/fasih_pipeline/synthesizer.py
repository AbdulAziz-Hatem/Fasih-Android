"""Pluggable zero-shot voice cloning corpus expansion for Fasih distillation."""

import base64
from dataclasses import dataclass, asdict
import json
from pathlib import Path
import shlex
import shutil
import subprocess
from typing import List, Optional, Sequence, Tuple
from urllib import request

from .audio_prep import (
    compute_audio_stats,
    normalize_rms,
    read_metadata_csv,
    read_wav_pcm16,
    resample_linear,
    trim_silence,
    write_metadata_csv,
    write_wav_pcm16,
)
from .config import PipelineConfig


@dataclass
class ExpansionSummary:
    backend_name: str
    reference_id: str
    requested_count: int
    generated_count: int
    failed_count: int
    corpus_dir: str


class VoiceCloneBackend:
    name: str = "base"

    def synthesize(self, ref_wav: Path, ref_text: str, target_text: str, out_wav: Path) -> None:
        raise NotImplementedError


class PassthroughDemoBackend(VoiceCloneBackend):
    """
    Offline dry-run backend: copies the clean recorded corpus itself without external GPU cloning.
    Used for integration testing and zero-GPU verification.
    """

    name = "passthrough_demo"

    def synthesize(self, ref_wav: Path, ref_text: str, target_text: str, out_wav: Path) -> None:
        out_wav.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ref_wav, out_wav)


class HttpCloneBackend(VoiceCloneBackend):
    """
    Calls an external HTTP zero-shot cloning service:
    POST JSON {ref_audio_b64, ref_text, target_text, sample_rate} -> JSON {audio_b64} or raw WAV bytes.
    """

    name = "http_clone"

    def __init__(self, endpoint_url: str, api_key: str = "", timeout_s: int = 120):
        self.endpoint_url = endpoint_url
        self.api_key = api_key
        self.timeout_s = timeout_s

    def synthesize(self, ref_wav: Path, ref_text: str, target_text: str, out_wav: Path) -> None:
        payload = json.dumps(
            {
                "ref_audio_b64": base64.b64encode(ref_wav.read_bytes()).decode("ascii"),
                "ref_text": ref_text,
                "target_text": target_text,
                "language": "ar",
                "sample_rate": 24000,
            }
        ).encode("utf-8")
        headers = {"Content-Type": "application/json"}
        if self.api_key:
            headers["Authorization"] = f"Bearer {self.api_key}"

        req = request.Request(self.endpoint_url, data=payload, headers=headers, method="POST")
        with request.urlopen(req, timeout=self.timeout_s) as resp:
            ctype = resp.headers.get("Content-Type", "")
            raw = resp.read()

        out_wav.parent.mkdir(parents=True, exist_ok=True)
        if "application/json" in ctype:
            obj = json.loads(raw.decode("utf-8"))
            wav_bytes = base64.b64decode(obj["audio_b64"])
        else:
            wav_bytes = raw
        if len(wav_bytes) <= 44:
            raise RuntimeError("Cloning endpoint returned empty WAV payload")
        out_wav.write_bytes(wav_bytes)


class CommandCloneBackend(VoiceCloneBackend):
    """Invokes a local CLI tool with {ref_wav}, {ref_text}, {target_text}, {out_wav}."""

    name = "command_clone"

    def __init__(self, command_template: str, timeout_s: int = 180):
        self.command_template = command_template
        self.timeout_s = timeout_s

    def synthesize(self, ref_wav: Path, ref_text: str, target_text: str, out_wav: Path) -> None:
        out_wav.parent.mkdir(parents=True, exist_ok=True)
        cmd = [
            part.replace("{ref_wav}", str(ref_wav))
            .replace("{ref_text}", ref_text)
            .replace("{target_text}", target_text)
            .replace("{out_wav}", str(out_wav))
            for part in shlex.split(self.command_template)
        ]
        subprocess.run(cmd, check=True, timeout=self.timeout_s)


def pick_best_reference(clean_dir: Path) -> Tuple[str, str, Path]:
    """Selects the cleanest ~4-8 second sample from the prepared user recordings."""
    rows = read_metadata_csv(clean_dir / "metadata.csv")
    best_score = -1e9
    best_item: Optional[Tuple[str, str, Path]] = None
    for uid, text in rows:
        wav_path = clean_dir / "wavs" / f"{uid}.wav"
        if not wav_path.is_file():
            continue
        samples, sr = read_wav_pcm16(wav_path)
        stats = compute_audio_stats(samples, sr)
        dur_bonus = -abs(stats.duration_s - 5.5)
        score = stats.snr_db + dur_bonus
        if score > best_score:
            best_score = score
            best_item = (uid, text, wav_path)
    if best_item is None:
        raise ValueError(f"No valid reference WAVs found in {clean_dir}")
    return best_item


def load_target_prompts(prompts_path: Path) -> List[Tuple[str, str]]:
    """Loads target diacritized corpus lines ('id|text' or one sentence per line)."""
    lines = [ln.strip() for ln in prompts_path.read_text(encoding="utf-8").splitlines() if ln.strip()]
    out: List[Tuple[str, str]] = []
    for idx, ln in enumerate(lines, 1):
        if "|" in ln:
            uid, text = ln.split("|", 1)
            out.append((uid.strip(), text.strip()))
        elif "\t" in ln:
            uid, text = ln.split("\t", 1)
            out.append((uid.strip(), text.strip()))
        else:
            out.append((f"gen_{idx:05d}", ln))
    return out


def expand_corpus(
    clean_user_dir: Path,
    target_prompts: Sequence[Tuple[str, str]],
    expanded_dir: Path,
    backend: VoiceCloneBackend,
    config: Optional[PipelineConfig] = None,
) -> ExpansionSummary:
    """
    Synthesizes an expanded corpus from the cleanest user reference sample, keeping every utterance
    resumable and normalized to 24 kHz mono PCM-16.
    """
    cfg = config or PipelineConfig()
    ref_id, ref_text, ref_wav = pick_best_reference(clean_user_dir)
    wavs_out = expanded_dir / "wavs"
    wavs_out.mkdir(parents=True, exist_ok=True)

    # In passthrough demo mode, preserve the cleaned user clips directly.
    if isinstance(backend, PassthroughDemoBackend):
        user_rows = read_metadata_csv(clean_user_dir / "metadata.csv")
        generated: List[Tuple[str, str]] = []
        for uid, text in user_rows:
            src = clean_user_dir / "wavs" / f"{uid}.wav"
            dst = wavs_out / f"{uid}.wav"
            if src.is_file():
                shutil.copy2(src, dst)
                generated.append((uid, text))
        write_metadata_csv(expanded_dir / "metadata.csv", generated)
        summary = ExpansionSummary(
            backend_name=backend.name,
            reference_id=ref_id,
            requested_count=len(user_rows),
            generated_count=len(generated),
            failed_count=len(user_rows) - len(generated),
            corpus_dir=str(expanded_dir),
        )
        (expanded_dir / "expansion_summary.json").write_text(
            json.dumps(asdict(summary), ensure_ascii=False, indent=2),
            encoding="utf-8",
        )
        return summary

    generated_rows: List[Tuple[str, str]] = []
    failed = 0
    for uid, text in target_prompts:
        out_wav = wavs_out / f"{uid}.wav"
        if out_wav.is_file() and out_wav.stat().st_size > 44:
            generated_rows.append((uid, text))
            continue
        raw_tmp = wavs_out / f"{uid}.raw.wav"
        try:
            backend.synthesize(ref_wav, ref_text, text, raw_tmp)
            samples, sr = read_wav_pcm16(raw_tmp)
            if sr != cfg.sample_rate:
                samples = resample_linear(samples, sr, cfg.sample_rate)
            samples = trim_silence(samples, cfg.sample_rate, cfg.trim_pad_ms)
            samples = normalize_rms(samples, cfg.sample_rate, cfg.target_rms_dbfs)
            write_wav_pcm16(out_wav, samples, cfg.sample_rate)
            generated_rows.append((uid, text))
        except Exception:
            failed += 1
        finally:
            if raw_tmp.exists():
                raw_tmp.unlink()

    write_metadata_csv(expanded_dir / "metadata.csv", generated_rows)
    summary = ExpansionSummary(
        backend_name=backend.name,
        reference_id=ref_id,
        requested_count=len(target_prompts),
        generated_count=len(generated_rows),
        failed_count=failed,
        corpus_dir=str(expanded_dir),
    )
    (expanded_dir / "expansion_summary.json").write_text(
        json.dumps(asdict(summary), ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    return summary
