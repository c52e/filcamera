#include "compute.h"
#include <memory>
#include "plane_spv.h"

// FFT gather/scatter uses one linear workspace. Blending stays in images.
extern "C" bool fc_gpu_plane(FcGpuContext* g, FcSurface* src, FcSurface* dst, VkBuffer linear,
                             uint64_t bytes, uint32_t count, uint32_t ss, uint32_t so, uint32_t ds,
                             uint32_t offset, uint32_t op, float amount) noexcept {
    try {
        if (!g || !count || op > 2 || (!src && op) || (!dst && op != 1) || (!linear && op != 2))
            return false;
        auto size = [](const FcSurface* p) { return uint64_t(p->width) * p->height * p->layers; };
        if (uint64_t(count - 1) * ss + so >= (src ? size(src) : bytes / 4) ||
            uint64_t(count - 1) * ds + offset >= (dst ? size(dst) : bytes / 4))
            return false;
        if (!src)
            src = dst;
        if (!dst)
            dst = src;
        std::unique_ptr<fc::Buffer> dummy;
        if (!linear) {
            dummy = std::make_unique<fc::Buffer>(g, 4, false);
            linear = dummy->buffer;
            bytes = 4;
        }
        fc::Compute compute(g, plane_spv, sizeof(plane_spv), 3, 28,
                            {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                             VK_DESCRIPTOR_TYPE_STORAGE_BUFFER});

        struct Push {
            uint32_t count, ss, so, ds, dso, op;
            float amount;
        } push{count, ss, so, ds, offset, op, amount};

        compute.run({{}, {}, {linear, 0, bytes}}, &push, sizeof(push), count,
                    {src->descriptor(), dst->descriptor(), {}});
        fc_gpu_count(FC_DEVICE_COPY, uint64_t(count) * 4);
        return true;
    } catch (...) {
        return false;
    }
}
