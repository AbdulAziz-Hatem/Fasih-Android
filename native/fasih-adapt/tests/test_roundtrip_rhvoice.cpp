#include "core/client.hpp"
#include "core/document.hpp"
#include "core/engine.hpp"
#include "core/hts_labeller.hpp"
#include "core/item.hpp"
#include "core/language.hpp"
#include "core/relation.hpp"
#include "core/utterance.hpp"
#include "fasih_adapt.hpp"

#include <algorithm>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <memory>
#include <string>
#include <vector>

using namespace RHVoice;

namespace {

class MemoryClient : public client {
public:
    std::vector<short> samples;
    int sample_rate = 24000;

    bool set_sample_rate(int sr) override {
        sample_rate = sr;
        return true;
    }

    bool play_speech(const short* buf, std::size_t count) override {
        samples.insert(samples.end(), buf, buf + count);
        return true;
    }
};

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

void write_wav(const std::string& path, double f0_hz, double duration_s) {
    const int sr = 24000;
    const int pad = sr / 20;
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
            double f = f0_hz * (1.0 + 0.025 * std::sin(2.0 * kPi * 3.0 * t));
            v = 0.2 * (0.6 * std::sin(2.0 * kPi * f * t) + 0.3 * std::sin(4.0 * kPi * f * t)
                     + 0.1 * std::sin(6.0 * kPi * f * t));
        }
        int16_t s = static_cast<int16_t>(std::max(-32767.0, std::min(32767.0, v * 32767.0)));
        write_u16_le(ofs, static_cast<uint16_t>(s));
    }
}

std::vector<std::string> extract_labels_for_text(const std::shared_ptr<engine>& eng,
                                                 const voice_profile& profile,
                                                 const std::string& text) {
    std::unique_ptr<document> doc = document::create_from_plain_text(eng, text.begin(), text.end(), content_text, profile);
    doc->verbosity_settings.punctuation_mode = RHVoice_punctuation_none;
    doc->set_flags(1);
    std::vector<std::string> labels;
    for (document::iterator sit = doc->begin(); sit != doc->end(); ++sit) {
        std::unique_ptr<utterance> utt = sit->create_utterance(sentence_position_single);
        const hts_labeller& labeller = utt->get_language().get_hts_labeller();
        const relation& seg_rel = utt->get_relation("Segment");
        for (relation::const_iterator it = seg_rel.begin(); it != seg_rel.end(); ++it) {
            labels.push_back(labeller.eval_segment_label(*it));
        }
    }
    return labels;
}

} // namespace

int main(int argc, char** argv) {
    if (argc < 4) {
        std::cerr << "Usage: test_roundtrip_rhvoice <arabic_lang_dir> <zayd_voice_dir> <tmp_out_dir>\n";
        return 2;
    }
    std::string lang_dir = argv[1];
    std::string zayd_dir = argv[2];
    std::string out_dir = argv[3];

    // 1. Create RHVoice engine with Arabic language + Zayd base voice
    engine::init_params params;
    params.resource_paths = {lang_dir, zayd_dir};
    std::shared_ptr<engine> eng = engine::create(params);
    assert(!eng->get_voices().empty());
    voice_profile zayd_prof = eng->create_voice_profile("Zayd");
    assert(!zayd_prof.empty());

    // 2. Extract real RHVoice full-context labels for 3 Arabic sentences and adapt Zayd
    std::vector<std::string> train_texts = {
        "أَشْرَقَتِ ٱلشَّمْسُ ٱلصَّافِيَةُ فَوْقَ رُبُوعِ ٱلْوَطَنِ ٱلْجَمِيل.",
        "يَقْرَأُ طَارِقٌ كِتَابًا مُفِيدًا فِي غُرْفَتِهِ ٱلْهَادِئَةِ كُلَّ مَسَاء.",
        "ذَهَبَ زَيْدٌ وَضِيَاءٌ إِلَ ٱلشَّاطِئِ قَبْلَ غُرُوبِ ٱلشَّمْسِ بِقَلِيل."
    };

    fasih_adapt::AdaptRequest req;
    req.base_voice_dir = zayd_dir;
    req.out_voice_dir = out_dir;
    req.out_voice_name = "CiAdapted";
    req.gender = "female";
    req.min_valid_utterances = 2;

    for (size_t i = 0; i < train_texts.size(); ++i) {
        std::string wp = out_dir + "_in_" + std::to_string(i) + ".wav";
        auto labs = extract_labels_for_text(eng, zayd_prof, train_texts[i]);
        assert(!labs.empty());
        double est_dur = std::max(1.0, labs.size() * 0.08);
        write_wav(wp, 190.0 + i * 5.0, est_dur);
        req.wav_paths.push_back(wp);
        req.utterance_labels.push_back(std::move(labs));
    }

    fasih_adapt::AdaptResult res;
    bool adapted_ok = fasih_adapt::adapt_voice(req, res);
    if (!adapted_ok) {
        std::cerr << "adapt_voice failed: " << res.error_message << "\n";
        return 1;
    }
    std::cout << "[PASS] Adapted CiAdapted via real RHVoice labels (accepted=" << res.accepted_utterances << ")\n";

    // 3. Reload a fresh RHVoice engine pointing to CiAdapted and synthesize 5 Golden Arabic Sentences
    engine::init_params p2;
    p2.resource_paths = {lang_dir, out_dir};
    std::shared_ptr<engine> eng2 = engine::create(p2);
    voice_profile adapted_prof = eng2->create_voice_profile("CiAdapted");
    assert(!adapted_prof.empty());

    std::vector<std::string> golden = {
        "السَّلَامُ عَلَيْكُمْ، هَذَا اخْتِبَارٌ لِصَوْتِي ٱلْجَدِيد.",
        "ثَلَاثُ سَاعَاتٍ وَخَمْسَ عَشْرَةَ دَقِيقَة.",
        "هَذِهِ هِيَ ٱلْأَسْئِلَةُ ٱلْمُهِمَّةُ وَالْهَدَفُ ٱلْهَادِئ.",
        "ظَلَّ ٱلضَّابِطُ يَرْقُبُ ٱلصَّحْرَاءَ بِقُوَّةٍ وَصَبْر.",
        "هَلْ يَعْمَلُ هَذَا ٱلصَّوْتُ بِوُضُوحٍ وَسُرْعَة؟"
    };

    for (size_t i = 0; i < golden.size(); ++i) {
        MemoryClient mc;
        std::unique_ptr<document> doc = document::create_from_plain_text(
            eng2, golden[i].begin(), golden[i].end(), content_text, adapted_prof);
        doc->verbosity_settings.punctuation_mode = RHVoice_punctuation_none;
        doc->set_flags(1);
        doc->set_owner(mc);
        doc->synthesize();

        assert(mc.sample_rate == 24000);
        assert(mc.samples.size() >= 6000);
        int peak = 0;
        double sum_sq = 0.0;
        for (short s : mc.samples) {
            int a = std::abs(static_cast<int>(s));
            if (a > peak) peak = a;
            double f = s / 32768.0;
            sum_sq += f * f;
        }
        double rms = std::sqrt(sum_sq / mc.samples.size());
        assert(std::isfinite(rms));
        assert(peak >= 200);
        assert(rms > 0.005);
        std::cout << "[PASS] Golden sentence " << (i + 1) << ": samples=" << mc.samples.size()
                  << ", peak=" << peak << ", rms=" << rms << "\n";
    }

    for (const auto& wp : req.wav_paths) {
        std::remove(wp.c_str());
    }
    return 0;
}
