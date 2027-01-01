#include "compute.h"
#include "diffusion_resample_spv.h"

extern "C" bool fc_gpu_diffusion_resample(FcGpuContext* g, FcSurface* rgb, VkBuffer linear,
                                          uint64_t bytes, FcSurface* original, uint32_t w,
                                          uint32_t h, uint32_t factor, uint32_t offset,
                                          uint32_t channel, bool gather,
                                          const double* core) noexcept {
    try {
        if (!g || !rgb || !linear || !original || (factor != 2 && factor != 4) || w < 16 ||
            h < 16 || w % factor || h % factor || channel > 2 || (!gather && !core))
            return false;
        const uint64_t pixels = uint64_t(w) * h, small = pixels / (factor * factor);
        if (original->width != w || original->height != h || rgb->width != w || rgb->height != h ||
            (offset + small) * 4 > bytes)
            return false;
        fc::Buffer kernel(g, 81 * 4, true);
        auto* values = static_cast<float*>(kernel.mapped);
        for (int i = 0; i < 81; ++i)
            values[i] = core ? float(core[i]) : 0.0f;
        fc_gpu_count(FC_CONSTANT_UPLOAD, 81 * 4);
        fc::Compute compute(g, diffusion_resample_spv, sizeof(diffusion_resample_spv), 4, 24,
                            {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                             VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER});

        struct Push {
            uint32_t w, h, factor, offset, ch, gather;
        } push{w, h, factor, offset, channel, uint32_t(gather)};

        compute.run({{}, {linear, 0, bytes}, {}, {kernel.buffer, 0, kernel.bytes}}, &push,
                    sizeof(push), uint32_t(gather ? small : pixels),
                    {rgb->descriptor(), {}, original->descriptor(), {}});
        return true;
    } catch (...) {
        return false;
    }
}
