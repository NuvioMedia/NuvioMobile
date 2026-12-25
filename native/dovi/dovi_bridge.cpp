// The NuvioTV libdovi bridge adapted to MediaCodec direct input buffers.
// No shared mutable playback state. Only changed NALs and OBUs are moved.
#include "hdr10plus.h"
#include <jni.h>
#include <libdovi/rpu_parser.h>
#include <cstdint>
#include <cstring>
#include <memory>
#include <vector>

namespace {
using Bytes = std::vector<uint8_t>;
using Rpu = std::unique_ptr<DoviRpuOpaque, decltype(&dovi_rpu_free)>;
using Nal = std::unique_ptr<const DoviData, decltype(&dovi_data_free)>;

static inline bool dovi_has_nonzero_l5(const DoviRpuOpaque* rpu) {
    const DoviVdrDmData* dm = dovi_rpu_get_vdr_dm_data(rpu);
    if (dm == nullptr) {
        return false;
    }
    const DoviExtMetadataBlockLevel5* l5 = dm->dm_data.level5;
    const bool nonzero = (l5 != nullptr) && (
        l5->active_area_left_offset != 0U ||
        l5->active_area_right_offset != 0U ||
        l5->active_area_top_offset != 0U ||
        l5->active_area_bottom_offset != 0U
    );
    dovi_rpu_free_vdr_dm_data(dm);
    return nonzero;
}

// Zero non-zero Dolby Vision Level 5 (active area / letterbox) offsets.
// When L5 offsets extend past the actual matte or remain non-zero on cropped streams,
// TV Dolby Vision pipelines exclude the top/bottom edge of the active picture from
// dynamic tone mapping, producing a translucent darker horizontal band at the border.
static inline bool dovi_zero_l5_if_needed(DoviRpuOpaque* rpu) {
    if (!dovi_has_nonzero_l5(rpu)) {
        return false;
    }
    return dovi_rpu_set_active_area_offsets(rpu, 0U, 0U, 0U, 0U) == 0;
}

// Low byte is the source profile, then EL and CM version nibbles.
int inspect(const DoviRpuOpaque* rpu) {
    int guessedProfile = 0;
    int elTypeCode = 0; // 0 = none, 1 = MEL, 2 = FEL
    const DoviRpuDataHeader* header = dovi_rpu_get_header(rpu);
    if (header != nullptr) {
        guessedProfile = static_cast<int>(header->guessed_profile);
        if (header->el_type != nullptr) {
            if (std::strcmp(header->el_type, "MEL") == 0) {
                elTypeCode = 1;
            } else if (std::strcmp(header->el_type, "FEL") == 0) {
                elTypeCode = 2;
            }
        }
        dovi_rpu_free_header(header);
    }

    int cmVersionCode = 0; // 0 = unknown, 1 = CMv2.9, 2 = CMv4.0
    const DoviVdrDmData* dm = dovi_rpu_get_vdr_dm_data(rpu);
    if (dm != nullptr) {
        const bool isCmv40 = (dm->dm_data.level254 != nullptr) ||
            (dm->dm_data.level3 != nullptr) ||
            (dm->dm_data.level8.len > 0U) ||
            (dm->dm_data.level9 != nullptr) ||
            (dm->dm_data.level10.len > 0U) ||
            (dm->dm_data.level11 != nullptr);
        cmVersionCode = isCmv40 ? 2 : 1;
        dovi_rpu_free_vdr_dm_data(dm);
    }


    if (guessedProfile <= 0) {
        return -1;
    }

    return static_cast<jint>(
        (guessedProfile & 0xFF) |
        ((elTypeCode & 0x0F) << 8) |
        ((cmVersionCode & 0x0F) << 12)
    );
}

static std::vector<uint8_t> unescape_rbsp(const uint8_t* data, size_t nalOffset, size_t nalSize) {
    std::vector<uint8_t> rbsp;
    if (nalSize < 3) {
        for (size_t i = 0; i < nalSize; ++i) rbsp.push_back(data[nalOffset + i]);
        return rbsp;
    }
    rbsp.reserve(nalSize);
    rbsp.push_back(data[nalOffset]);
    rbsp.push_back(data[nalOffset + 1]);
    size_t i = nalOffset + 2;
    size_t end = nalOffset + nalSize;
    while (i < end) {
        if (i + 2 < end && data[i] == 0x00 && data[i + 1] == 0x00 && data[i + 2] == 0x03) {
            rbsp.push_back(0x00);
            rbsp.push_back(0x00);
            i += 3;
        } else {
            rbsp.push_back(data[i]);
            i++;
        }
    }
    return rbsp;
}

static std::vector<uint8_t> escape_rbsp(const std::vector<uint8_t>& rbsp) {
    std::vector<uint8_t> escaped;
    if (rbsp.size() <= 2) return rbsp;
    escaped.reserve(rbsp.size() * 3 / 2);
    escaped.push_back(rbsp[0]);
    escaped.push_back(rbsp[1]);

    int consecutiveZeros = 0;
    if (rbsp[0] == 0) consecutiveZeros++;
    if (rbsp[1] == 0) {
        consecutiveZeros = (consecutiveZeros == 1) ? 2 : 1;
    } else {
        consecutiveZeros = 0;
    }

    for (size_t j = 2; j < rbsp.size(); ++j) {
        uint8_t b = rbsp[j];
        if (consecutiveZeros == 2 && b <= 3) {
            escaped.push_back(0x03);
            consecutiveZeros = 0;
        }
        escaped.push_back(b);
        if (b == 0) {
            consecutiveZeros++;
        } else {
            consecutiveZeros = 0;
        }
    }
    return escaped;
}

static bool matchesSignature(const std::vector<uint8_t>& rbspData, size_t payloadStart, const uint8_t* sig, size_t sigLen) {
    if (payloadStart + sigLen > rbspData.size()) return false;
    for (size_t i = 0; i < sigLen; ++i) {
        if (rbspData[payloadStart + i] != sig[i]) return false;
    }
    return true;
}

static bool filterSeiNal(const uint8_t* data, size_t nalOffset, size_t nalSize, Bytes* filteredNal) {
    if (nalSize < 3) return false;

    std::vector<uint8_t> rbspData = unescape_rbsp(data, nalOffset, nalSize);
    size_t rbspEnd = rbspData.size();

    std::vector<uint8_t> outRbsp;
    outRbsp.push_back(rbspData[0]);
    outRbsp.push_back(rbspData[1]);

    size_t pos = 2;
    bool hasHdr10Plus = false;
    const uint8_t HDR10_PLUS_SIG[] = {0xB5, 0x00, 0x3C, 0x00, 0x01};
    const size_t HDR10_PLUS_SIG_LEN = 5;

    while (pos < rbspEnd) {
        if (rbspEnd - pos == 1 && rbspData[pos] == 0x80) break;

        size_t msgStart = pos;

        size_t payloadType = 0;
        while (pos < rbspEnd) {
            uint8_t b = rbspData[pos++];
            payloadType += b;
            if (b != 0xFF) break;
        }

        size_t payloadSize = 0;
        while (pos < rbspEnd) {
            uint8_t b = rbspData[pos++];
            payloadSize += b;
            if (b != 0xFF) break;
        }

        if (pos + payloadSize > rbspEnd) return false;
        size_t payloadStart = pos;
        pos += payloadSize;
        size_t msgEnd = pos;

        if (payloadType == 4 &&
            payloadSize >= HDR10_PLUS_SIG_LEN &&
            matchesSignature(rbspData, payloadStart, HDR10_PLUS_SIG, HDR10_PLUS_SIG_LEN)
        ) {
            if (!filteredNal) {
                // Only a complete application 4 message preempts conversion.
                if (payloadSize >= 7 && rbspData[payloadStart + 5] == 4) return true;
            } else {
                hasHdr10Plus = true;
            }
        } else if (filteredNal) {
            outRbsp.insert(outRbsp.end(), rbspData.begin() + msgStart, rbspData.begin() + msgEnd);
        }
    }

    if (!filteredNal || !hasHdr10Plus) return false;
    if (outRbsp.size() <= 2) {
        filteredNal->clear();
        return true;
    }

    outRbsp.push_back(0x80);
    *filteredNal = escape_rbsp(outRbsp);
    return true;
}

static int findStartCode(const uint8_t* data, int from, int limit) {
    int i = from;
    while (i + 2 < limit) {
        if (data[i] == 0 && data[i + 1] == 0) {
            if (data[i + 2] == 1) return i;
            if (i + 3 < limit && data[i + 2] == 0 && data[i + 3] == 1) return i;
        }
        i++;
    }
    return -1;
}

static int startCodeLength(const uint8_t* data, int offset, int limit) {
    if (offset + 3 < limit &&
        data[offset] == 0 &&
        data[offset + 1] == 0 &&
        data[offset + 2] == 0 &&
        data[offset + 3] == 1
    ) return 4;
    return 3;
}


// libdovi 3.3.2 accepts 0..4. Negative mode means no profile conversion.
constexpr int STRIP_DV = 1;
constexpr int ZERO_L5 = 2;
constexpr int STRIP_HDR10_PLUS = 4;
constexpr int INSPECT = 8;
constexpr int ALLOW_MEL_RETRY = 16;
constexpr int AV1 = 32;
constexpr int GENERATE_HDR10_PLUS = 64;
// High word of the JNI result, above the Dolby Vision inspection bits.
constexpr int GENERATED_HDR10_PLUS = 1 << 16;
constexpr int ORIGINAL_HDR10_PLUS = 1 << 17;

Rpu parseRpu(const uint8_t* nal, int length) {
    if (length < 3 || length > 65536) return Rpu(nullptr, dovi_rpu_free);
    Bytes normalized;
    if (nal[0] != 0x7C || nal[1] != 1) {
        normalized.assign(nal, nal + length);
        normalized[0] = 0x7C;
        normalized[1] = 1;
        nal = normalized.data();
    }
    Rpu rpu(dovi_parse_unspec62_nalu(nal, length), dovi_rpu_free);
    if (rpu && dovi_rpu_get_error(rpu.get())) rpu.reset();
    return rpu;
}

bool transformRpu(const uint8_t* nal, int length, int mode, int flags,
                  Bytes& output, int& metadata, Bytes& hdr10Plus) {
    Rpu rpu = parseRpu(nal, length);
    if (!rpu) return mode < 0;
    if (flags & INSPECT) metadata = inspect(rpu.get());
    if (flags & STRIP_DV) {
        if ((flags & GENERATE_HDR10_PLUS) && hdr10Plus.empty()) {
            hdr10Plus = hdr10PlusFromRpu(rpu.get());
        }
        return true;
    }
    if (mode >= 0 && dovi_convert_rpu_with_mode(rpu.get(), mode) != 0) {
        if (mode != 2 || !(flags & ALLOW_MEL_RETRY)) return false;
        rpu = parseRpu(nal, length);
        if (!rpu || dovi_convert_rpu_with_mode(rpu.get(), 1) != 0) return false;
    }
    bool zeroed = (flags & ZERO_L5) && dovi_zero_l5_if_needed(rpu.get());
    if (mode < 0 && !zeroed) return true;
    Nal result(dovi_write_unspec62_nalu(rpu.get()), dovi_data_free);
    if (!result || !result->data || result->len < 3 || result->len > 65536) return mode < 0;
    output.assign(result->data, result->data + result->len);
    if (mode < 0) {
        // L5-only processing must preserve the source layer.
        output[0] = nal[0];
        output[1] = nal[1];
    }
    return true;
}

int processHevc(uint8_t* data, int size, int capacity, int mode, int flags, int& metadata) {
    const bool generate = (flags & GENERATE_HDR10_PLUS) && !(flags & STRIP_HDR10_PLUS);
    bool originalHdr10Plus = false;
    Bytes hdr10Plus;
    int firstSlice = -1;
    int start = findStartCode(data, 0, size);
    while (start >= 0) {
        const int nal = start + startCodeLength(data, start, size);
        if (size - nal < 2) break;
        int next = findStartCode(data, nal + 2, size);
        const int end = next < 0 ? size : next;
        const int type = (data[nal] >> 1) & 63;
        const bool enhancement = (data[nal] & 1) || (data[nal + 1] >> 3) || type == 63;
        if (type <= 31 && !enhancement && firstSlice < 0) firstSlice = start;
        bool drop = false;
        Bytes replacement;
        if (type == 62) {
            drop = flags & STRIP_DV;
            if (mode >= 0 || (flags & (INSPECT | ZERO_L5)) || (generate && !originalHdr10Plus)) {
                if (!transformRpu(data + nal, end - nal, mode, flags, replacement, metadata, hdr10Plus)) {
                    return -1;
                }
            }
        } else if (enhancement && (mode >= 0 || (flags & STRIP_DV))) {
            drop = true;
        } else if (type == 39 || type == 40) {
            if (flags & STRIP_HDR10_PLUS) {
                if (filterSeiNal(data, nal, end - nal, &replacement)) drop = replacement.empty();
            } else if (generate && !originalHdr10Plus) {
                originalHdr10Plus = filterSeiNal(data, nal, end - nal, nullptr);
            }
        }
        if (drop || !replacement.empty()) {
            const int destination = drop ? start : nal;
            const int delta = static_cast<int>(replacement.size()) - (end - destination);
            if (delta > capacity - size) return -1;
            if (delta != 0) std::memmove(data + end + delta, data + end, size - end);
            if (!drop) std::memcpy(data + destination, replacement.data(), replacement.size());
            size += delta;
            if (next >= 0) next += delta;
        }
        start = next;
    }
    // RPUs can follow the picture (including Matroska BlockAdditional). Insert the
    // prefix SEI before the first base-layer VCL of this same access unit, after its
    // parameter sets. A hybrid's authored metadata takes precedence over estimates.
    if (generate && firstSlice >= 0) {
        if (originalHdr10Plus) {
            metadata |= ORIGINAL_HDR10_PLUS;
        } else if (!hdr10Plus.empty()) {
            const Bytes escaped = escape_rbsp(hdr10Plus);
            const int count = 4 + static_cast<int>(escaped.size());
            if (count <= capacity - size) {
                auto* dest = data + firstSlice;
                std::memmove(dest + count, dest, size - firstSlice);
                std::memcpy(dest, "\x00\x00\x00\x01", 4);
                std::memcpy(dest + 4, escaped.data(), escaped.size());
                metadata |= GENERATED_HDR10_PLUS;
                size += count;
            }
        }
    }
    return size;
}

// Validate all AV1 OBU boundaries before removing targeted T.35 metadata.
int stripAv1Metadata(uint8_t* data, int size, int flags) {
    static const uint8_t hdr10Plus[] = {4, 0xB5, 0, 0x3C, 0, 1};
    // Dolby's provider code is shared with other data. Require the RPU EMDF prefix.
    static const uint8_t dovi[] = {4, 0xB5, 0, 0x3B, 0, 0, 8, 0, 0x37, 0xCD, 8};
    std::vector<std::pair<int, int>> removed;
    int pos = 0;
    while (pos < size) {
        const int begin = pos;
        const uint8_t header = data[pos++];
        if (header & 0x81) return size;
        if (header & 4) {
            if (pos == size) return size;
            ++pos;
        }
        uint64_t length = size - pos;
        if (header & 2) {
            length = 0;
            for (int shift = 0; ; shift += 7) {
                if (pos == size || shift > 49) return size;
                uint8_t b = data[pos++];
                length |= static_cast<uint64_t>(b & 127) << shift;
                if (!(b & 128)) break;
            }
        }
        if (length > static_cast<uint64_t>(size - pos)) return size;
        if (((header >> 3) & 15) == 5) {
            const auto matches = [&](const auto& signature) {
                return length >= sizeof(signature) &&
                    std::memcmp(data + pos, signature, sizeof(signature)) == 0;
            };
            if (((flags & STRIP_HDR10_PLUS) && matches(hdr10Plus)) ||
                ((flags & STRIP_DV) && matches(dovi))) {
                removed.emplace_back(begin, pos + length);
            }
        }
        pos += static_cast<int>(length);
    }
    int offset = 0;
    for (size_t i = 0; i < removed.size(); ++i) {
        const auto [begin, end] = removed[i];
        int next = i + 1 < removed.size() ? removed[i + 1].first : size;
        offset += end - begin;
        std::memmove(data + end - offset, data + end, next - end);
    }
    return size - offset;
}
}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_DoviBridge_process(
        JNIEnv* env, jobject, jobject buffer, jint length, jint mode, jint flags) {
    auto* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    if (!data || length < 0 || length > capacity || capacity > INT32_MAX || mode < -1 || mode > 4) {
        return -1;
    }
    int metadata = 0;
    const int size = flags & AV1
        ? stripAv1Metadata(data, length, flags)
        : processHevc(data, length, static_cast<int>(capacity), mode, flags, metadata);
    if (size < 0) return -1;
    return (static_cast<jlong>(metadata > 0 ? metadata : 0) << 32) | static_cast<uint32_t>(size);
}
