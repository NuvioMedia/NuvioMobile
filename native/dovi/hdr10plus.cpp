#include "hdr10plus.h"
#include <algorithm>
#include <cmath>
#include <memory>

namespace {
class Payload {
public:
    std::vector<uint8_t> bytes;

    void put(uint32_t value, int width) {
        for (int i = width - 1; i >= 0; --i) {
            if (offset == 0) bytes.push_back(0);
            bytes.back() |= ((value >> i) & 1) << (7 - offset);
            offset = (offset + 1) & 7;
        }
    }

private:
    unsigned offset = 0;
};

// ST 2084 EOTF. L1 uses 12-bit PQ, ST 2094-40 linear values use tenths of a nit.
uint32_t linearLight(double code) {
    const double x = std::pow(code / 4095.0, 32.0 / 2523.0);
    const double y = std::max(x - 3424.0 / 4096.0, 0.0) / (2413.0 / 128.0 - 2392.0 / 128.0 * x);
    return static_cast<uint32_t>(std::lround(100000.0 * std::pow(y, 16384.0 / 2610.0)));
}
}  // namespace

std::vector<uint8_t> hdr10PlusFromRpu(const DoviRpuOpaque* rpu) {
    const std::unique_ptr<const DoviRpuDataHeader, decltype(&dovi_rpu_free_header)>
        header(dovi_rpu_get_header(rpu), dovi_rpu_free_header);
    if (!header || (header->guessed_profile != 7 && header->guessed_profile != 8) ||
        header->bl_video_full_range_flag) return {};
    const std::unique_ptr<const DoviVdrDmData, decltype(&dovi_rpu_free_vdr_dm_data)>
        dm(dovi_rpu_get_vdr_dm_data(rpu), dovi_rpu_free_vdr_dm_data);
    if (!dm || !dm->dm_data.level1) return {};
    const auto& l1 = *dm->dm_data.level1;
    if (l1.min_pq > l1.avg_pq || l1.avg_pq > l1.max_pq || l1.max_pq > 4095) return {};
    const auto peak = linearLight(l1.max_pq);
    if (!peak) return {};

    // HDR10+ Profile A, application 4 version 1. One window without a display-specific curve.
    Payload payload;
    payload.bytes = {0xb5, 0, 0x3c, 0, 1, 4, 1};
    payload.put(1, 2);
    payload.put(0, 27); // Targeted system display maximum luminance
    payload.put(0, 1);  // No target peak luminance grid
    // L1 has only a scene minimum, mean and peak, not RGB maxima or a histogram.
    // Approximate these with a neutral peak and Q(p) = min + span * p^k in PQ space.
    // Its integral equals the source mean. Do not synthesize creative trim curves.
    const double span = l1.max_pq - l1.min_pq;
    const double k = (l1.max_pq - l1.avg_pq) / std::max(1.0, double(l1.avg_pq - l1.min_pq));
    const auto quantile = [&](double p) {
        return linearLight(l1.min_pq + span * std::pow(p, k));
    };
    for (int i = 0; i < 3; ++i) payload.put(peak, 17);
    uint32_t sum = 0;
    for (int i = 0; i < 32; ++i) sum += quantile((i + 0.5) / 32.0);
    payload.put((sum + 16) / 32, 17);
    payload.put(9, 4);
    for (int index : {1, 5, 10, 25, 50, 75, 90, 95, 99}) {
        payload.put(index, 7);
        payload.put(quantile(index / 100.0), 17);
    }
    payload.put(0, 10); // No bright pixel fraction statistics
    payload.put(0, 3);  // No mastering grid, tone mapping curve or saturation adjustment

    std::vector<uint8_t> nal{0x4e, 1, 4, static_cast<uint8_t>(payload.bytes.size())};
    nal.insert(nal.end(), payload.bytes.begin(), payload.bytes.end());
    nal.push_back(0x80); // rbsp_trailing_bits
    return nal;
}
