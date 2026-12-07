"""Arabic text normalization, diacritic checks, and ASR WER/CER scoring."""

from pathlib import Path
import re
import sys
from typing import Optional

_MARKS_RE = re.compile(r"[\u0610-\u061A\u064B-\u065F\u0670\u06D6-\u06ED]")
_TATWEEL_RE = re.compile(r"\u0640")
_NON_ARABIC_WORD_RE = re.compile(r"[^\u0621-\u064A\u0671\s]")
_SPACE_RE = re.compile(r"\s+")
_AR_LETTER_RE = re.compile(r"[\u0621-\u064A\u0671]")
_DIACRITIC_RE = re.compile(r"[\u064B-\u0652\u0670]")


def load_ar_prep(fasih_engine_dir: Optional[Path] = None):
    """Loads Fasih's native ar_prep module if present on disk."""
    if fasih_engine_dir is not None:
        scripts_dir = Path(fasih_engine_dir) / "scripts"
        if (scripts_dir / "ar_prep.py").is_file():
            s = str(scripts_dir)
            if s not in sys.path:
                sys.path.insert(0, s)
            import ar_prep  # type: ignore
            return ar_prep
    return None


def prepare_for_engine(text: str, fasih_engine_dir: Optional[Path] = None) -> str:
    """Applies Fasih's connected-speech wasl and pausal ending rules when available."""
    mod = load_ar_prep(fasih_engine_dir)
    if mod is not None:
        return mod.pausal_ending(mod.mark_wasl(text))
    return text.strip()


def diacritic_ratio(text: str) -> float:
    """Ratio of Arabic diacritic marks to Arabic base letters."""
    letters = len(_AR_LETTER_RE.findall(text))
    if letters == 0:
        return 0.0
    marks = len(_DIACRITIC_RE.findall(text))
    return marks / float(letters)


def is_adequately_diacritized(text: str, min_ratio: float = 0.35) -> bool:
    return diacritic_ratio(text) >= min_ratio


def normalize_arabic_for_asr(text: str) -> str:
    """
    Normalizes Arabic text for fair CER/WER comparison against undiacritized ASR output.
    Strips harakat/tatweel/punctuation and unifies Alef/Yaa/Ta-Marbuta orthographic variants.
    """
    t = _MARKS_RE.sub("", text)
    t = _TATWEEL_RE.sub("", t)
    t = t.replace("\u0623", "\u0627")  # أ -> ا
    t = t.replace("\u0625", "\u0627")  # إ -> ا
    t = t.replace("\u0622", "\u0627")  # آ -> ا
    t = t.replace("\u0671", "\u0627")  # ٱ -> ا
    t = t.replace("\u0649", "\u064A")  # ى -> ي
    t = t.replace("\u0629", "\u0647")  # ة -> ه
    t = _NON_ARABIC_WORD_RE.sub(" ", t)
    t = _SPACE_RE.sub(" ", t).strip()
    return t


def levenshtein(seq_a, seq_b) -> int:
    if len(seq_a) < len(seq_b):
        return levenshtein(seq_b, seq_a)
    if not seq_b:
        return len(seq_a)
    prev = list(range(len(seq_b) + 1))
    for i, item_a in enumerate(seq_a, 1):
        curr = [i]
        for j, item_b in enumerate(seq_b, 1):
            cost = 0 if item_a == item_b else 1
            curr.append(min(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost))
        prev = curr
    return prev[-1]


def compute_cer(reference: str, hypothesis: str) -> float:
    ref_norm = normalize_arabic_for_asr(reference).replace(" ", "")
    hyp_norm = normalize_arabic_for_asr(hypothesis).replace(" ", "")
    if not ref_norm:
        return 0.0 if not hyp_norm else 1.0
    return levenshtein(list(ref_norm), list(hyp_norm)) / float(len(ref_norm))


def compute_wer(reference: str, hypothesis: str) -> float:
    ref_words = normalize_arabic_for_asr(reference).split()
    hyp_words = normalize_arabic_for_asr(hypothesis).split()
    if not ref_words:
        return 0.0 if not hyp_words else 1.0
    return levenshtein(ref_words, hyp_words) / float(len(ref_words))
