#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace fasih_adapt {

constexpr float kUnvoicedLf0 = -1.0e10f;

struct UtteranceFeatures {
    int num_frames = 0;
    int mcp_dim = 31;
    // Row-major [t * (3 * mcp_dim) + k] -> static (0..D-1), delta (D..2D-1), delta2 (2D..3D-1)
    std::vector<float> mcp_dyn;
    // Row-major [t * 3 + k] -> static, delta, delta2
    std::vector<float> lf0_dyn;
    // Row-major [t * 3 + k] -> 1 if defined (voiced) else 0
    std::vector<uint8_t> lf0_ok;
    // Per-frame active speech energy flag (true if above silence floor)
    std::vector<uint8_t> active;
};

bool read_wav_pcm16(const std::string& path,
                    std::vector<float>& out_samples,
                    int target_sr,
                    std::string& err_msg);

bool extract_features(const std::vector<float>& samples,
                      int sample_rate,
                      int frame_period,
                      int mcp_dim,
                      double alpha,
                      UtteranceFeatures& out_feats);

} // namespace fasih_adapt
