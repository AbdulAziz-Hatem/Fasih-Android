#include "fasih_adapt.hpp"

#include "fasih_align.hpp"
#include "fasih_features.hpp"
#include "fasih_hts_voice.hpp"

#include <algorithm>
#include <cmath>
#include <cerrno>
#include <fstream>
#include <sstream>
#include <sys/stat.h>
#include <vector>

namespace fasih_adapt {

namespace {

inline double clamp_d(double v, double lo, double hi) {
    return std::max(lo, std::min(hi, v));
}

bool make_dir_recursive(const std::string& path) {
    if (path.empty()) return false;
    std::string cur;
    size_t i = 0;
    if (path[0] == '/') {
        cur = "/";
        i = 1;
    }
    while (i <= path.size()) {
        size_t slash = path.find('/', i);
        std::string part = (slash == std::string::npos) ? path.substr(i) : path.substr(i, slash - i);
        if (!part.empty()) {
            if (!cur.empty() && cur.back() != '/') cur += '/';
            cur += part;
            if (::mkdir(cur.c_str(), 0755) != 0 && errno != EEXIST) {
                return false;
            }
        }
        if (slash == std::string::npos) break;
        i = slash + 1;
    }
    return true;
}

bool copy_file_bytes(const std::string& src, const std::string& dst) {
    std::ifstream ifs(src, std::ios::binary);
    if (!ifs.is_open()) return false;
    std::ofstream ofs(dst, std::ios::binary);
    if (!ofs.is_open()) return false;
    ofs << ifs.rdbuf();
    ofs.flush();
    return ofs.good();
}

std::string resolve_base_voice_data(const std::string& base_dir) {
    std::string p24 = base_dir + "/24000/voice.data";
    struct stat st;
    if (::stat(p24.c_str(), &st) == 0) return p24;
    std::string pvar = base_dir + "/variants/base.data";
    if (::stat(pvar.c_str(), &st) == 0) return pvar;
    return p24;
}

struct McpLeafStats {
    double count = 0.0;
    std::vector<double> sum_x; // 3 * D
};

struct Lf0LeafStats {
    double voiced_count = 0.0;
    double sum_lf0 = 0.0;
    double sum_d1 = 0.0;
    double sum_d2 = 0.0;
};

} // namespace

bool adapt_voice(const AdaptRequest& req,
                 AdaptResult& out,
                 ProgressCallback on_progress,
                 CancelCheck is_cancelled) {
    out = AdaptResult();
    out.total_utterances = static_cast<int>(req.wav_paths.size());

    auto report = [&](int pct, const std::string& stage) {
        if (on_progress) on_progress(pct, stage);
    };
    auto cancelled = [&]() -> bool {
        return is_cancelled && is_cancelled();
    };

    if (req.wav_paths.empty() || req.wav_paths.size() != req.utterance_labels.size()) {
        out.error_message = "Mismatched wav_paths and utterance_labels count";
        return false;
    }
    if (req.out_voice_name.empty() || req.out_voice_dir.empty()) {
        out.error_message = "Missing output voice directory or name";
        return false;
    }

    report(5, "loading_base_voice");
    HtsVoiceModel model;
    std::string err;
    std::string base_data_path = resolve_base_voice_data(req.base_voice_dir);
    if (!model.load(base_data_path, err)) {
        out.error_message = err;
        return false;
    }

    const int sr = model.sampling_frequency();
    const int fp = model.frame_period();
    const int ns = model.num_states();
    const int D = model.mcp_dim();
    const int mcp_stride = 3 * D;
    const double alpha = model.mcp_alpha();

    // 1. Extract features & align every utterance
    std::vector<UtteranceFeatures> all_feats(req.wav_paths.size());
    std::vector<AlignmentResult> all_aligns(req.wav_paths.size());

    for (size_t i = 0; i < req.wav_paths.size(); ++i) {
        if (cancelled()) {
            out.error_message = "Cancelled";
            return false;
        }
        int pct = 10 + static_cast<int>((45.0 * static_cast<double>(i + 1)) / req.wav_paths.size());
        report(pct, "aligning");

        std::vector<float> samples;
        if (!read_wav_pcm16(req.wav_paths[i], samples, sr, err)) {
            all_aligns[i].ok = false;
            all_aligns[i].reject_reason = "wav_read_failed";
            continue;
        }
        if (!extract_features(samples, sr, fp, D, alpha, all_feats[i])) {
            all_aligns[i].ok = false;
            all_aligns[i].reject_reason = "feature_extract_failed";
            continue;
        }
        all_aligns[i] = align_utterance(model, all_feats[i], req.utterance_labels[i]);
    }

    // 2. Reading-error gate across aligned utterances
    apply_alignment_reading_gate(all_aligns);

    int valid_cnt = 0;
    for (const auto& a : all_aligns) {
        if (a.ok) ++valid_cnt;
    }
    out.accepted_utterances = valid_cnt;
    out.rejected_utterances = out.total_utterances - valid_cnt;
    if (valid_cnt < req.min_valid_utterances) {
        out.error_message = "Too few valid aligned utterances (" + std::to_string(valid_cnt) +
                            " < " + std::to_string(req.min_valid_utterances) + ")";
        return false;
    }

    if (cancelled()) {
        out.error_message = "Cancelled";
        return false;
    }
    report(65, "adapting_cmllr");

    // 3. Stage 1A: Global Diagonal CMLLR for MCP[0..D-1]
    // Minimizes sum_t w * (x_d - (a_d * mu_d + b_d))^2 with L2 ridge prior toward (1, 0)
    std::vector<double> s_mm(D, 0.0), s_m1(D, 0.0), s_11(D, 0.0), s_mx(D, 0.0), s_1x(D, 0.0);
    double pred_non_pau_frames = 0.0;
    double actual_non_pau_frames = 0.0;
    std::vector<bool> dur_is_pau(model.duration_num_leaves(), false);
    std::vector<bool> dur_is_speech(model.duration_num_leaves(), false);

    std::vector<double> user_voiced_lf0;
    std::vector<double> model_voiced_lf0;

    for (size_t i = 0; i < req.wav_paths.size(); ++i) {
        if (!all_aligns[i].ok) continue;
        const auto& feats = all_feats[i];
        const auto& al = all_aligns[i];
        const int T = feats.num_frames;
        const int U = static_cast<int>(al.is_pau_unit.size());

        for (int u = 0; u < U; ++u) {
            int dl = al.dur_leaf_at_unit[u];
            if (dl >= 0 && static_cast<size_t>(dl) < model.duration_num_leaves()) {
                if (al.is_pau_unit[u]) {
                    dur_is_pau[dl] = true;
                } else {
                    dur_is_speech[dl] = true;
                    const float* dpdf = model.duration_pdf(dl);
                    for (int s = 0; s < ns; ++s) pred_non_pau_frames += dpdf[s];
                }
            }
        }

        for (int t = 0; t < T; ++t) {
            int u = al.unit_at_frame[t];
            int s = al.hmm_state_at_frame[t];
            if (al.is_pau_unit[u]) continue;
            actual_non_pau_frames += 1.0;
            if (!feats.active[t]) continue;

            int st = u * ns + s;
            int m_leaf = al.mcp_leaf_at_unit_state[st];
            const float* mpdf = model.mcp_pdf(s, m_leaf);
            const float* x = feats.mcp_dyn.data() + static_cast<size_t>(t) * mcp_stride;

            for (int d = 0; d < D; ++d) {
                double var = std::max(1.0e-4, static_cast<double>(mpdf[mcp_stride + d]));
                double w = 1.0 / var;
                double mu = static_cast<double>(mpdf[d]);
                double xv = static_cast<double>(x[d]);
                s_mm[d] += w * mu * mu;
                s_m1[d] += w * mu;
                s_11[d] += w;
                s_mx[d] += w * mu * xv;
                s_1x[d] += w * xv;
            }

            if (feats.lf0_ok[t * 3]) {
                int l_leaf = al.lf0_leaf_at_unit_state[st];
                const float* lpdf = model.lf0_pdf(s, l_leaf);
                if (!model.lf0_is_msd() || lpdf[6] > 0.45f) {
                    user_voiced_lf0.push_back(static_cast<double>(feats.lf0_dyn[t * 3]));
                    model_voiced_lf0.push_back(static_cast<double>(lpdf[0]));
                }
            }
        }
    }

    std::vector<double> cmllr_a(D, 1.0), cmllr_b(D, 0.0);
    for (int d = 0; d < D; ++d) {
        if (s_11[d] <= 1.0) continue;
        double avg_w = s_11[d] / std::max(1.0, actual_non_pau_frames);
        double prior = 50.0 * avg_w;
        if (d == 0) {
            // Keep c0 scale fixed at 1.0; apply gentle bounded loudness shift only
            cmllr_a[0] = 1.0;
            cmllr_b[0] = clamp_d((s_1x[0] - s_m1[0]) / (s_11[0] + prior), -0.8, 0.8);
        } else {
            // Solve 2x2 ridge system around (a=1, b=0)
            double A11 = s_mm[d] + prior;
            double A12 = s_m1[d];
            double A22 = s_11[d] + prior;
            double rhs1 = s_mx[d] + prior * 1.0;
            double rhs2 = s_1x[d];
            double det = A11 * A22 - A12 * A12;
            if (std::abs(det) > 1e-12) {
                double a = (rhs1 * A22 - rhs2 * A12) / det;
                double b = (A11 * rhs2 - A12 * rhs1) / det;
                cmllr_a[d] = clamp_d(a, 0.70, 1.40);
                cmllr_b[d] = clamp_d(b, -1.5, 1.5);
            }
        }
    }

    // Apply Diagonal CMLLR to ALL MCP leaves (visited and unvisited; variances stay frozen!)
    for (int s = 0; s < ns; ++s) {
        for (size_t k = 0; k < model.mcp_num_leaves(s); ++k) {
            float* pdf = model.mcp_pdf(s, k);
            for (int d = 0; d < D; ++d) {
                double a = cmllr_a[d];
                double b = cmllr_b[d];
                pdf[d] = static_cast<float>(a * pdf[d] + b);
                pdf[D + d] = static_cast<float>(a * pdf[D + d]);
                pdf[2 * D + d] = static_cast<float>(a * pdf[2 * D + d]);
            }
        }
    }

    // 4. Stage 1B: Global Log-F0 Shift & Pitch Range Match across ALL LF0 leaves
    double mu_u = 0.0, sd_u = 0.0, mu_z = 0.0, sd_z = 0.0;
    double shift_lf0 = 0.0, scale_lf0 = 1.0;
    if (user_voiced_lf0.size() >= 30 && model_voiced_lf0.size() >= 30) {
        double n = static_cast<double>(user_voiced_lf0.size());
        for (size_t i = 0; i < user_voiced_lf0.size(); ++i) {
            mu_u += user_voiced_lf0[i];
            mu_z += model_voiced_lf0[i];
        }
        mu_u /= n;
        mu_z /= n;
        for (size_t i = 0; i < user_voiced_lf0.size(); ++i) {
            double du = user_voiced_lf0[i] - mu_u;
            double dz = model_voiced_lf0[i] - mu_z;
            sd_u += du * du;
            sd_z += dz * dz;
        }
        sd_u = std::sqrt(sd_u / n);
        sd_z = std::sqrt(sd_z / n);

        shift_lf0 = clamp_d(mu_u - mu_z, -0.75, 0.75);
        scale_lf0 = clamp_d(sd_u / std::max(0.05, sd_z), 0.75, 1.35);
        out.user_f0_median_hz = std::exp(mu_u);
        out.f0_shift_log = shift_lf0;
        out.f0_scale = scale_lf0;

        for (int s = 0; s < ns; ++s) {
            for (size_t k = 0; k < model.lf0_num_leaves(s); ++k) {
                float* lpdf = model.lf0_pdf(s, k);
                lpdf[0] = static_cast<float>(mu_z + shift_lf0 + scale_lf0 * (lpdf[0] - mu_z));
                lpdf[1] = static_cast<float>(scale_lf0 * lpdf[1]);
                lpdf[2] = static_cast<float>(scale_lf0 * lpdf[2]);
            }
        }
    }

    // 5. Stage 1C: Global Speaking-Rate Match across non-pause DURATION leaves
    double dur_scale = 1.0;
    if (pred_non_pau_frames > 20.0 && actual_non_pau_frames > 20.0) {
        dur_scale = clamp_d(actual_non_pau_frames / pred_non_pau_frames, 0.75, 1.35);
        out.dur_scale = dur_scale;
        for (size_t dl = 0; dl < model.duration_num_leaves(); ++dl) {
            if (dur_is_pau[dl] && !dur_is_speech[dl]) continue;
            float* dpdf = model.duration_pdf(dl);
            for (int s = 0; s < ns; ++s) {
                dpdf[s] = std::max(1.0f, static_cast<float>(dpdf[s] * dur_scale));
            }
        }
    }

    report(80, "adapting_map");

    // 6. Stage 2: Bounded MAP Adaptation on visited leaves (frozen variances)
    std::vector<std::vector<McpLeafStats>> mcp_acc(ns);
    std::vector<std::vector<Lf0LeafStats>> lf0_acc(ns);
    for (int s = 0; s < ns; ++s) {
        mcp_acc[s].resize(model.mcp_num_leaves(s));
        lf0_acc[s].resize(model.lf0_num_leaves(s));
    }

    for (size_t i = 0; i < req.wav_paths.size(); ++i) {
        if (!all_aligns[i].ok) continue;
        const auto& feats = all_feats[i];
        const auto& al = all_aligns[i];
        const int T = feats.num_frames;
        for (int t = 0; t < T; ++t) {
            int u = al.unit_at_frame[t];
            int s = al.hmm_state_at_frame[t];
            if (al.is_pau_unit[u] || !feats.active[t]) continue;

            int st = u * ns + s;
            int ml = al.mcp_leaf_at_unit_state[st];
            auto& ms = mcp_acc[s][ml];
            if (ms.sum_x.empty()) ms.sum_x.assign(mcp_stride, 0.0);
            const float* x = feats.mcp_dyn.data() + static_cast<size_t>(t) * mcp_stride;
            ms.count += 1.0;
            for (int k = 0; k < mcp_stride; ++k) {
                ms.sum_x[k] += static_cast<double>(x[k]);
            }

            if (feats.lf0_ok[t * 3]) {
                int ll = al.lf0_leaf_at_unit_state[st];
                auto& ls = lf0_acc[s][ll];
                ls.voiced_count += 1.0;
                ls.sum_lf0 += static_cast<double>(feats.lf0_dyn[t * 3 + 0]);
                if (feats.lf0_ok[t * 3 + 1]) ls.sum_d1 += static_cast<double>(feats.lf0_dyn[t * 3 + 1]);
                if (feats.lf0_ok[t * 3 + 2]) ls.sum_d2 += static_cast<double>(feats.lf0_dyn[t * 3 + 2]);
            }
        }
    }

    int mcp_updated = 0;
    int lf0_updated = 0;
    for (int s = 0; s < ns; ++s) {
        for (size_t k = 0; k < mcp_acc[s].size(); ++k) {
            const auto& ms = mcp_acc[s][k];
            if (ms.count < 12.0 || ms.sum_x.empty()) continue;
            float* pdf = model.mcp_pdf(s, k);
            for (int idx = 0; idx < mcp_stride; ++idx) {
                int base_d = idx % D;
                double tau = (base_d == 0) ? (req.tau_mcp * 2.0) : req.tau_mcp;
                double prior = static_cast<double>(pdf[idx]);
                double umean = ms.sum_x[idx] / ms.count;
                double updated = (tau * prior + ms.count * umean) / (tau + ms.count);
                double max_step = (base_d == 0) ? 0.5 : 1.5;
                pdf[idx] = static_cast<float>(clamp_d(updated, prior - max_step, prior + max_step));
            }
            ++mcp_updated;
        }
        for (size_t k = 0; k < lf0_acc[s].size(); ++k) {
            const auto& ls = lf0_acc[s][k];
            if (ls.voiced_count < 10.0) continue;
            float* lpdf = model.lf0_pdf(s, k);
            if (model.lf0_is_msd() && lpdf[6] < 0.25f) continue;
            double prior = static_cast<double>(lpdf[0]);
            double umean = ls.sum_lf0 / ls.voiced_count;
            double updated = (req.tau_lf0 * prior + ls.voiced_count * umean) / (req.tau_lf0 + ls.voiced_count);
            lpdf[0] = static_cast<float>(clamp_d(updated, prior - 0.45, prior + 0.45));
            ++lf0_updated;
        }
    }
    out.mcp_leaves_updated = mcp_updated;
    out.lf0_leaves_updated = lf0_updated;

    if (!model.validate_finite()) {
        out.error_message = "Adapted model failed finite/variance sanity check";
        return false;
    }

    report(92, "writing_voice");
    std::string out24 = req.out_voice_dir + "/24000";
    if (!make_dir_recursive(out24)) {
        out.error_message = "Failed creating output voice directory: " + out24;
        return false;
    }

    std::string out_data_path = out24 + "/voice.data";
    if (!model.save(out_data_path, err)) {
        out.error_message = err;
        return false;
    }

    // Copy bpf.txt and voice.params cleanly from base voice
    copy_file_bytes(req.base_voice_dir + "/24000/bpf.txt", out24 + "/bpf.txt");
    std::string base_params = req.base_voice_dir + "/voice.params";
    if (!copy_file_bytes(base_params, req.out_voice_dir + "/voice.params")) {
        std::ofstream pf(req.out_voice_dir + "/voice.params");
        pf << "beta=0.25\ngain=1.0\nvolume=1.25\n";
    }

    {
        std::ofstream inf(req.out_voice_dir + "/voice.info");
        if (!inf.is_open()) {
            out.error_message = "Cannot write voice.info";
            return false;
        }
        std::string g = (req.gender == "female") ? "female" : "male";
        inf << "name=" << req.out_voice_name << "\n"
            << "language=Arabic\n"
            << "gender=" << g << "\n"
            << "format=4\n"
            << "revision=1\n";
    }

    out.success = true;
    out.out_voice_data_path = out_data_path;
    report(100, "done");
    return true;
}

} // namespace fasih_adapt
