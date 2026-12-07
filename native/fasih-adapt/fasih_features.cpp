#include "fasih_features.hpp"

#include <algorithm>
#include <cmath>
#include <complex>
#include <cstdint>
#include <cstring>
#include <fstream>

namespace fasih_adapt {

namespace {

constexpr double kPi = 3.14159265358979323846;

inline uint16_t u16_le(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

inline uint32_t u32_le(const uint8_t* p) {
    return static_cast<uint32_t>(p[0])
         | (static_cast<uint32_t>(p[1]) << 8)
         | (static_cast<uint32_t>(p[2]) << 16)
         | (static_cast<uint32_t>(p[3]) << 24);
}

void fft_radix2(std::vector<std::complex<double>>& a, bool inverse) {
    const size_t n = a.size();
    for (size_t i = 1, j = 0; i < n; ++i) {
        size_t bit = n >> 1;
        for (; j & bit; bit >>= 1) {
            j ^= bit;
        }
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (size_t len = 2; len <= n; len <<= 1) {
        double ang = 2.0 * kPi / static_cast<double>(len) * (inverse ? 1.0 : -1.0);
        std::complex<double> wlen(std::cos(ang), std::sin(ang));
        for (size_t i = 0; i < n; i += len) {
            std::complex<double> w(1.0, 0.0);
            for (size_t j = 0; j < len / 2; ++j) {
                std::complex<double> u = a[i + j];
                std::complex<double> v = a[i + j + len / 2] * w;
                a[i + j] = u + v;
                a[i + j + len / 2] = u - v;
                w *= wlen;
            }
        }
    }
    if (inverse) {
        const double inv_n = 1.0 / static_cast<double>(n);
        for (auto& x : a) x *= inv_n;
    }
}

void linear_resample(const std::vector<float>& src, int src_sr, int dst_sr, std::vector<float>& dst) {
    if (src.empty() || src_sr <= 0 || src_sr == dst_sr) {
        dst = src;
        return;
    }
    double ratio = static_cast<double>(dst_sr) / static_cast<double>(src_sr);
    size_t out_n = std::max<size_t>(1, static_cast<size_t>(std::llround(src.size() * ratio)));
    dst.resize(out_n);
    for (size_t i = 0; i < out_n; ++i) {
        double pos = static_cast<double>(i) / ratio;
        size_t idx = static_cast<size_t>(pos);
        double frac = pos - static_cast<double>(idx);
        if (idx + 1 < src.size()) {
            dst[i] = static_cast<float>(src[idx] * (1.0 - frac) + src[idx + 1] * frac);
        } else {
            dst[i] = src[std::min(idx, src.size() - 1)];
        }
    }
}

// Standard SPTK Oppenheim frequency-warping transform (ceps -> mel-cepstrum)
void freqt_cepstrum(const double* c, int cep_order, double* mc, int mc_order, double alpha) {
    std::vector<double> g(mc_order + 1, 0.0);
    std::fill(mc, mc + mc_order + 1, 0.0);
    const double b = 1.0 - alpha * alpha;
    for (int i = cep_order; i >= 0; --i) {
        if (mc_order >= 0) {
            g[0] = mc[0];
            mc[0] = c[i] + alpha * g[0];
        }
        if (mc_order >= 1) {
            g[1] = mc[1];
            mc[1] = b * g[0] + alpha * g[1];
        }
        for (int j = 2; j <= mc_order; ++j) {
            g[j] = mc[j];
            mc[j] = g[j - 1] + alpha * (g[j] - mc[j - 1]);
        }
    }
}

} // namespace

bool read_wav_pcm16(const std::string& path,
                    std::vector<float>& out_samples,
                    int target_sr,
                    std::string& err_msg) {
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) {
        err_msg = "Cannot open WAV file: " + path;
        return false;
    }
    std::streamsize sz = ifs.tellg();
    if (sz < 44) {
        err_msg = "WAV file too small: " + path;
        return false;
    }
    ifs.seekg(0, std::ios::beg);
    std::vector<uint8_t> bytes(static_cast<size_t>(sz));
    if (!ifs.read(reinterpret_cast<char*>(bytes.data()), sz)) {
        err_msg = "Failed reading WAV bytes: " + path;
        return false;
    }
    if (std::memcmp(bytes.data(), "RIFF", 4) != 0 || std::memcmp(bytes.data() + 8, "WAVE", 4) != 0) {
        err_msg = "Invalid RIFF/WAVE header: " + path;
        return false;
    }

    uint16_t audio_fmt = 0;
    uint16_t channels = 0;
    uint32_t sample_rate = 0;
    uint16_t bits_per_sample = 0;
    size_t data_pos = 0;
    uint32_t data_size = 0;

    size_t pos = 12;
    while (pos + 8 <= bytes.size()) {
        uint32_t chunk_size = u32_le(bytes.data() + pos + 4);
        if (std::memcmp(bytes.data() + pos, "fmt ", 4) == 0 && pos + 8 + 16 <= bytes.size()) {
            audio_fmt = u16_le(bytes.data() + pos + 8);
            channels = u16_le(bytes.data() + pos + 10);
            sample_rate = u32_le(bytes.data() + pos + 12);
            bits_per_sample = u16_le(bytes.data() + pos + 22);
        } else if (std::memcmp(bytes.data() + pos, "data", 4) == 0) {
            data_pos = pos + 8;
            data_size = std::min<uint32_t>(chunk_size, static_cast<uint32_t>(bytes.size() - data_pos));
            break;
        }
        size_t step = 8 + static_cast<size_t>(chunk_size) + (chunk_size & 1u);
        if (step < 8) break;
        pos += step;
    }

    if (audio_fmt != 1 || bits_per_sample != 16 || channels == 0 || sample_rate == 0 || data_pos == 0 || data_size < 2) {
        err_msg = "Unsupported WAV format (requires PCM-16): " + path;
        return false;
    }

    size_t total_frames = data_size / (2u * channels);
    std::vector<float> mono(total_frames, 0.0f);
    const double inv = 1.0 / 32768.0;
    for (size_t i = 0; i < total_frames; ++i) {
        double acc = 0.0;
        for (uint16_t ch = 0; ch < channels; ++ch) {
            size_t off = data_pos + (i * channels + ch) * 2;
            int16_t s = static_cast<int16_t>(u16_le(bytes.data() + off));
            acc += static_cast<double>(s);
        }
        mono[i] = static_cast<float>((acc / channels) * inv);
    }

    linear_resample(mono, static_cast<int>(sample_rate), target_sr, out_samples);
    return !out_samples.empty();
}

bool extract_features(const std::vector<float>& samples,
                      int sample_rate,
                      int frame_period,
                      int mcp_dim,
                      double alpha,
                      UtteranceFeatures& out) {
    if (samples.empty() || sample_rate <= 0 || frame_period <= 0 || mcp_dim <= 0) {
        return false;
    }
    const int T = static_cast<int>((samples.size() + frame_period - 1) / frame_period);
    out.num_frames = T;
    out.mcp_dim = mcp_dim;
    out.mcp_dyn.assign(static_cast<size_t>(T) * 3 * mcp_dim, 0.0f);
    out.lf0_dyn.assign(static_cast<size_t>(T) * 3, 0.0f);
    out.lf0_ok.assign(static_cast<size_t>(T) * 3, 0);
    out.active.assign(static_cast<size_t>(T), 0);

    // 1. Mel-cepstrum (MCP) via 25 ms Hanning window + 1024-pt FFT + SPTK freqt
    const int win_len = (sample_rate * 25) / 1000; // 600 at 24 kHz
    const int fft_n = 1024;
    const int cep_order = 63;
    std::vector<double> hann(win_len);
    for (int i = 0; i < win_len; ++i) {
        hann[i] = 0.5 * (1.0 - std::cos((2.0 * kPi * i) / (win_len - 1)));
    }

    std::vector<float> mcp_static(static_cast<size_t>(T) * mcp_dim, 0.0f);
    std::vector<std::complex<double>> spec(fft_n);
    std::vector<double> ceps(cep_order + 1);
    std::vector<double> mc(mcp_dim);

    // Precompute frame peak RMS for active gate
    double max_rms = 1e-6;
    std::vector<double> frame_rms(T, 0.0);
    for (int t = 0; t < T; ++t) {
        int center = t * frame_period;
        int s0 = center - win_len / 2;
        double sum_sq = 0.0;
        for (int i = 0; i < win_len; ++i) {
            int idx = s0 + i;
            double v = (idx >= 0 && idx < static_cast<int>(samples.size())) ? samples[idx] : 0.0;
            sum_sq += v * v;
        }
        frame_rms[t] = std::sqrt(sum_sq / win_len);
        if (frame_rms[t] > max_rms) max_rms = frame_rms[t];
    }
    const double active_thresh = std::max(0.008, max_rms * 0.04);

    for (int t = 0; t < T; ++t) {
        if (frame_rms[t] >= active_thresh) out.active[t] = 1;
        int center = t * frame_period;
        int s0 = center - win_len / 2;
        std::fill(spec.begin(), spec.end(), std::complex<double>(0.0, 0.0));
        for (int i = 0; i < win_len; ++i) {
            int idx = s0 + i;
            double v = (idx >= 0 && idx < static_cast<int>(samples.size())) ? samples[idx] * 32768.0 : 0.0;
            spec[i] = std::complex<double>(v * hann[i], 0.0);
        }
        fft_radix2(spec, false);
        for (int k = 0; k < fft_n; ++k) {
            double mag2 = std::norm(spec[k]);
            spec[k] = std::complex<double>(0.5 * std::log(mag2 + 1e-8), 0.0);
        }
        fft_radix2(spec, true);
        ceps[0] = spec[0].real();
        for (int i = 1; i <= cep_order; ++i) {
            ceps[i] = 2.0 * spec[i].real();
        }
        freqt_cepstrum(ceps.data(), cep_order, mc.data(), mcp_dim - 1, alpha);
        for (int d = 0; d < mcp_dim; ++d) {
            mcp_static[t * mcp_dim + d] = static_cast<float>(mc[d]);
        }
    }

    // Dynamic windows for MCP: {1.0}, {-0.5, 0, 0.5}, {1, -2, 1}
    for (int t = 0; t < T; ++t) {
        int tp = std::max(0, t - 1);
        int tn = std::min(T - 1, t + 1);
        float* dst = out.mcp_dyn.data() + static_cast<size_t>(t) * 3 * mcp_dim;
        for (int d = 0; d < mcp_dim; ++d) {
            float xm = mcp_static[tp * mcp_dim + d];
            float x0 = mcp_static[t * mcp_dim + d];
            float xp = mcp_static[tn * mcp_dim + d];
            dst[d] = x0;
            dst[mcp_dim + d] = 0.5f * (xp - xm);
            dst[2 * mcp_dim + d] = xp - 2.0f * x0 + xm;
        }
    }

    // 2. Log-F0 via 2x-decimated YIN (12 kHz, 10 ms hop interpolated to 5 ms grid) for ~8x mobile speedup
    const int ds_sr = sample_rate / 2;
    const int ds_len = static_cast<int>(samples.size() / 2);
    std::vector<float> ds_samples(ds_len);
    for (int i = 0; i < ds_len; ++i) {
        ds_samples[i] = 0.5f * (samples[2 * i] + samples[2 * i + 1]);
    }
    const int yin_win = (ds_sr * 40) / 1000; // 480 at 12 kHz
    const int yin_half = yin_win / 2;
    const int min_lag = std::max(2, ds_sr / 450);
    const int max_lag = std::min(yin_half - 1, ds_sr / 55);
    std::vector<float> raw_lf0(T, kUnvoicedLf0);
    std::vector<double> d_arr(max_lag + 1, 0.0);
    std::vector<double> cmndf(max_lag + 1, 1.0);

    for (int t = 0; t < T; t += 2) {
        if (!out.active[t] && (t + 1 >= T || !out.active[t + 1])) continue;
        int center = (t * frame_period) / 2;
        int s0 = center - yin_half;
        if (s0 < 0 || s0 + yin_win > ds_len) continue;

        const float* frame = ds_samples.data() + s0;
        double running = 0.0;
        for (int tau = 1; tau <= max_lag; ++tau) {
            double acc = 0.0;
            for (int j = 0; j < yin_half; ++j) {
                double diff = static_cast<double>(frame[j]) - static_cast<double>(frame[j + tau]);
                acc += diff * diff;
            }
            d_arr[tau] = acc;
            running += acc;
            cmndf[tau] = (running > 1e-12) ? (acc * tau / running) : 1.0;
        }
        int best_tau = -1;
        for (int tau = min_lag; tau < max_lag; ++tau) {
            if (cmndf[tau] < 0.16) {
                while (tau + 1 < max_lag && cmndf[tau + 1] < cmndf[tau]) {
                    ++tau;
                }
                best_tau = tau;
                break;
            }
        }
        if (best_tau > 0) {
            double tau_f = static_cast<double>(best_tau);
            if (best_tau > 1 && best_tau < max_lag) {
                double a = cmndf[best_tau - 1], b = cmndf[best_tau], c = cmndf[best_tau + 1];
                double denom = 2.0 * (a - 2.0 * b + c);
                if (std::abs(denom) > 1e-12) {
                    tau_f += std::max(-0.5, std::min(0.5, (a - c) / denom));
                }
            }
            double f0 = static_cast<double>(ds_sr) / tau_f;
            if (f0 >= 55.0 && f0 <= 450.0) {
                float lf0_val = static_cast<float>(std::log(f0));
                if (out.active[t]) raw_lf0[t] = lf0_val;
                if (t + 1 < T && out.active[t + 1]) raw_lf0[t + 1] = lf0_val;
            }
        }
    }
    // Linearly bridge single unvoiced odd frames between two voiced even frames
    for (int t = 1; t + 1 < T; t += 2) {
        if (out.active[t] && raw_lf0[t - 1] > -1e9f && raw_lf0[t + 1] > -1e9f) {
            raw_lf0[t] = 0.5f * (raw_lf0[t - 1] + raw_lf0[t + 1]);
        }
    }

    // 5-frame median smoothing to suppress isolated octave jumps
    std::vector<float> smooth_lf0 = raw_lf0;
    for (int t = 0; t < T; ++t) {
        if (raw_lf0[t] <= -1e9f) continue;
        std::vector<float> nb;
        for (int k = std::max(0, t - 2); k <= std::min(T - 1, t + 2); ++k) {
            if (raw_lf0[k] > -1e9f) nb.push_back(raw_lf0[k]);
        }
        if (nb.size() >= 3) {
            std::sort(nb.begin(), nb.end());
            float med = nb[nb.size() / 2];
            if (std::abs(raw_lf0[t] - med) > 0.35f) {
                smooth_lf0[t] = med;
            }
        }
    }

    for (int t = 0; t < T; ++t) {
        bool v = smooth_lf0[t] > -1e9f;
        if (v) {
            out.lf0_dyn[t * 3 + 0] = smooth_lf0[t];
            out.lf0_ok[t * 3 + 0] = 1;
        }
        if (t >= 1 && t + 1 < T && v && smooth_lf0[t - 1] > -1e9f && smooth_lf0[t + 1] > -1e9f) {
            out.lf0_dyn[t * 3 + 1] = 0.5f * (smooth_lf0[t + 1] - smooth_lf0[t - 1]);
            out.lf0_dyn[t * 3 + 2] = smooth_lf0[t + 1] - 2.0f * smooth_lf0[t] + smooth_lf0[t - 1];
            out.lf0_ok[t * 3 + 1] = 1;
            out.lf0_ok[t * 3 + 2] = 1;
        }
    }

    return true;
}

} // namespace fasih_adapt
