# BARQ — High-Speed Hybrid Arabic Diacritization Engine
# Copyright (C) 2026 Planet BlindTech
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
# GNU General Public License for more details.
#
# You should have received a copy of the GNU General Public License
# along with this program.  If not, see <https://www.gnu.org/licenses/>.

"""Reproducible accuracy and speed benchmark comparing BARQ against Rawi (ONNX CPU)."""

import argparse
import json
import os
import pathlib
import sys
import time
import unicodedata
from typing import Dict, List, Optional, Tuple

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "python"))

from tashkeel_py import BarqEngine  # noqa: E402

DIAC_SET = set("\u064b\u064c\u064d\u064e\u064f\u0650\u0651\u0652")
STRIP_SET = DIAC_SET | {"\u0640"}


def is_arabic_letter(ch: str) -> bool:
    cp = ord(ch)
    return (0x0621 <= cp <= 0x063A) or (0x0641 <= cp <= 0x064A) or cp == 0x0671


def strip_diacritics(text: str) -> str:
    return "".join(ch for ch in unicodedata.normalize("NFC", text) if ch not in STRIP_SET)


def normalize_diac_str(marks: List[str]) -> str:
    has_shadda = "\u0651" in marks
    vowel = ""
    for m in marks:
        if m != "\u0651" and m in DIAC_SET:
            vowel = m
    return ("\u0651" if has_shadda else "") + vowel


def extract_arabic_words(text: str) -> List[Tuple[str, List[str]]]:
    text = unicodedata.normalize("NFC", text)
    words: List[Tuple[str, List[str]]] = []
    for tok in text.split():
        letters: List[str] = []
        diacs: List[str] = []
        i = 0
        n = len(tok)
        while i < n:
            ch = tok[i]
            if is_arabic_letter(ch):
                letters.append(ch)
                i += 1
                marks: List[str] = []
                while i < n and not is_arabic_letter(tok[i]):
                    if tok[i] in DIAC_SET:
                        marks.append(tok[i])
                    elif unicodedata.category(tok[i]) != "Mn" and tok[i] != "\u0640":
                        break
                    i += 1
                diacs.append(normalize_diac_str(marks))
            else:
                i += 1
        if letters:
            words.append(("".join(letters), diacs))
    return words


def compute_metrics(gold_lines: List[str], pred_lines: List[str]) -> Dict[str, float]:
    total_chars = err_chars = 0
    total_nc_chars = err_nc_chars = 0
    total_words = err_words = err_nc_words = 0
    total_endings = err_endings = 0

    for g_line, p_line in zip(gold_lines, pred_lines):
        g_words = extract_arabic_words(g_line)
        p_words = extract_arabic_words(p_line)
        for (gu, gd), (pu, pd) in zip(g_words, p_words):
            if gu != pu or len(gd) != len(pd):
                continue
            total_words += 1
            if gd != pd:
                err_words += 1
            if len(gd) > 1 and gd[:-1] != pd[:-1]:
                err_nc_words += 1
            for idx, (g_d, p_d) in enumerate(zip(gd, pd)):
                total_chars += 1
                if g_d != p_d:
                    err_chars += 1
                if idx < len(gd) - 1:
                    total_nc_chars += 1
                    if g_d != p_d:
                        err_nc_chars += 1
            total_endings += 1
            if gd[-1] != pd[-1]:
                err_endings += 1

    return {
        "words": total_words,
        "chars": total_chars,
        "der_pct": 100.0 * err_chars / total_chars if total_chars else 0.0,
        "nc_der_pct": 100.0 * err_nc_chars / total_nc_chars if total_nc_chars else 0.0,
        "wer_pct": 100.0 * err_words / total_words if total_words else 0.0,
        "nc_wer_pct": 100.0 * err_nc_words / total_words if total_words else 0.0,
        "irab_err_pct": 100.0 * err_endings / total_endings if total_endings else 0.0,
    }


def run_rawi_onnx(
    onnx_path: str,
    vocab_path: str,
    plain_lines: List[str],
    threads: int,
) -> Tuple[float, float, List[str]]:
    import numpy as np
    import onnxruntime as ort

    with open(vocab_path, "r", encoding="utf-8") as f:
        voc = json.load(f)
    c2i = voc["char_to_idx"]
    i2d = {v: k for k, v in voc["diac_to_idx"].items()}
    unk_id = c2i["<UNK>"]

    opts = ort.SessionOptions()
    opts.intra_op_num_threads = threads
    opts.inter_op_num_threads = 1

    t0 = time.perf_counter()
    sess = ort.InferenceSession(onnx_path, sess_options=opts, providers=["CPUExecutionProvider"])
    load_ms = (time.perf_counter() - t0) * 1000.0

    def infer_one(bare: str) -> str:
        nfd = "".join(c for c in unicodedata.normalize("NFD", bare) if unicodedata.category(c) != "Mn")
        if not nfd:
            return bare
        ids = np.array([[c2i.get(c, unk_id) for c in nfd]], dtype=np.int64)
        outs = sess.run(None, {"input": ids})
        if len(outs) == 2:
            presence, value = outs[0][0], outs[1][0]
            cls_ids = np.where(presence > 0.0, value.argmax(-1), 0)
        else:
            out = outs[0]
            if out.ndim == 3:
                out = out.argmax(-1)
            cls_ids = out[0]
        s = "".join(
            c + (i2d.get(int(k), "") if unicodedata.category(c).startswith("L") else "")
            for c, k in zip(nfd, cls_ids)
        )
        return unicodedata.normalize("NFC", s)

    # Warmup
    if plain_lines:
        _ = infer_one(plain_lines[0])

    t1 = time.perf_counter()
    preds = [infer_one(line) for line in plain_lines]
    elapsed = time.perf_counter() - t1
    return load_ms, elapsed, preds


def main() -> None:
    parser = argparse.ArgumentParser(description="Benchmark BARQ vs Rawi ONNX on CPU")
    parser.add_argument("--dataset", required=True, help="Path to gold diacritized text file")
    parser.add_argument("--barq-model", default=str(ROOT / "models" / "barq.tash"))
    parser.add_argument("--barq-lib", default=None)
    parser.add_argument("--rawi-model", default=None, help="Optional path to rawi .onnx")
    parser.add_argument("--rawi-vocab", default=None, help="Optional path to rawi vocab.json")
    parser.add_argument("--threads", type=int, default=1)
    parser.add_argument("--max-lines", type=int, default=0, help="0 = all lines")
    args = parser.parse_args()

    with open(args.dataset, "r", encoding="utf-8") as f:
        gold_lines = [
            line.strip()
            for line in f
            if line.strip() and not line.lstrip().startswith("#")
        ]
    if args.max_lines > 0:
        gold_lines = gold_lines[: args.max_lines]
    plain_lines = [strip_diacritics(l) for l in gold_lines]
    word_count = sum(len(l.split()) for l in plain_lines)

    print(f"Dataset: {args.dataset} | sentences={len(gold_lines)} | space_words={word_count} | threads={args.threads}")

    t0 = time.perf_counter()
    with BarqEngine(args.barq_model, args.barq_lib) as barq:
        barq_load_ms = (time.perf_counter() - t0) * 1000.0
        if plain_lines:
            _ = barq.diacritize(plain_lines[0])
        t1 = time.perf_counter()
        barq_preds = barq.diacritize_lines(plain_lines, threads=args.threads)
        barq_elapsed = time.perf_counter() - t1

    bm = compute_metrics(gold_lines, barq_preds)
    barq_wps = bm["words"] / max(barq_elapsed, 1e-9)
    print(
        f"[BARQ] load={barq_load_ms:.1f}ms | time={barq_elapsed:.4f}s | speed={barq_wps:,.0f} w/s | "
        f"DER={bm['der_pct']:.2f}% (no-case {bm['nc_der_pct']:.2f}%) | "
        f"WER={bm['wer_pct']:.2f}% (no-case {bm['nc_wer_pct']:.2f}%) | IrabErr={bm['irab_err_pct']:.2f}%"
    )

    if args.rawi_model and args.rawi_vocab:
        rawi_load_ms, rawi_elapsed, rawi_preds = run_rawi_onnx(
            args.rawi_model, args.rawi_vocab, plain_lines, threads=args.threads
        )
        rm = compute_metrics(gold_lines, rawi_preds)
        rawi_wps = rm["words"] / max(rawi_elapsed, 1e-9)
        speedup = barq_wps / max(rawi_wps, 1e-9)
        print(
            f"[RAWI] load={rawi_load_ms:.1f}ms | time={rawi_elapsed:.4f}s | speed={rawi_wps:,.0f} w/s | "
            f"DER={rm['der_pct']:.2f}% (no-case {rm['nc_der_pct']:.2f}%) | "
            f"WER={rm['wer_pct']:.2f}% (no-case {rm['nc_wer_pct']:.2f}%) | IrabErr={rm['irab_err_pct']:.2f}%"
        )
        print(f"[COMPARISON] BARQ speedup over Rawi: {speedup:.2f}x")


if __name__ == "__main__":
    main()
