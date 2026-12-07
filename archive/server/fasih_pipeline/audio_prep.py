"""Audio preparation, DSP metrics, silence trimming, normalization, and auto F0 calibration."""

from array import array
from dataclasses import dataclass, asdict
import json
import math
from pathlib import Path
import sys
from typing import Iterable, List, Optional, Sequence, Tuple
import wave

from .config import PipelineConfig


@dataclass
class AudioStats:
    duration_s: float
    active_speech_s: float
    rms_dbfs: float
    noise_dbfs: float
    snr_db: float
    peak_linear: float
    clipped_samples: int


@dataclass
class PreparedSampleSummary:
    accepted_count: int
    skipped_count: int
    total_duration_s: float
    f0_min_hz: int
    f0_max_hz: int
    f0_median_hz: float
    corpus_dir: str


def read_wav_pcm16(path: Path) -> Tuple[List[float], int]:
    """Reads a WAV file (16-bit PCM mono/stereo) into normalized floats in [-1.0, 1.0]."""
    try:
        import soundfile as sf  # type: ignore

        data, sr = sf.read(str(path), dtype="float32", always_2d=False)
        if getattr(data, "ndim", 1) > 1:
            data = data.mean(axis=1)
        return [float(v) for v in data], int(sr)
    except ImportError:
        pass

    with wave.open(str(path), "rb") as wf:
        nch = wf.getnchannels()
        sw = wf.getsampwidth()
        sr = wf.getframerate()
        nframes = wf.getnframes()
        raw = wf.readframes(nframes)

    if sw != 2:
        raise ValueError(f"Unsupported sample width {sw * 8} bits in {path}; install soundfile for non-PCM16.")

    arr = array("h")
    arr.frombytes(raw)
    if sys.byteorder != "little":
        arr.byteswap()

    inv = 1.0 / 32768.0
    if nch == 1:
        return [v * inv for v in arr], sr

    out: List[float] = []
    for i in range(0, len(arr) - nch + 1, nch):
        out.append((sum(arr[i : i + nch]) / float(nch)) * inv)
    return out, sr


def write_wav_pcm16(path: Path, samples: Sequence[float], sample_rate: int = 24000) -> None:
    """Atomically writes normalized floats [-1, 1] as 16-bit mono PCM WAV."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".wav.tmp")

    arr = array("h")
    for s in samples:
        clamped = max(-1.0, min(0.999969, float(s)))
        arr.append(int(round(clamped * 32767.0)))
    if sys.byteorder != "little":
        arr.byteswap()

    with wave.open(str(tmp), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(int(sample_rate))
        wf.writeframes(arr.tobytes())
    tmp.replace(path)


def resample_linear(samples: Sequence[float], src_sr: int, dst_sr: int) -> List[float]:
    """Resamples audio using soxr if available, else linear interpolation."""
    if src_sr == dst_sr or not samples:
        return list(samples)
    try:
        import numpy as np  # type: ignore
        import soxr  # type: ignore

        y = soxr.resample(np.asarray(samples, dtype=np.float32), src_sr, dst_sr, "VHQ")
        return [float(v) for v in y]
    except ImportError:
        pass

    ratio = dst_sr / float(src_sr)
    out_len = max(1, int(round(len(samples) * ratio)))
    n_src = len(samples)
    out: List[float] = []
    for i in range(out_len):
        pos = i / ratio
        idx = int(pos)
        frac = pos - idx
        if idx + 1 < n_src:
            out.append(samples[idx] * (1.0 - frac) + samples[idx + 1] * frac)
        else:
            out.append(samples[min(idx, n_src - 1)])
    return out


def to_dbfs(rms: float) -> float:
    if rms <= 1e-9:
        return -100.0
    return max(-100.0, 20.0 * math.log10(rms))


def _frame_rms_dbfs(samples: Sequence[float], sample_rate: int, frame_ms: int = 20) -> Tuple[List[float], int]:
    frame_len = max(1, (sample_rate * frame_ms) // 1000)
    n_frames = len(samples) // frame_len
    if n_frames == 0 and samples:
        n_frames = 1
        frame_len = len(samples)
    db: List[float] = []
    for f in range(n_frames):
        s0 = f * frame_len
        s1 = min(len(samples), s0 + frame_len)
        sq = sum(x * x for x in samples[s0:s1])
        db.append(to_dbfs(math.sqrt(sq / float(max(1, s1 - s0)))))
    return db, frame_len


def _percentile(sorted_vals: Sequence[float], p: float) -> float:
    if not sorted_vals:
        return -100.0
    idx = int(math.floor(p * (len(sorted_vals) - 1)))
    idx = max(0, min(len(sorted_vals) - 1, idx))
    return float(sorted_vals[idx])


def _estimate_noise_floor_dbfs(frame_db: Sequence[float], cap_dbfs: float) -> float:
    sorted_db = sorted(frame_db)
    if not sorted_db:
        return -100.0
    first_non_zero = 0
    while first_non_zero < len(sorted_db) and sorted_db[first_non_zero] <= -92.0:
        first_non_zero += 1
    start = first_non_zero if first_non_zero < len(sorted_db) else 0
    avail = len(sorted_db) - start
    noise_idx = start + min(avail - 1, max(0, min(2, avail // 20)))
    return min(cap_dbfs, sorted_db[noise_idx])


def compute_audio_stats(samples: Sequence[float], sample_rate: int = 24000) -> AudioStats:
    """Computes duration, active speech RMS, ambient noise estimate, SNR, and clipping count."""
    if not samples:
        return AudioStats(0.0, 0.0, -100.0, -100.0, 0.0, 0.0, 0)

    duration_s = len(samples) / float(sample_rate)
    peak = 0.0
    clipped = 0
    for x in samples:
        ax = abs(x)
        if ax > peak:
            peak = ax
        if ax >= 0.985:
            clipped += 1

    frame_db, frame_len = _frame_rms_dbfs(samples, sample_rate, 20)
    noise_dbfs = _estimate_noise_floor_dbfs(frame_db, -10.0)
    gate_db = max(-42.0, min(-34.0, noise_dbfs + 8.0))

    active_sq = 0.0
    active_count = 0
    active_frames = 0
    for f_idx, db in enumerate(frame_db):
        if db >= gate_db:
            active_frames += 1
            s0 = f_idx * frame_len
            s1 = min(len(samples), s0 + frame_len)
            active_sq += sum(x * x for x in samples[s0:s1])
            active_count += (s1 - s0)

    active_s = (active_frames * frame_len) / float(sample_rate)
    rms_dbfs = to_dbfs(math.sqrt(active_sq / float(active_count))) if active_count > 0 else -100.0
    snr_db = rms_dbfs - noise_dbfs
    return AudioStats(
        duration_s=duration_s,
        active_speech_s=active_s,
        rms_dbfs=rms_dbfs,
        noise_dbfs=noise_dbfs,
        snr_db=snr_db,
        peak_linear=peak,
        clipped_samples=clipped,
    )


def trim_silence(samples: Sequence[float], sample_rate: int = 24000, pad_ms: int = 120) -> List[float]:
    """Trims excessive leading/trailing silence while retaining pad_ms edges."""
    if not samples:
        return []
    frame_db, frame_len = _frame_rms_dbfs(samples, sample_rate, 20)
    noise_dbfs = _estimate_noise_floor_dbfs(frame_db, -15.0)
    gate_db = max(-45.0, min(-35.0, noise_dbfs + 6.0))

    first = -1
    last = -1
    for i, db in enumerate(frame_db):
        if db >= gate_db:
            if first == -1:
                first = i
            last = i
    if first == -1:
        return list(samples)

    pad_samples = (sample_rate * pad_ms) // 1000
    s0 = max(0, first * frame_len - pad_samples)
    s1 = min(len(samples), (last + 1) * frame_len + pad_samples)
    return list(samples[s0:s1])


def normalize_rms(
    samples: Sequence[float],
    sample_rate: int = 24000,
    target_dbfs: float = -23.0,
    peak_limit: float = 0.95,
) -> List[float]:
    """Normalizes active speech RMS toward target_dbfs without exceeding peak_limit."""
    if not samples:
        return []
    stats = compute_audio_stats(samples, sample_rate)
    if stats.rms_dbfs <= -80.0 or stats.peak_linear <= 1e-6:
        return list(samples)
    gain = 10.0 ** ((target_dbfs - stats.rms_dbfs) / 20.0)
    max_safe_gain = peak_limit / stats.peak_linear
    gain = min(gain, max_safe_gain)
    return [max(-1.0, min(1.0, x * gain)) for x in samples]


def _yin_f0_pure_python(samples: Sequence[float], sample_rate: int = 24000) -> List[float]:
    """Lightweight YIN pitch estimator over 40 ms windows (pure Python fallback when pyworld is absent)."""
    win_len = (sample_rate * 40) // 1000
    hop_len = (sample_rate * 40) // 1000
    min_lag = max(2, sample_rate // 450)
    max_lag = min(win_len // 2, sample_rate // 55)
    if max_lag <= min_lag + 2 or len(samples) < win_len:
        return []

    f0s: List[float] = []
    for start in range(0, len(samples) - win_len + 1, hop_len):
        frame = samples[start : start + win_len]
        rms = math.sqrt(sum(x * x for x in frame) / float(win_len))
        if rms < 0.015:
            continue

        half = win_len // 2
        d = [0.0] * (max_lag + 1)
        for tau in range(1, max_lag + 1):
            acc = 0.0
            for j in range(half):
                diff = frame[j] - frame[j + tau]
                acc += diff * diff
            d[tau] = acc

        cmndf = [1.0] * (max_lag + 1)
        running = 0.0
        for tau in range(1, max_lag + 1):
            running += d[tau]
            cmndf[tau] = (d[tau] * tau / running) if running > 1e-12 else 1.0

        best_tau = -1
        for tau in range(min_lag, max_lag):
            if cmndf[tau] < 0.15:
                while tau + 1 < max_lag and cmndf[tau + 1] < cmndf[tau]:
                    tau += 1
                best_tau = tau
                break
        if best_tau > 0:
            # Parabolic interpolation around minimum lag
            if 1 <= best_tau < max_lag:
                a, b, c = cmndf[best_tau - 1], cmndf[best_tau], cmndf[best_tau + 1]
                denom = 2.0 * (a - 2.0 * b + c)
                shift = ((a - c) / denom) if abs(denom) > 1e-12 else 0.0
                tau_f = best_tau + max(-0.5, min(0.5, shift))
            else:
                tau_f = float(best_tau)
            f0 = sample_rate / tau_f
            if 55.0 <= f0 <= 450.0:
                f0s.append(f0)
    return f0s


def _extract_f0_values(samples: Sequence[float], sample_rate: int = 24000) -> List[float]:
    try:
        import numpy as np  # type: ignore
        import pyworld as pw  # type: ignore

        x = np.asarray(samples, dtype=np.float64)
        f0, _ = pw.harvest(x, sample_rate, f0_floor=55.0, f0_ceil=500.0, frame_period=5.0)
        return [float(v) for v in f0 if 55.0 <= v <= 500.0]
    except ImportError:
        return _yin_f0_pure_python(samples, sample_rate)


def estimate_f0_range(
    wav_paths: Iterable[Path],
    config: Optional[PipelineConfig] = None,
) -> Tuple[int, int, float]:
    """
    Auto-calibrates (RHV_F0_MIN, RHV_F0_MAX, median_f0) from 5th/95th percentiles of speaker pitch.
    """
    cfg = config or PipelineConfig()
    all_f0: List[float] = []
    for p in wav_paths:
        samples, sr = read_wav_pcm16(p)
        if sr != cfg.sample_rate:
            samples = resample_linear(samples, sr, cfg.sample_rate)
        all_f0.extend(_extract_f0_values(samples, cfg.sample_rate))

    if len(all_f0) < 10:
        return 60, 400, 150.0

    all_f0.sort()
    p05 = _percentile(all_f0, 0.05)
    p50 = _percentile(all_f0, 0.50)
    p95 = _percentile(all_f0, 0.95)

    f0_min = max(cfg.f0_abs_min, min(200, int(math.floor(p05 - cfg.f0_pad_low_hz))))
    f0_max = min(cfg.f0_abs_max, max(f0_min + 120, int(math.ceil(p95 + cfg.f0_pad_high_hz))))
    return f0_min, f0_max, round(p50, 2)


def read_metadata_csv(path: Path) -> List[Tuple[str, str]]:
    rows: List[Tuple[str, str]] = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if "|" not in line:
            continue
        uid, text = line.split("|", 1)
        uid = uid.strip()
        text = text.strip()
        if uid and text:
            rows.append((uid, text))
    return rows


def write_metadata_csv(path: Path, rows: Sequence[Tuple[str, str]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".csv.tmp")
    content = "".join(f"{uid}|{text}\n" for uid, text in rows)
    tmp.write_text(content, encoding="utf-8")
    tmp.replace(path)


def prepare_user_samples(
    raw_dir: Path,
    clean_dir: Path,
    config: Optional[PipelineConfig] = None,
) -> PreparedSampleSummary:
    """
    Validates raw uploaded corpus, resamples to 24 kHz mono PCM-16, trims silence,
    normalizes RMS, and auto-calibrates speaker pitch bounds (RHV_F0_MIN/MAX).
    """
    cfg = config or PipelineConfig()
    meta_path = raw_dir / "metadata.csv"
    if not meta_path.is_file():
        raise FileNotFoundError(f"Missing metadata.csv in {raw_dir}")

    rows = read_metadata_csv(meta_path)
    out_wavs = clean_dir / "wavs"
    out_wavs.mkdir(parents=True, exist_ok=True)

    accepted: List[Tuple[str, str]] = []
    cleaned_paths: List[Path] = []
    total_dur = 0.0
    skipped = 0

    for uid, text in rows:
        src_wav = raw_dir / "wavs" / f"{uid}.wav"
        if not src_wav.is_file():
            skipped += 1
            continue
        samples, sr = read_wav_pcm16(src_wav)
        if sr != cfg.sample_rate:
            samples = resample_linear(samples, sr, cfg.sample_rate)
        samples = trim_silence(samples, cfg.sample_rate, cfg.trim_pad_ms)
        samples = normalize_rms(samples, cfg.sample_rate, cfg.target_rms_dbfs)
        stats = compute_audio_stats(samples, cfg.sample_rate)
        if stats.duration_s < 0.6 or stats.active_speech_s < 0.4:
            skipped += 1
            continue
        dst_wav = out_wavs / f"{uid}.wav"
        write_wav_pcm16(dst_wav, samples, cfg.sample_rate)
        accepted.append((uid, text))
        cleaned_paths.append(dst_wav)
        total_dur += stats.duration_s

    if not accepted:
        raise ValueError("No valid reference recordings remained after audio preparation.")

    write_metadata_csv(clean_dir / "metadata.csv", accepted)
    f0_min, f0_max, f0_med = estimate_f0_range(cleaned_paths, cfg)
    summary = PreparedSampleSummary(
        accepted_count=len(accepted),
        skipped_count=skipped,
        total_duration_s=round(total_dur, 2),
        f0_min_hz=f0_min,
        f0_max_hz=f0_max,
        f0_median_hz=f0_med,
        corpus_dir=str(clean_dir),
    )
    (clean_dir / "prep_summary.json").write_text(
        json.dumps(asdict(summary), ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    return summary
