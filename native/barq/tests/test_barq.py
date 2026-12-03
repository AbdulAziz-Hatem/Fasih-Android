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

import hashlib
import os
import pathlib
import struct
import subprocess
import sys
import zlib

import pytest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "python"))

from tashkeel_py import BarqEngine, TashkeelEngine  # noqa: E402

MODEL_PATH = ROOT / "models" / "barq.tash"
HARAKAT = set("\u064b\u064c\u064d\u064e\u064f\u0650\u0651\u0652")

SAMPLE_LINES = [
    "ذهب الطالب إلى المدرسة صباحا",
    "إن الله يحب إذا عمل أحدكم عملا أن يتقنه",
    "أطلقت الشركة تحديثا جديدا لنظام التشغيل برقم 2026.",
    "يقرأ المستخدم النص العربي عبر قارئ الشاشة بسرعة عالية.",
    "قال الشاعر في قصيدته كلاما جميلا عن العلم والعمل.",
    "كتب المهندس الكود بلغة C++17 واختبره على Linux و Windows.",
    "هل وصلت الرسالة التي أرسلناها أمس؟ نعم، وصلت!",
    "كان الجو معتدلا والرياح هادئة في معظم المناطق.",
    "لم يذهب أحمد إلى المكتبة لأنها كانت مغلقة.",
    "سوف نبدأ الاختبارات العملية فور الانتهاء من البناء.",
]


def find_cli() -> pathlib.Path:
    for p in [
        ROOT / "build" / "linux" / "barq",
        ROOT / "linux" / "barq",
        ROOT / "build_linux" / "barq",
        ROOT / "windows" / "barq.exe",
    ]:
        if p.exists():
            return p
    pytest.skip("Built barq CLI binary not found")


def strip_harakat(s: str) -> str:
    return "".join(ch for ch in s if ch not in HARAKAT)


def test_model_container_integrity():
    data = MODEL_PATH.read_bytes()
    assert len(data) == 7_047_936
    magic, method, flags, raw_size, crc = struct.unpack_from("<IHHII", data, 0)
    assert magic == 0x48535A54  # "TZSH"
    assert method == 1
    assert raw_size == 14_385_160
    raw = zlib.decompress(data[16:], -15)
    assert len(raw) == raw_size
    assert (zlib.crc32(raw) & 0xFFFFFFFF) == crc
    inner_magic, inner_ver = struct.unpack_from("<IH", raw, 0)
    assert inner_magic == 0x48534154  # "TASH"
    assert inner_ver == 9


def test_python_api_and_aliases():
    assert BarqEngine is TashkeelEngine
    with BarqEngine(str(MODEL_PATH)) as eng:
        assert eng.vocab_size > 300_000
        w0 = eng.get_weight(0)
        assert eng.set_weight(0, w0)
        assert eng.get_weight(0) == w0
        eng.set_restore_spelling(True)

        assert eng.diacritize("") == ""
        assert eng.diacritize("   ") == "   "
        assert eng.diacritize("Hello World 123!") == "Hello World 123!"

        out = eng.diacritize(SAMPLE_LINES[0])
        assert any(ch in HARAKAT for ch in out)
        assert strip_harakat(out) == SAMPLE_LINES[0]


def test_mixed_text_preservation():
    with BarqEngine(str(MODEL_PATH)) as eng:
        src = "اختبار NVDA 2026 و API عبر https://example.com في النظام"
        out = eng.diacritize(src)
        assert "NVDA" in out
        assert "2026" in out
        assert "API" in out
        assert "https://example.com" in out


def test_python_multithread_determinism():
    lines = SAMPLE_LINES * 20
    with BarqEngine(str(MODEL_PATH)) as eng:
        res_1t = eng.diacritize_lines(lines, threads=1)
        h1 = hashlib.sha256("\n".join(res_1t).encode("utf-8")).hexdigest()
        for t in (2, 4, 8):
            res_nt = eng.diacritize_lines(lines, threads=t)
            hn = hashlib.sha256("\n".join(res_nt).encode("utf-8")).hexdigest()
            assert hn == h1, f"Mismatch at threads={t}"


def test_cli_modes_and_determinism(tmp_path):
    cli = find_cli()

    # --text
    p_text = subprocess.run(
        [str(cli), str(MODEL_PATH), "--text", SAMPLE_LINES[0]],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    out_text = p_text.stdout.strip()
    assert any(ch in HARAKAT for ch in out_text)
    assert strip_harakat(out_text) == SAMPLE_LINES[0]

    # stdin
    p_stdin = subprocess.run(
        [str(cli), str(MODEL_PATH)],
        input=SAMPLE_LINES[0] + "\n",
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    assert p_stdin.stdout.strip() == out_text

    # --file with --threads 1 vs 4
    in_file = tmp_path / "in.txt"
    out_1t = tmp_path / "out_1t.txt"
    out_4t = tmp_path / "out_4t.txt"
    in_file.write_text("\n".join(SAMPLE_LINES * 10) + "\n", encoding="utf-8")

    subprocess.run(
        [str(cli), str(MODEL_PATH), "--file", str(in_file), "--out", str(out_1t), "--threads", "1"],
        check=True,
        capture_output=True,
    )
    subprocess.run(
        [str(cli), str(MODEL_PATH), "--file", str(in_file), "--out", str(out_4t), "--threads", "4"],
        check=True,
        capture_output=True,
    )
    h1 = hashlib.sha256(out_1t.read_bytes()).hexdigest()
    h4 = hashlib.sha256(out_4t.read_bytes()).hexdigest()
    assert h1 == h4

    # --bench
    p_bench = subprocess.run(
        [str(cli), str(MODEL_PATH), "--bench", str(in_file), "--iters", "2", "--threads", "1"],
        capture_output=True,
        text=True,
        encoding="utf-8",
        check=True,
    )
    assert "words/sec" in p_bench.stdout
