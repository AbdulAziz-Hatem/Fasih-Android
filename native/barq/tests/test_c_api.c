/*
 * BARQ — High-Speed Hybrid Arabic Diacritization Engine
 * Copyright (C) 2026 Planet BlindTech
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#include "tashkeel/barq.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

int main(int argc, char** argv) {
    const char* model_path = argc > 1 ? argv[1] : "models/barq.tash";

    /* Null / missing model guards */
    assert(barq_create(NULL) == NULL);
    assert(barq_create("/nonexistent/model.tash") == NULL);
    assert(barq_vocab_size(NULL) == 0);
    assert(barq_diacritize(NULL, "test", 4, NULL) == NULL);

    void* eng = barq_create(model_path);
    assert(eng != NULL);

    uint32_t vocab = barq_vocab_size(eng);
    assert(vocab > 300000);
    assert(tashkeel_vocab_size(eng) == vocab);

    const char* sample = "ذهب الطالب إلى المدرسة صباحا";
    size_t len1 = 0;
    char* out1 = barq_diacritize(eng, sample, strlen(sample), &len1);
    assert(out1 != NULL);
    assert(len1 > strlen(sample));
    assert(strlen(out1) == len1);

    /* Backward-compatible tashkeel_* symbol alias must match barq_* bit-for-bit */
    size_t len2 = 0;
    char* out2 = tashkeel_diacritize(eng, sample, strlen(sample), &len2);
    assert(out2 != NULL);
    assert(len1 == len2);
    assert(memcmp(out1, out2, len1) == 0);

    /* barq_diacritize_into: insufficient capacity returns 0 and sets out_len */
    char small_buf[4];
    size_t needed = 0;
    int ok_small = barq_diacritize_into(eng, sample, strlen(sample), small_buf, sizeof(small_buf), &needed);
    assert(ok_small == 0);
    assert(needed == len1);

    /* barq_diacritize_into: sufficient capacity returns 1 and identical UTF-8 */
    char big_buf[512];
    size_t written = 0;
    int ok_big = barq_diacritize_into(eng, sample, strlen(sample), big_buf, sizeof(big_buf), &written);
    assert(ok_big == 1);
    assert(written == len1);
    assert(strcmp(big_buf, out1) == 0);

    /* Weight get/set & restore_spelling */
    int32_t w0 = barq_get_weight(eng, 0);
    assert(barq_set_weight(eng, 0, w0) == 1);
    assert(barq_get_weight(eng, 0) == w0);
    barq_set_restore_spelling(eng, 1);

    barq_free_str(out1);
    tashkeel_free_str(out2);
    barq_destroy(eng);

    printf("C API tests passed (vocab=%u, sample_bytes=%zu).\n", vocab, len1);
    return 0;
}
