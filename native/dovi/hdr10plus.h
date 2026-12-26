#pragma once

#include <libdovi/rpu_parser.h>
#include <vector>

// Returns one unescaped HEVC prefix SEI NAL (excluding the Annex B start code).
// Empty if this RPU does not describe a supported HDR10 base layer.
std::vector<uint8_t> hdr10PlusFromRpu(const DoviRpuOpaque* rpu);
