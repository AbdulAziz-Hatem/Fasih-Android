#pragma once

#include <cstdint>
#include <map>
#include <string>
#include <utility>
#include <vector>

namespace fasih_adapt {

struct HtsQuestion {
    std::string name;
    std::vector<std::string> patterns;
};

struct HtsTreeNode {
    int id = 0; // 0, -1, -2, ...
    std::string question_name;
    bool no_is_leaf = false;
    bool yes_is_leaf = false;
    int no_target = 0;  // node id (<= 0) or 1-based leaf id (> 0)
    int yes_target = 0; // node id (<= 0) or 1-based leaf id (> 0)
};

struct HtsStateTree {
    int state_num = 2; // 2-based HTS state index (2..6), or 2 for duration
    std::string pattern; // e.g. "*"
    std::map<int, HtsTreeNode> nodes;
    int single_leaf = 0; // >0 if degenerate 1-leaf tree
};

struct HtsTreeSet {
    std::map<std::string, HtsQuestion> questions;
    std::vector<HtsStateTree> trees; // indexed by state (0..num_trees-1)
};

struct ByteRange {
    size_t start = 0;
    size_t end = 0; // inclusive byte offset from [DATA]\n
    bool valid = false;
};

/**
 * Self-contained reader, tree-walker, and safe writer for HTS_VOICE_VERSION:1.0 files
 * (such as Zayd/24000/voice.data and Fasih Compact base.data).
 */
class HtsVoiceModel {
public:
    bool load(const std::string& voice_data_path, std::string& err_msg);
    bool save(const std::string& out_voice_data_path, std::string& err_msg) const;
    bool validate_finite() const;

    int sampling_frequency() const { return sampling_frequency_; }
    int frame_period() const { return frame_period_; }
    int num_states() const { return num_states_; }
    int mcp_dim() const { return mcp_dim_; }
    int lf0_dim() const { return lf0_dim_; }
    int bap_dim() const { return bap_dim_; }
    bool lf0_is_msd() const { return lf0_is_msd_; }
    double mcp_alpha() const { return mcp_alpha_; }

    // 0-based state (0..num_states-1) -> 0-based leaf index (< npdf[state])
    int lookup_duration_leaf(const std::string& label) const;
    int lookup_mcp_leaf(int state_idx, const std::string& label) const;
    int lookup_lf0_leaf(int state_idx, const std::string& label) const;

    // PDF accessors: each leaf has length:
    //   duration: 2 * num_states (means[0..4], vars[5..9])
    //   mcp:      mcp_dim * 3 * 2 (means[0..3*D-1], vars[3*D..6*D-1])
    //   lf0:      (1 * 3 * 2 + (lf0_is_msd ? 1 : 0))
    size_t duration_num_leaves() const { return duration_pdfs_.size(); }
    float* duration_pdf(size_t leaf_idx) { return duration_pdfs_[leaf_idx].data(); }
    const float* duration_pdf(size_t leaf_idx) const { return duration_pdfs_[leaf_idx].data(); }

    size_t mcp_num_leaves(int state_idx) const { return mcp_pdfs_[state_idx].size(); }
    float* mcp_pdf(int state_idx, size_t leaf_idx) { return mcp_pdfs_[state_idx][leaf_idx].data(); }
    const float* mcp_pdf(int state_idx, size_t leaf_idx) const { return mcp_pdfs_[state_idx][leaf_idx].data(); }

    size_t lf0_num_leaves(int state_idx) const { return lf0_pdfs_[state_idx].size(); }
    float* lf0_pdf(int state_idx, size_t leaf_idx) { return lf0_pdfs_[state_idx][leaf_idx].data(); }
    const float* lf0_pdf(int state_idx, size_t leaf_idx) const { return lf0_pdfs_[state_idx][leaf_idx].data(); }

    static bool wildcard_match(const std::string& pattern, const std::string& text);

private:
    std::vector<uint8_t> raw_bytes_;
    size_t data_offset_ = 0;

    int sampling_frequency_ = 24000;
    int frame_period_ = 120;
    int num_states_ = 5;
    int mcp_dim_ = 31;
    int lf0_dim_ = 1;
    int bap_dim_ = 7;
    int mcp_wins_ = 3;
    int lf0_wins_ = 3;
    int bap_wins_ = 3;
    bool mcp_is_msd_ = false;
    bool lf0_is_msd_ = true;
    bool bap_is_msd_ = false;
    double mcp_alpha_ = 0.466;

    ByteRange pos_dur_pdf_, pos_dur_tree_;
    ByteRange pos_mcp_pdf_, pos_mcp_tree_;
    ByteRange pos_lf0_pdf_, pos_lf0_tree_;
    ByteRange pos_bap_pdf_, pos_bap_tree_;

    HtsTreeSet dur_tree_;
    HtsTreeSet mcp_tree_;
    HtsTreeSet lf0_tree_;

    std::vector<std::vector<float>> duration_pdfs_;
    std::vector<std::vector<std::vector<float>>> mcp_pdfs_; // [state][leaf][val]
    std::vector<std::vector<std::vector<float>>> lf0_pdfs_; // [state][leaf][val]
    std::vector<std::vector<std::vector<float>>> bap_pdfs_; // [state][leaf][val]

    static bool parse_trees(const std::string& text, int expected_states, HtsTreeSet& out, std::string& err_msg);
    static int walk_tree(const HtsTreeSet& ts, int state_idx, const std::string& label);
    static bool parse_pdf_block(const uint8_t* ptr, size_t len, int num_trees, int vec_stride,
                                std::vector<std::vector<std::vector<float>>>& out, std::string& err_msg);
    static void write_pdf_block(uint8_t* dst, size_t expected_len,
                                const std::vector<std::vector<std::vector<float>>>& pdfs);
};

} // namespace fasih_adapt
