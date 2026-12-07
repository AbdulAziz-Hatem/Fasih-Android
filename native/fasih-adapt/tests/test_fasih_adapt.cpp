#include "fasih_adapt.hpp"
#include "fasih_align.hpp"
#include "fasih_features.hpp"
#include "fasih_hts_voice.hpp"

#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

using namespace fasih_adapt;

namespace {

void write_u32_le(std::ofstream& ofs, uint32_t v) {
    uint8_t b[4] = {
        static_cast<uint8_t>(v & 0xFF),
        static_cast<uint8_t>((v >> 8) & 0xFF),
        static_cast<uint8_t>((v >> 16) & 0xFF),
        static_cast<uint8_t>((v >> 24) & 0xFF)
    };
    ofs.write(reinterpret_cast<const char*>(b), 4);
}

void write_u16_le(std::ofstream& ofs, uint16_t v) {
    uint8_t b[2] = {
        static_cast<uint8_t>(v & 0xFF),
        static_cast<uint8_t>((v >> 8) & 0xFF)
    };
    ofs.write(reinterpret_cast<const char*>(b), 2);
}

void write_test_wav(const std::string& path, double f0_hz, double duration_s, double amp = 0.22, int pad_ms = 100) {
    const int sr = 24000;
    const int pad = (sr * pad_ms) / 1000;
    const int n_speech = static_cast<int>(duration_s * sr);
    const int total = pad * 2 + n_speech;

    std::ofstream ofs(path, std::ios::binary);
    assert(ofs.is_open());
    ofs.write("RIFF", 4);
    write_u32_le(ofs, 36 + total * 2);
    ofs.write("WAVEfmt ", 8);
    write_u32_le(ofs, 16);
    write_u16_le(ofs, 1);
    write_u16_le(ofs, 1);
    write_u32_le(ofs, sr);
    write_u32_le(ofs, sr * 2);
    write_u16_le(ofs, 2);
    write_u16_le(ofs, 16);
    ofs.write("data", 4);
    write_u32_le(ofs, total * 2);

    const double kPi = 3.14159265358979323846;
    for (int i = 0; i < total; ++i) {
        double v = 0.0;
        if (i >= pad && i < pad + n_speech) {
            double t = static_cast<double>(i - pad) / sr;
            // Rich harmonic speech-like wave with slight vibrato so deltas are non-trivial
            double f = f0_hz * (1.0 + 0.03 * std::sin(2.0 * kPi * 3.0 * t));
            v = amp * (0.55 * std::sin(2.0 * kPi * f * t)
                     + 0.28 * std::sin(2.0 * kPi * 2.0 * f * t)
                     + 0.12 * std::sin(2.0 * kPi * 3.0 * f * t)
                     + 0.05 * std::sin(2.0 * kPi * 4.0 * f * t));
        }
        int16_t s = static_cast<int16_t>(std::max(-32767.0, std::min(32767.0, v * 32767.0)));
        write_u16_le(ofs, static_cast<uint16_t>(s));
    }
}

std::vector<std::string> sample_arabic_labels() {
    return {
        "x^x-pau+sh=a@0_0/A:0_0_0/B:0-0-0@0-0&0-0#0-0$0-0!0-0;0-0|0/C:1+0+3/D:0_0/E:0+0@0+0&0+0#0+0/F:content_2/G:0_0/H:5=2^1=1|0",
        "x^pau-sh+a=m@1_2/A:0_0_0/B:1-0-2@1-2&1-5#0-1$0-1!0-1;0-1|a/C:0+0+3/D:0_0/E:content+2@1+2&0+1#0+1/F:content_2/G:0_0/H:5=2^1=1|0",
        "pau^sh-a+m=s@2_1/A:0_0_0/B:1-0-2@1-2&1-5#0-1$0-1!0-1;0-1|a/C:0+0+3/D:0_0/E:content+2@1+2&0+1#0+1/F:content_2/G:0_0/H:5=2^1=1|0",
        "sh^a-m+s=u@1_3/A:1_0_2/B:0-0-3@2-1&2-4#1-0$1-0!1-0;1-0|u/C:0+0+2/D:0_0/E:content+2@1+2&0+1#0+1/F:content_2/G:0_0/H:5=2^1=1|0",
        "a^m-s+u=l@2_2/A:1_0_2/B:0-0-3@2-1&2-4#1-0$1-0!1-0;1-0|u/C:0+0+2/D:0_0/E:content+2@1+2&0+1#0+1/F:content_2/G:0_0/H:5=2^1=1|0",
        "m^s-u+l=pau@3_1/A:1_0_2/B:0-0-3@2-1&2-4#1-0$1-0!1-0;1-0|u/C:0+0+2/D:0_0/E:content+2@1+2&0+1#0+1/F:content_2/G:0_0/H:5=2^1=1|0",
        "s^u-pau+x=x@0_0/A:0_0_3/B:0-0-0@0-0&0-0#0-0$0-0!0-0;0-0|0/C:0+0+0/D:content_2/E:0+0@0+0&0+0#0+0/F:0_0/G:0_0/H:5=2^1=1|0"
    };
}

} // namespace

int main(int argc, char** argv) {
    std::string zayd_dir = (argc > 1)
        ? argv[1]
        : "/data/user/0/ai.antigem/files/home/projects/Fasih-Android/app/src/main/assets/data/voices/Arabic/Zayd";

    // 1. Wildcard matching tests
    assert(HtsVoiceModel::wildcard_match("*-a+*", "pau^sh-a+m=s@2_1"));
    assert(!HtsVoiceModel::wildcard_match("*-b+*", "pau^sh-a+m=s@2_1"));
    assert(HtsVoiceModel::wildcard_match("?^*", "a^b-c+d"));
    assert(!HtsVoiceModel::wildcard_match("?^*", "aa^b-c+d"));
    std::cout << "[PASS] wildcard_match\n";

    // 2. Load real Zayd voice.data
    HtsVoiceModel zayd;
    std::string err;
    bool loaded = zayd.load(zayd_dir + "/24000/voice.data", err);
    if (!loaded) {
        std::cerr << "Failed loading Zayd: " << err << "\n";
        return 1;
    }
    assert(zayd.sampling_frequency() == 24000);
    assert(zayd.frame_period() == 120);
    assert(zayd.num_states() == 5);
    assert(zayd.mcp_dim() == 31);
    assert(zayd.lf0_is_msd());
    assert(zayd.validate_finite());

    auto labels = sample_arabic_labels();
    int dl = zayd.lookup_duration_leaf(labels[2]);
    int ml = zayd.lookup_mcp_leaf(2, labels[2]);
    int ll = zayd.lookup_lf0_leaf(2, labels[2]);
    assert(dl >= 0 && static_cast<size_t>(dl) < zayd.duration_num_leaves());
    assert(ml >= 0 && static_cast<size_t>(ml) < zayd.mcp_num_leaves(2));
    assert(ll >= 0 && static_cast<size_t>(ll) < zayd.lf0_num_leaves(2));
    std::cout << "[PASS] Zayd HTS model parse & tree lookup (dur_leaf=" << dl << ", mcp_leaf=" << ml << ")\n";

    // 3. Feature extraction & YIN accuracy on 195 Hz harmonic wave
    const char* tmp_env = std::getenv("TMPDIR");
    std::string tmp_root = (tmp_env && tmp_env[0]) ? std::string(tmp_env) : std::string("/tmp");
    std::string wav1 = tmp_root + "/fasih_adapt_test_1.wav";
    std::string wav2 = tmp_root + "/fasih_adapt_test_2.wav";
    std::string wav_bad = tmp_root + "/fasih_adapt_test_bad.wav";
    write_test_wav(wav1, 195.0, 0.70, 0.22, 60);  // ~164 frames -> ~32 frames/phone for 5 phones
    write_test_wav(wav2, 205.0, 0.75, 0.22, 60);
    write_test_wav(wav_bad, 195.0, 0.05, 0.22, 0); // 10 frames < 35 states -> must fail alignment

    std::vector<float> pcm;
    assert(read_wav_pcm16(wav1, pcm, 24000, err));
    UtteranceFeatures feats;
    assert(extract_features(pcm, 24000, 120, zayd.mcp_dim(), zayd.mcp_alpha(), feats));
    assert(feats.num_frames > 120);

    double lf0_sum = 0.0;
    int lf0_cnt = 0;
    for (int t = 0; t < feats.num_frames; ++t) {
        if (feats.lf0_ok[t * 3]) {
            lf0_sum += feats.lf0_dyn[t * 3];
            ++lf0_cnt;
        }
    }
    assert(lf0_cnt > 100);
    double est_f0 = std::exp(lf0_sum / lf0_cnt);
    std::cout << "[INFO] YIN estimated F0 on 195 Hz wave: " << est_f0 << " Hz\n";
    assert(est_f0 > 180.0 && est_f0 < 210.0);
    std::cout << "[PASS] Feature extraction & YIN F0\n";

    // 4. Alignment & reading gate
    AlignmentResult al1 = align_utterance(zayd, feats, labels);
    assert(al1.ok);
    std::vector<float> pcm_bad;
    assert(read_wav_pcm16(wav_bad, pcm_bad, 24000, err));
    UtteranceFeatures feats_bad;
    assert(extract_features(pcm_bad, 24000, 120, zayd.mcp_dim(), zayd.mcp_alpha(), feats_bad));
    AlignmentResult al_bad = align_utterance(zayd, feats_bad, labels);
    assert(!al_bad.ok);

    // Also test reading-rate gate directly on an outlier fast-skipped alignment
    AlignmentResult al_fast = al1;
    al_fast.frames_per_phone = 2.0; // < 3.0 frames/phone
    std::vector<AlignmentResult> gate_batch = {al1, al1, al_fast};
    apply_alignment_reading_gate(gate_batch);
    assert(gate_batch[0].ok && gate_batch[1].ok && !gate_batch[2].ok);
    std::cout << "[PASS] Viterbi forced alignment & reading-error gate\n";

    // Capture an UNVISITED leaf value before adaptation to verify Diagonal CMLLR shifts it too
    int unvisited_leaf = static_cast<int>(zayd.lf0_num_leaves(0)) - 1;
    float zayd_unvisited_lf0_before = zayd.lf0_pdf(0, unvisited_leaf)[0];

    // 5. Full adaptation run into isolated output folder
    std::string out_dir = tmp_root + "/fasih_adapt_out_voice";
    AdaptRequest req;
    req.base_voice_dir = zayd_dir;
    req.out_voice_dir = out_dir;
    req.out_voice_name = "TestAdapted";
    req.gender = "female";
    req.wav_paths = {wav1, wav2, wav_bad};
    req.utterance_labels = {labels, labels, labels};
    req.min_valid_utterances = 2;

    AdaptResult res;
    int last_pct = -1;
    bool ok = adapt_voice(req, res, [&](int pct, const std::string&) {
        assert(pct >= last_pct);
        last_pct = pct;
    });
    assert(ok && res.success);
    assert(res.accepted_utterances == 2);
    assert(res.rejected_utterances == 1);
    assert(res.f0_shift_log > 0.15); // ~195-200 Hz vs male Zayd (~115-130 Hz) -> positive log shift
    assert(last_pct == 100);

    // Reload adapted voice.data and verify integrity + unvisited leaf shifted globally
    HtsVoiceModel adapted;
    assert(adapted.load(out_dir + "/24000/voice.data", err));
    assert(adapted.validate_finite());
    float adapted_unvisited_lf0 = adapted.lf0_pdf(0, unvisited_leaf)[0];
    assert(std::abs(adapted_unvisited_lf0 - zayd_unvisited_lf0_before) > 0.05f);

    std::ifstream vinfo(out_dir + "/voice.info");
    std::string info_all((std::istreambuf_iterator<char>(vinfo)), std::istreambuf_iterator<char>());
    assert(info_all.find("name=TestAdapted") != std::string::npos);
    assert(info_all.find("gender=female") != std::string::npos);

    std::remove(wav1.c_str());
    std::remove(wav2.c_str());
    std::remove(wav_bad.c_str());
    std::cout << "[PASS] Full adaptation & isolated voice.data verification! f0_shift_log="
              << res.f0_shift_log << ", user_f0_med=" << res.user_f0_median_hz
              << " Hz, mcp_leaves_updated=" << res.mcp_leaves_updated << "\n";
    return 0;
}
