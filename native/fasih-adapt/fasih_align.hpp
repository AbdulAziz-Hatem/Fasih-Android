#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "fasih_features.hpp"
#include "fasih_hts_voice.hpp"

namespace fasih_adapt {

struct AlignmentResult {
    bool ok = false;
    std::string reject_reason;
    double total_ll = 0.0;
    double avg_ll_per_frame = -1e9;
    double frames_per_phone = 0.0;
    int non_pau_phones = 0;
    std::vector<int> unit_at_frame;      // 0..U-1
    std::vector<int> hmm_state_at_frame; // 0..num_states-1
    std::vector<int> mcp_leaf_at_unit_state; // [U * num_states]
    std::vector<int> lf0_leaf_at_unit_state; // [U * num_states]
    std::vector<int> dur_leaf_at_unit;       // [U]
    std::vector<uint8_t> is_pau_unit;        // [U]
};

bool is_pau_label(const std::string& full_label);

AlignmentResult align_utterance(const HtsVoiceModel& model,
                                const UtteranceFeatures& feats,
                                const std::vector<std::string>& full_labels);

/**
 * Flags utterances with abnormal speaking rate or outlier alignment score
 * (compensating for the absence of an on-device ASR verifier).
 */
void apply_alignment_reading_gate(std::vector<AlignmentResult>& alignments);

} // namespace fasih_adapt
