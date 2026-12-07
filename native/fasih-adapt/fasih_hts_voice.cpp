#include "fasih_hts_voice.hpp"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <sstream>

namespace fasih_adapt {

namespace {

inline std::string trim_copy(const std::string& s) {
    size_t a = 0;
    while (a < s.size() && (s[a] == ' ' || s[a] == '\t' || s[a] == '\r' || s[a] == '\n')) {
        ++a;
    }
    size_t b = s.size();
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t' || s[b - 1] == '\r' || s[b - 1] == '\n')) {
        --b;
    }
    return s.substr(a, b - a);
}

inline uint32_t read_u32_le(const uint8_t* p) {
    return static_cast<uint32_t>(p[0])
         | (static_cast<uint32_t>(p[1]) << 8)
         | (static_cast<uint32_t>(p[2]) << 16)
         | (static_cast<uint32_t>(p[3]) << 24);
}

inline float read_f32_le(const uint8_t* p) {
    uint32_t u = read_u32_le(p);
    float f = 0.0f;
    std::memcpy(&f, &u, sizeof(float));
    return f;
}

inline void write_f32_le(uint8_t* p, float f) {
    uint32_t u = 0;
    std::memcpy(&u, &f, sizeof(float));
    p[0] = static_cast<uint8_t>(u & 0xFF);
    p[1] = static_cast<uint8_t>((u >> 8) & 0xFF);
    p[2] = static_cast<uint8_t>((u >> 16) & 0xFF);
    p[3] = static_cast<uint8_t>((u >> 24) & 0xFF);
}

bool parse_range(const std::string& s, ByteRange& out) {
    size_t dash = s.find('-');
    if (dash == std::string::npos) return false;
    out.start = static_cast<size_t>(std::strtoull(s.substr(0, dash).c_str(), nullptr, 10));
    out.end = static_cast<size_t>(std::strtoull(s.substr(dash + 1).c_str(), nullptr, 10));
    out.valid = (out.end >= out.start);
    return out.valid;
}

int extract_leaf_index_1based(const std::string& tok) {
    std::string inner = tok;
    if (inner.size() >= 2 && inner.front() == '"' && inner.back() == '"') {
        inner = inner.substr(1, inner.size() - 2);
    }
    size_t pos = inner.rfind('_');
    if (pos == std::string::npos || pos + 1 >= inner.size()) {
        return 1;
    }
    return std::atoi(inner.substr(pos + 1).c_str());
}

} // namespace

bool HtsVoiceModel::wildcard_match(const std::string& pattern, const std::string& text) {
    size_t p = 0, t = 0, star_p = std::string::npos, star_t = 0;
    while (t < text.size()) {
        if (p < pattern.size() && (pattern[p] == '?' || pattern[p] == text[t])) {
            ++p;
            ++t;
        } else if (p < pattern.size() && pattern[p] == '*') {
            star_p = p++;
            star_t = t;
        } else if (star_p != std::string::npos) {
            p = star_p + 1;
            t = ++star_t;
        } else {
            return false;
        }
    }
    while (p < pattern.size() && pattern[p] == '*') {
        ++p;
    }
    return p == pattern.size();
}

bool HtsVoiceModel::load(const std::string& voice_data_path, std::string& err_msg) {
    std::ifstream ifs(voice_data_path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) {
        err_msg = "Cannot open base voice.data: " + voice_data_path;
        return false;
    }
    std::streamsize sz = ifs.tellg();
    if (sz <= 64) {
        err_msg = "voice.data file is empty or too small";
        return false;
    }
    ifs.seekg(0, std::ios::beg);
    raw_bytes_.resize(static_cast<size_t>(sz));
    if (!ifs.read(reinterpret_cast<char*>(raw_bytes_.data()), sz)) {
        err_msg = "Failed reading voice.data bytes";
        return false;
    }

    // Locate [DATA]\n or [DATA]\r\n
    const std::string marker_lf = "[DATA]\n";
    const std::string marker_crlf = "[DATA]\r\n";
    data_offset_ = std::string::npos;
    for (size_t i = 0; i + marker_lf.size() <= raw_bytes_.size(); ++i) {
        if (raw_bytes_[i] == '[') {
            if (i + marker_crlf.size() <= raw_bytes_.size() &&
                std::memcmp(raw_bytes_.data() + i, marker_crlf.data(), marker_crlf.size()) == 0) {
                data_offset_ = i + marker_crlf.size();
                break;
            }
            if (std::memcmp(raw_bytes_.data() + i, marker_lf.data(), marker_lf.size()) == 0) {
                data_offset_ = i + marker_lf.size();
                break;
            }
        }
    }
    if (data_offset_ == std::string::npos) {
        err_msg = "Missing [DATA] section in voice.data";
        return false;
    }

    std::string header(reinterpret_cast<const char*>(raw_bytes_.data()), data_offset_);
    std::istringstream hss(header);
    std::string line;
    std::string section;
    while (std::getline(hss, line)) {
        line = trim_copy(line);
        if (line.empty()) continue;
        if (line.front() == '[' && line.back() == ']') {
            section = line;
            continue;
        }
        size_t colon = line.find(':');
        if (colon == std::string::npos) continue;
        std::string key = trim_copy(line.substr(0, colon));
        std::string val = trim_copy(line.substr(colon + 1));

        if (section == "[GLOBAL]") {
            if (key == "SAMPLING_FREQUENCY") sampling_frequency_ = std::atoi(val.c_str());
            else if (key == "FRAME_PERIOD") frame_period_ = std::atoi(val.c_str());
            else if (key == "NUM_STATES") num_states_ = std::atoi(val.c_str());
        } else if (section == "[STREAM]") {
            if (key == "VECTOR_LENGTH[MCP]") mcp_dim_ = std::atoi(val.c_str());
            else if (key == "VECTOR_LENGTH[LF0]") lf0_dim_ = std::atoi(val.c_str());
            else if (key == "VECTOR_LENGTH[BAP]") bap_dim_ = std::atoi(val.c_str());
            else if (key == "IS_MSD[MCP]") mcp_is_msd_ = (std::atoi(val.c_str()) != 0);
            else if (key == "IS_MSD[LF0]") lf0_is_msd_ = (std::atoi(val.c_str()) != 0);
            else if (key == "IS_MSD[BAP]") bap_is_msd_ = (std::atoi(val.c_str()) != 0);
            else if (key == "NUM_WINDOWS[MCP]") mcp_wins_ = std::atoi(val.c_str());
            else if (key == "NUM_WINDOWS[LF0]") lf0_wins_ = std::atoi(val.c_str());
            else if (key == "NUM_WINDOWS[BAP]") bap_wins_ = std::atoi(val.c_str());
            else if (key == "OPTION[MCP]") {
                size_t ap = val.find("ALPHA=");
                if (ap != std::string::npos) {
                    mcp_alpha_ = std::atof(val.substr(ap + 6).c_str());
                }
            }
        } else if (section == "[POSITION]") {
            if (key == "DURATION_PDF") parse_range(val, pos_dur_pdf_);
            else if (key == "DURATION_TREE") parse_range(val, pos_dur_tree_);
            else if (key == "STREAM_PDF[MCP]") parse_range(val, pos_mcp_pdf_);
            else if (key == "STREAM_TREE[MCP]") parse_range(val, pos_mcp_tree_);
            else if (key == "STREAM_PDF[LF0]") parse_range(val, pos_lf0_pdf_);
            else if (key == "STREAM_TREE[LF0]") parse_range(val, pos_lf0_tree_);
            else if (key == "STREAM_PDF[BAP]") parse_range(val, pos_bap_pdf_);
            else if (key == "STREAM_TREE[BAP]") parse_range(val, pos_bap_tree_);
        }
    }

    if (!pos_dur_pdf_.valid || !pos_mcp_pdf_.valid || !pos_lf0_pdf_.valid ||
        !pos_dur_tree_.valid || !pos_mcp_tree_.valid || !pos_lf0_tree_.valid) {
        err_msg = "Incomplete [POSITION] entries in voice.data";
        return false;
    }

    auto slice_str = [&](const ByteRange& r) -> std::string {
        size_t abs_end = data_offset_ + r.end + 1;
        if (abs_end > raw_bytes_.size()) return "";
        return std::string(reinterpret_cast<const char*>(raw_bytes_.data() + data_offset_ + r.start),
                           r.end - r.start + 1);
    };

    if (!parse_trees(slice_str(pos_dur_tree_), 1, dur_tree_, err_msg)) return false;
    if (!parse_trees(slice_str(pos_mcp_tree_), num_states_, mcp_tree_, err_msg)) return false;
    if (!parse_trees(slice_str(pos_lf0_tree_), num_states_, lf0_tree_, err_msg)) return false;

    auto check_bounds = [&](const ByteRange& r) {
        return r.valid && (data_offset_ + r.end + 1 <= raw_bytes_.size());
    };
    if (!check_bounds(pos_dur_pdf_) || !check_bounds(pos_mcp_pdf_) || !check_bounds(pos_lf0_pdf_)) {
        err_msg = "PDF offsets exceed voice.data size";
        return false;
    }

    std::vector<std::vector<std::vector<float>>> dur_wrapped;
    if (!parse_pdf_block(raw_bytes_.data() + data_offset_ + pos_dur_pdf_.start,
                         pos_dur_pdf_.end - pos_dur_pdf_.start + 1,
                         1, num_states_ * 2, dur_wrapped, err_msg)) {
        return false;
    }
    duration_pdfs_ = std::move(dur_wrapped[0]);

    int mcp_stride = mcp_dim_ * mcp_wins_ * 2 + (mcp_is_msd_ ? 1 : 0);
    if (!parse_pdf_block(raw_bytes_.data() + data_offset_ + pos_mcp_pdf_.start,
                         pos_mcp_pdf_.end - pos_mcp_pdf_.start + 1,
                         num_states_, mcp_stride, mcp_pdfs_, err_msg)) {
        return false;
    }

    int lf0_stride = lf0_dim_ * lf0_wins_ * 2 + (lf0_is_msd_ ? 1 : 0);
    if (!parse_pdf_block(raw_bytes_.data() + data_offset_ + pos_lf0_pdf_.start,
                         pos_lf0_pdf_.end - pos_lf0_pdf_.start + 1,
                         num_states_, lf0_stride, lf0_pdfs_, err_msg)) {
        return false;
    }

    if (pos_bap_pdf_.valid && check_bounds(pos_bap_pdf_)) {
        int bap_stride = bap_dim_ * bap_wins_ * 2 + (bap_is_msd_ ? 1 : 0);
        if (!parse_pdf_block(raw_bytes_.data() + data_offset_ + pos_bap_pdf_.start,
                             pos_bap_pdf_.end - pos_bap_pdf_.start + 1,
                             num_states_, bap_stride, bap_pdfs_, err_msg)) {
            return false;
        }
    }

    return true;
}

bool HtsVoiceModel::parse_pdf_block(const uint8_t* ptr, size_t len, int num_trees, int vec_stride,
                                    std::vector<std::vector<std::vector<float>>>& out, std::string& err_msg) {
    if (len < static_cast<size_t>(num_trees) * 4) {
        err_msg = "PDF block header too short";
        return false;
    }
    out.assign(num_trees, {});
    size_t offset = static_cast<size_t>(num_trees) * 4;
    size_t total_pdfs = 0;
    std::vector<uint32_t> counts(num_trees, 0);
    for (int t = 0; t < num_trees; ++t) {
        counts[t] = read_u32_le(ptr + t * 4);
        total_pdfs += counts[t];
    }
    size_t expected = offset + total_pdfs * static_cast<size_t>(vec_stride) * 4;
    if (expected != len) {
        err_msg = "PDF block size mismatch";
        return false;
    }
    for (int t = 0; t < num_trees; ++t) {
        out[t].resize(counts[t]);
        for (uint32_t k = 0; k < counts[t]; ++k) {
            out[t][k].resize(vec_stride);
            for (int v = 0; v < vec_stride; ++v) {
                out[t][k][v] = read_f32_le(ptr + offset);
                offset += 4;
            }
        }
    }
    return true;
}

void HtsVoiceModel::write_pdf_block(uint8_t* dst, size_t expected_len,
                                    const std::vector<std::vector<std::vector<float>>>& pdfs) {
    size_t offset = pdfs.size() * 4;
    for (size_t t = 0; t < pdfs.size(); ++t) {
        for (size_t k = 0; k < pdfs[t].size(); ++k) {
            for (size_t v = 0; v < pdfs[t][k].size(); ++v) {
                if (offset + 4 <= expected_len) {
                    write_f32_le(dst + offset, pdfs[t][k][v]);
                }
                offset += 4;
            }
        }
    }
}

bool HtsVoiceModel::parse_trees(const std::string& text, int expected_states, HtsTreeSet& out, std::string& err_msg) {
    out.questions.clear();
    out.trees.clear();
    std::istringstream iss(text);
    std::string raw_line;
    bool in_tree = false;
    HtsStateTree cur_tree;

    while (std::getline(iss, raw_line)) {
        std::string line = trim_copy(raw_line);
        if (line.empty()) continue;

        if (!in_tree && line.rfind("QS ", 0) == 0) {
            size_t brace_open = line.find('{');
            size_t brace_close = line.rfind('}');
            if (brace_open == std::string::npos || brace_close == std::string::npos || brace_close <= brace_open) {
                continue;
            }
            std::string qname = trim_copy(line.substr(3, brace_open - 3));
            std::string body = line.substr(brace_open + 1, brace_close - brace_open - 1);
            HtsQuestion q;
            q.name = qname;
            size_t pos = 0;
            while (pos < body.size()) {
                size_t q1 = body.find('"', pos);
                if (q1 == std::string::npos) break;
                size_t q2 = body.find('"', q1 + 1);
                if (q2 == std::string::npos) break;
                q.patterns.push_back(body.substr(q1 + 1, q2 - q1 - 1));
                pos = q2 + 1;
            }
            out.questions[q.name] = std::move(q);
        } else if (!in_tree && line.find('[') != std::string::npos && line.find(']') != std::string::npos) {
            cur_tree = HtsStateTree();
            size_t lb = line.find('[');
            size_t rb = line.find(']', lb);
            std::string pat = trim_copy(line.substr(0, lb));
            if (pat.size() >= 2 && pat.front() == '{' && pat.back() == '}') {
                pat = pat.substr(1, pat.size() - 2);
            }
            cur_tree.pattern = pat.empty() ? "*" : pat;
            cur_tree.state_num = std::atoi(line.substr(lb + 1, rb - lb - 1).c_str());
            if (line.find('{', rb) != std::string::npos) {
                in_tree = true;
            }
        } else if (!in_tree && line == "{") {
            in_tree = true;
        } else if (in_tree) {
            if (line == "}") {
                out.trees.push_back(std::move(cur_tree));
                in_tree = false;
                continue;
            }
            if (line == "{") continue;
            // Handle single-leaf degenerate tree: { "leaf_1" }
            if (line.front() == '"') {
                cur_tree.single_leaf = extract_leaf_index_1based(line);
                continue;
            }
            std::istringstream lss(line);
            int node_id = 0;
            std::string qname, no_tok, yes_tok;
            if (!(lss >> node_id >> qname >> no_tok >> yes_tok)) {
                continue;
            }
            HtsTreeNode node;
            node.id = node_id;
            node.question_name = qname;
            if (!no_tok.empty() && no_tok.front() == '"') {
                node.no_is_leaf = true;
                node.no_target = extract_leaf_index_1based(no_tok);
            } else {
                node.no_is_leaf = false;
                node.no_target = std::atoi(no_tok.c_str());
            }
            if (!yes_tok.empty() && yes_tok.front() == '"') {
                node.yes_is_leaf = true;
                node.yes_target = extract_leaf_index_1based(yes_tok);
            } else {
                node.yes_is_leaf = false;
                node.yes_target = std::atoi(yes_tok.c_str());
            }
            cur_tree.nodes[node.id] = std::move(node);
        }
    }

    if (static_cast<int>(out.trees.size()) < expected_states) {
        err_msg = "Parsed fewer HTS trees than expected states";
        return false;
    }
    return true;
}

int HtsVoiceModel::walk_tree(const HtsTreeSet& ts, int state_idx, const std::string& label) {
    if (state_idx < 0 || state_idx >= static_cast<int>(ts.trees.size())) {
        return 0;
    }
    const HtsStateTree& tree = ts.trees[state_idx];
    if (tree.single_leaf > 0 || tree.nodes.empty()) {
        return tree.single_leaf > 0 ? tree.single_leaf - 1 : 0;
    }
    int cur = 0;
    for (int depth = 0; depth < 256; ++depth) {
        auto it = tree.nodes.find(cur);
        if (it == tree.nodes.end()) {
            return 0;
        }
        const HtsTreeNode& node = it->second;
        bool ans = false;
        auto qit = ts.questions.find(node.question_name);
        if (qit != ts.questions.end()) {
            for (const auto& pat : qit->second.patterns) {
                if (wildcard_match(pat, label)) {
                    ans = true;
                    break;
                }
            }
        }
        if (ans) {
            if (node.yes_is_leaf) return std::max(0, node.yes_target - 1);
            cur = node.yes_target;
        } else {
            if (node.no_is_leaf) return std::max(0, node.no_target - 1);
            cur = node.no_target;
        }
    }
    return 0;
}

int HtsVoiceModel::lookup_duration_leaf(const std::string& label) const {
    return walk_tree(dur_tree_, 0, label);
}

int HtsVoiceModel::lookup_mcp_leaf(int state_idx, const std::string& label) const {
    return walk_tree(mcp_tree_, state_idx, label);
}

int HtsVoiceModel::lookup_lf0_leaf(int state_idx, const std::string& label) const {
    return walk_tree(lf0_tree_, state_idx, label);
}

bool HtsVoiceModel::validate_finite() const {
    for (const auto& p : duration_pdfs_) {
        for (size_t i = 0; i < p.size(); ++i) {
            if (!std::isfinite(p[i])) return false;
            if (i >= static_cast<size_t>(num_states_) && p[i] <= 0.0f) return false;
        }
    }
    int mcp_half = mcp_dim_ * mcp_wins_;
    for (const auto& st : mcp_pdfs_) {
        for (const auto& p : st) {
            for (size_t i = 0; i < p.size(); ++i) {
                if (!std::isfinite(p[i])) return false;
                if (i >= static_cast<size_t>(mcp_half) && i < static_cast<size_t>(2 * mcp_half) && p[i] <= 0.0f) {
                    return false;
                }
            }
        }
    }
    int lf0_half = lf0_dim_ * lf0_wins_;
    for (const auto& st : lf0_pdfs_) {
        for (const auto& p : st) {
            for (size_t i = 0; i < p.size(); ++i) {
                if (!std::isfinite(p[i])) return false;
                if (i >= static_cast<size_t>(lf0_half) && i < static_cast<size_t>(2 * lf0_half) && p[i] <= 0.0f) {
                    return false;
                }
            }
        }
    }
    return true;
}

bool HtsVoiceModel::save(const std::string& out_voice_data_path, std::string& err_msg) const {
    if (!validate_finite()) {
        err_msg = "Refusing to write voice.data: non-finite or invalid variance values detected";
        return false;
    }
    std::vector<uint8_t> out_bytes = raw_bytes_;

    std::vector<std::vector<std::vector<float>>> dur_wrapped(1);
    dur_wrapped[0] = duration_pdfs_;
    write_pdf_block(out_bytes.data() + data_offset_ + pos_dur_pdf_.start,
                    pos_dur_pdf_.end - pos_dur_pdf_.start + 1, dur_wrapped);

    write_pdf_block(out_bytes.data() + data_offset_ + pos_mcp_pdf_.start,
                    pos_mcp_pdf_.end - pos_mcp_pdf_.start + 1, mcp_pdfs_);

    write_pdf_block(out_bytes.data() + data_offset_ + pos_lf0_pdf_.start,
                    pos_lf0_pdf_.end - pos_lf0_pdf_.start + 1, lf0_pdfs_);

    std::string tmp_path = out_voice_data_path + ".tmp";
    std::ofstream ofs(tmp_path, std::ios::binary);
    if (!ofs.is_open()) {
        err_msg = "Cannot open output voice.data for writing: " + tmp_path;
        return false;
    }
    ofs.write(reinterpret_cast<const char*>(out_bytes.data()), static_cast<std::streamsize>(out_bytes.size()));
    ofs.flush();
    bool ok = ofs.good();
    ofs.close();
    if (!ok) {
        std::remove(tmp_path.c_str());
        err_msg = "Failed writing voice.data bytes";
        return false;
    }
    if (std::rename(tmp_path.c_str(), out_voice_data_path.c_str()) != 0) {
        std::remove(tmp_path.c_str());
        err_msg = "Failed renaming output voice.data";
        return false;
    }
    return true;
}

} // namespace fasih_adapt
