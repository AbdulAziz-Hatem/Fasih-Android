#include "fasih_align.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <limits>

namespace fasih_adapt {

bool is_pau_label(const std::string& full_label) {
    size_t dash = full_label.find('-');
    if (dash == std::string::npos) {
        return full_label == "pau" || full_label == "sil";
    }
    size_t plus = full_label.find('+', dash + 1);
    if (plus == std::string::npos) {
        return false;
    }
    std::string phone = full_label.substr(dash + 1, plus - dash - 1);
    return phone == "pau" || phone == "sil";
}

AlignmentResult align_utterance(const HtsVoiceModel& model,
                                const UtteranceFeatures& feats,
                                const std::vector<std::string>& full_labels) {
    AlignmentResult res;
    const int U = static_cast<int>(full_labels.size());
    const int ns = model.num_states();
    const int T = feats.num_frames;
    const int D = model.mcp_dim();
    const int S = U * ns;

    if (U == 0 || T < S || D <= 0) {
        res.ok = false;
        res.reject_reason = (U == 0) ? "empty_labels" : "audio_shorter_than_states";
        return res;
    }

    res.is_pau_unit.assign(U, 0);
    res.mcp_leaf_at_unit_state.assign(S, 0);
    res.lf0_leaf_at_unit_state.assign(S, 0);
    res.dur_leaf_at_unit.assign(U, 0);

    int non_pau = 0;
    for (int u = 0; u < U; ++u) {
        bool pau = is_pau_label(full_labels[u]);
        res.is_pau_unit[u] = pau ? 1 : 0;
        if (!pau) ++non_pau;
        res.dur_leaf_at_unit[u] = model.lookup_duration_leaf(full_labels[u]);
        for (int s = 0; s < ns; ++s) {
            res.mcp_leaf_at_unit_state[u * ns + s] = model.lookup_mcp_leaf(s, full_labels[u]);
            res.lf0_leaf_at_unit_state[u * ns + s] = model.lookup_lf0_leaf(s, full_labels[u]);
        }
    }
    res.non_pau_phones = non_pau;
    res.frames_per_phone = static_cast<double>(T) / static_cast<double>(std::max(1, non_pau));

    // Estimate global MCP static offset between user mic and Zayd prior to keep alignment EQ-invariant
    std::vector<double> user_mean(D, 0.0);
    int active_cnt = 0;
    const int mcp_stride = 3 * D;
    for (int t = 0; t < T; ++t) {
        if (!feats.active[t]) continue;
        const float* x = feats.mcp_dyn.data() + static_cast<size_t>(t) * mcp_stride;
        for (int d = 0; d < D; ++d) user_mean[d] += x[d];
        ++active_cnt;
    }
    std::vector<double> model_mean(D, 0.0);
    int mod_cnt = 0;
    for (int u = 0; u < U; ++u) {
        if (res.is_pau_unit[u]) continue;
        for (int s = 0; s < ns; ++s) {
            const float* pdf = model.mcp_pdf(s, res.mcp_leaf_at_unit_state[u * ns + s]);
            for (int d = 0; d < D; ++d) model_mean[d] += pdf[d];
            ++mod_cnt;
        }
    }
    std::vector<float> shift(D, 0.0f);
    if (active_cnt > 0 && mod_cnt > 0) {
        for (int d = 0; d < D; ++d) {
            shift[d] = static_cast<float>((user_mean[d] / active_cnt) - (model_mean[d] / mod_cnt));
        }
    }

    // Build skip edges over optional internal pause units
    std::vector<int> prev2(S, -1);
    for (int u = 1; u + 1 < U; ++u) {
        if (res.is_pau_unit[u]) {
            prev2[(u + 1) * ns] = u * ns - 1;
        }
    }

    // Precompute per-state constant & inverse variance for diagonal Gaussian (static + delta = 2*D)
    const int score_dims = 2 * D;
    std::vector<float> state_const(S, 0.0f);
    std::vector<const float*> state_mu(S, nullptr);
    std::vector<std::vector<float>> state_iv(S, std::vector<float>(score_dims, 1.0f));
    std::vector<float> state_v_logp(S, 0.0f);
    std::vector<float> state_uv_logp(S, 0.0f);

    for (int st = 0; st < S; ++st) {
        int s = st % ns;
        const float* pdf = model.mcp_pdf(s, res.mcp_leaf_at_unit_state[st]);
        state_mu[st] = pdf;
        double c = 0.0;
        for (int d = 0; d < score_dims; ++d) {
            double v = std::max(1.0e-4, static_cast<double>(pdf[mcp_stride + d]));
            state_iv[st][d] = static_cast<float>(1.0 / v);
            c += std::log(v);
        }
        state_const[st] = static_cast<float>(-0.5 * c);

        if (model.lf0_is_msd()) {
            const float* lpdf = model.lf0_pdf(s, res.lf0_leaf_at_unit_state[st]);
            double msd_w = std::max(0.02, std::min(0.98, static_cast<double>(lpdf[6])));
            state_v_logp[st] = static_cast<float>(std::log(msd_w));
            state_uv_logp[st] = static_cast<float>(std::log(1.0 - msd_w));
        }
    }

    // 5-state left-to-right Viterbi
    const double kNeg = -1.0e30;
    std::vector<double> dp(S, kNeg);
    std::vector<double> next_dp(S, kNeg);
    std::vector<int32_t> bp(static_cast<size_t>(T) * S, -1);

    auto frame_ll = [&](int t, int st) -> double {
        const float* x = feats.mcp_dyn.data() + static_cast<size_t>(t) * mcp_stride;
        const float* mu = state_mu[st];
        const float* iv = state_iv[st].data();
        double q = 0.0;
        for (int d = 0; d < D; ++d) {
            double diff = static_cast<double>(x[d] - shift[d]) - static_cast<double>(mu[d]);
            q += diff * diff * iv[d];
        }
        for (int d = D; d < score_dims; ++d) {
            double diff = static_cast<double>(x[d]) - static_cast<double>(mu[d]);
            q += diff * diff * iv[d];
        }
        double ll = static_cast<double>(state_const[st]) - 0.5 * q;
        if (model.lf0_is_msd()) {
            ll += feats.lf0_ok[t * 3] ? state_v_logp[st] : state_uv_logp[st];
        }
        return ll;
    };

    dp[0] = frame_ll(0, 0);
    // Allow skipping initial pau if first unit is pau and U > 1
    if (res.is_pau_unit[0] && U > 1) {
        dp[ns] = frame_ll(0, ns);
    }

    for (int t = 1; t < T; ++t) {
        std::fill(next_dp.begin(), next_dp.end(), kNeg);
        int32_t* bp_row = bp.data() + static_cast<size_t>(t) * S;
        for (int s = 0; s < S; ++s) {
            double best = dp[s];
            int arg = s;
            if (s > 0 && dp[s - 1] > best) {
                best = dp[s - 1];
                arg = s - 1;
            }
            int p2 = prev2[s];
            if (p2 >= 0 && dp[p2] > best) {
                best = dp[p2];
                arg = p2;
            }
            if (best > kNeg * 0.5) {
                next_dp[s] = best + frame_ll(t, s);
                bp_row[s] = arg;
            }
        }
        dp.swap(next_dp);
    }

    int end_state = S - 1;
    if (U > 1 && res.is_pau_unit[U - 1] && dp[S - 1 - ns] > dp[S - 1]) {
        end_state = S - 1 - ns;
    }
    if (dp[end_state] <= kNeg * 0.5) {
        res.ok = false;
        res.reject_reason = "viterbi_unreachable";
        return res;
    }

    res.ok = true;
    res.total_ll = dp[end_state];
    res.avg_ll_per_frame = res.total_ll / static_cast<double>(T);
    res.unit_at_frame.resize(T);
    res.hmm_state_at_frame.resize(T);

    int cur = end_state;
    for (int t = T - 1; t >= 0; --t) {
        res.unit_at_frame[t] = cur / ns;
        res.hmm_state_at_frame[t] = cur % ns;
        if (t > 0) {
            int prev = bp[static_cast<size_t>(t) * S + cur];
            cur = (prev >= 0) ? prev : std::max(0, cur - 1);
        }
    }
    return res;
}

void apply_alignment_reading_gate(std::vector<AlignmentResult>& alignments) {
    std::vector<double> scores;
    for (const auto& a : alignments) {
        if (!a.ok) continue;
        if (a.frames_per_phone >= 3.0 && a.frames_per_phone <= 55.0) {
            scores.push_back(a.avg_ll_per_frame);
        }
    }
    if (scores.empty()) return;

    std::sort(scores.begin(), scores.end());
    double med = scores[scores.size() / 2];
    std::vector<double> devs(scores.size());
    for (size_t i = 0; i < scores.size(); ++i) {
        devs[i] = std::abs(scores[i] - med);
    }
    std::sort(devs.begin(), devs.end());
    double mad = devs[devs.size() / 2];
    double min_allowed = med - 4.0 * std::max(mad, 8.0);

    for (auto& a : alignments) {
        if (!a.ok) continue;
        if (a.frames_per_phone < 3.0 || a.frames_per_phone > 55.0) {
            a.ok = false;
            a.reject_reason = "abnormal_speaking_rate";
        } else if (a.avg_ll_per_frame < min_allowed) {
            a.ok = false;
            a.reject_reason = "alignment_mismatch";
        }
    }
}

} // namespace fasih_adapt
