// SPDX-License-Identifier: GPL-3.0-only
#include "density_storage.h"
#include <array>

namespace {
const uint32_t layers32[] =
#include "density_layersR32F.inc"
    ;
const uint32_t layers16[] =
#include "density_layersR16F.inc"
    ;
const uint32_t sampleImage[] =
#include "density_sampleR16F.inc"
    ;
}

namespace spk::gpu {
struct DensityStorage::Impl {
    FcGpuContext* g;
    uint32_t width, height;
    int mode;
    uint32_t group = fc_gpu_workgroup();
    fc::Surface image;
    VkSampler sampler{};
    bool ready = false;
    std::unique_ptr<fc::Buffer> table, cells, counter, dummy;
    std::unique_ptr<fc::Compute> producer, consumer;

    Impl(FcGpuContext* context, uint32_t w, uint32_t h, int m)
        : g(context), width(w), height(h), mode(m) {}

    ~Impl() {
        // Compute covers any pending exceptional submission before resources die.
        consumer.reset();
        producer.reset();
        if (sampler)
            vkDestroySampler(g->device, sampler, nullptr);
    }

    void initialize() {
        image = fc::Surface(fc_density_create(g, width, height, mode), fc::ReturnSurface{g});
        if (!image)
            throw std::runtime_error(fc_gpu_error());
        dummy = std::make_unique<fc::Buffer>(g, 16, false);
        counter = std::make_unique<fc::Buffer>(g, 16, true);
        {
            VkSamplerCreateInfo si{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
            si.magFilter = si.minFilter = VK_FILTER_NEAREST;
            si.mipmapMode = VK_SAMPLER_MIPMAP_MODE_NEAREST;
            si.addressModeU = si.addressModeV = si.addressModeW =
                VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            fc::check(vkCreateSampler(g->device, &si, nullptr, &sampler), "density sampler");
        }
        auto* producerCode = mode == FC_DENSITY_R16F ? layers16 : layers32;
        const size_t producerBytes = mode == FC_DENSITY_R16F ? sizeof(layers16) : sizeof(layers32);
        std::vector<VkDescriptorType> pt(5, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
            st(4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
        pt[0] = st[1] = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        pt[4] = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        st[0] = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        producer = std::make_unique<fc::Compute>(g, producerCode, producerBytes, 5, 68, pt, group);
        consumer =
            std::make_unique<fc::Compute>(g, sampleImage, sizeof(sampleImage), 4, 40, st, group);
    }

    void validate(FcSurfaceView v) const {
        if (v.owner != g || !v.surface || v.surface->width != width ||
            v.surface->height != height || v.surface->layers != 3 || v.element != FC_GPU_F32 ||
            v.bytes < uint64_t(width) * height * 12)
            throw std::runtime_error("Density frame view mismatch");
    }

    void upload(std::unique_ptr<fc::Buffer>& buffer, const float* data, size_t count) {
        if (!data || !count)
            throw std::runtime_error("Empty density parameters");
        const size_t bytes = count * sizeof(float);
        if (!buffer || buffer->bytes != bytes)
            buffer = std::make_unique<fc::Buffer>(g, bytes, true);
        std::memcpy(buffer->mapped, data, bytes);
        fc_gpu_count(FC_CONSTANT_UPLOAD, bytes);
    }
};

DensityStorage::DensityStorage(FcGpuContext* g, uint32_t w, uint32_t h, int m)
    : impl(std::make_unique<Impl>(g, w, h, m)) {
    impl->initialize();
}

DensityStorage::~DensityStorage() = default;

FcGpuPlaneView DensityStorage::view() const {
    const auto& s = *impl;
    return {s.g,
            s.mode == FC_DENSITY_R32F ? FC_GPU_F32 : FC_GPU_F16,
            s.width,
            s.height,
            9,
            uint64_t(s.width) * s.height * 9 * (s.mode == FC_DENSITY_R32F ? 4 : 2),
            s.image->view};
}

bool DensityStorage::matches(FcGpuContext* g, uint32_t w, uint32_t h, int m) const {
    return impl->g == g && impl->width == w && impl->height == h && impl->mode == m &&
           impl->group == fc_gpu_workgroup();
}

void DensityStorage::layers(FcSurfaceView source, const float* curves, size_t count,
                            const void* push, size_t pushBytes) {
    auto& s = *impl;
    s.validate(source);
    if (pushBytes != 68)
        throw std::runtime_error("Density producer push mismatch");
    s.ready = false;
    s.upload(s.table, curves, count);
    std::vector<VkDescriptorBufferInfo> b = {
        {}, s.dummy->descriptor(), s.dummy->descriptor(), s.table->descriptor(), {}};
    std::vector<VkDescriptorImageInfo> images(5);
    images[0] = source.surface->descriptor();
    images[4] = {VK_NULL_HANDLE, s.image->view, VK_IMAGE_LAYOUT_GENERAL};
    std::array<uint32_t, 17> params{};
    std::memcpy(params.data(), push, pushBytes);
    const uint32_t groups = (s.width * s.height + s.group - 1) / s.group;
    params[1] = std::min(groups, s.g->properties.limits.maxComputeWorkGroupCount[0]);
    params[2] = groups;
    s.producer->run(b, params.data(), uint32_t(pushBytes), s.width * s.height, images);
    s.ready = true;
}

uint32_t DensityStorage::sample(FcSurfaceView output, const float* cells, size_t count,
                                const void* push, size_t pushBytes) {
    auto& s = *impl;
    s.validate(output);
    if (pushBytes != 10 * sizeof(uint32_t))
        throw std::runtime_error("Density sampler push mismatch");
    if (!s.ready)
        throw std::logic_error("Density sampler has no matching producer");
    s.upload(s.cells, cells, count);
    std::memset(s.counter->mapped, 0, 16);
    fc_gpu_count(FC_CONSTANT_UPLOAD, 16);
    std::vector<VkDescriptorBufferInfo> b = {
        {}, {}, s.cells->descriptor(), s.counter->descriptor()};
    std::vector<VkDescriptorImageInfo> images(4);
    images[1] = output.surface->descriptor();
    images[0] = {s.sampler, s.image->view, VK_IMAGE_LAYOUT_GENERAL};
    std::array<uint32_t, 10> params{};
    std::memcpy(params.data(), push, pushBytes);
    const uint32_t n = s.width * s.height;
    params[0] = n;
    params[9] = 0;
    params[3] =
        std::min((n + s.group - 1) / s.group, s.g->properties.limits.maxComputeWorkGroupCount[0]);
    s.consumer->run(b, params.data(), uint32_t(pushBytes), n, images);
    s.ready = false;
    fc_gpu_count(FC_STATISTIC_READBACK, 4);
    return *static_cast<uint32_t*>(s.counter->mapped);
}
}
