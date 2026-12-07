#pragma once

#include <functional>
#include <string>
#include <vector>

namespace fasih_adapt {

struct AdaptRequest {
    std::string base_voice_dir;  // e.g. .../voices/Arabic/Zayd
    std::string out_voice_dir;   // e.g. .../voices/Arabic/MyVoice
    std::string out_voice_name;  // e.g. MyVoice
    std::string gender = "male"; // "male" or "female"
    std::vector<std::string> wav_paths;
    std::vector<std::vector<std::string>> utterance_labels;

    int min_valid_utterances = 5;
    double tau_mcp = 18.0;
    double tau_lf0 = 12.0;
};

struct AdaptResult {
    bool success = false;
    std::string error_message;
    int total_utterances = 0;
    int accepted_utterances = 0;
    int rejected_utterances = 0;
    int mcp_leaves_updated = 0;
    int lf0_leaves_updated = 0;
    double f0_shift_log = 0.0;
    double f0_scale = 1.0;
    double dur_scale = 1.0;
    double user_f0_median_hz = 0.0;
    std::string out_voice_data_path;
};

using ProgressCallback = std::function<void(int percent, const std::string& stage)>;
using CancelCheck = std::function<bool()>;

bool adapt_voice(const AdaptRequest& req,
                 AdaptResult& out,
                 ProgressCallback on_progress = nullptr,
                 CancelCheck is_cancelled = nullptr);

} // namespace fasih_adapt
