#include "runtime.h"
#include "../app/native/engine/runtime/memory_budget.h"
#include <cstdio>
#include <atomic>
#include <memory>
#include <unordered_map>
#include <vector>
#include <string>
#include <stdexcept>
#include <chrono>
#include <algorithm>

namespace spk::memory {
extern "C" MemoryBudget* fc_process_memory_budget() noexcept {
    static MemoryBudget budget;
    return &budget;
}
}

namespace {
struct ImageAllocation : FcSurface {
    spk::memory::MemoryReservation charge;
    VkCommandBuffer transition{};
};

struct Owner {
    struct Timer {
        VkCommandPool pool{};
        VkQueryPool query{};
        bool pending = false;
    };

    FcGpuContext gpu{};
    uint32_t refs = 0;
    std::unordered_map<uint64_t, FcGpuImage> images;
    std::unordered_map<VkDeviceMemory, uint64_t> allocations;
    uint64_t allocated = 0;
    std::unordered_map<VkCommandBuffer, Timer> timers;
    // Small bounded cache, scoped to this worker and device. Only completed
    // synchronous leases enter it. Trim on incompatible requests or shutdown.
    std::vector<FcSurface*> idle;
    std::vector<ImageAllocation*> uninitialized;
    uint64_t cached = 0;

    void destroy(FcSurface* p) {
        vkDestroyImageView(gpu.device, p->view, nullptr);
        vkDestroyImage(gpu.device, p->image, nullptr);
        fc_vkFreeMemory(gpu.device, p->memory, nullptr);
        auto* allocation = static_cast<ImageAllocation*>(p);
        uninitialized.erase(std::remove(uninitialized.begin(), uninitialized.end(), allocation),
                            uninitialized.end());
        delete allocation;
    }

    void trim() {
        for (auto* p : idle)
            destroy(p);
        idle.clear();
        cached = 0;
    }

    ~Owner() {
        if (gpu.device) {
            vkDeviceWaitIdle(gpu.device);
            for (auto& entry : timers)
                if (entry.second.query)
                    vkDestroyQueryPool(gpu.device, entry.second.query, nullptr);
            trim();
            for (const auto& entry : images)
                destroy(entry.second.surface);
            vkDestroyDevice(gpu.device, nullptr);
        }
        if (gpu.instance)
            vkDestroyInstance(gpu.instance, nullptr);
    }
};

thread_local std::unique_ptr<Owner> owner;
thread_local std::string error;
thread_local FcGpuTransfers transfers{};
thread_local bool memoryFailed = false;
thread_local bool limitRangeForTest = false;
thread_local uint32_t optimizations = FC_GPU_DEFAULT_MASK;
thread_local int storageMode = FC_DENSITY_AUTO;
thread_local bool relaxedMath = true;
thread_local uint32_t groupSize = 256, rawGroupX = 16, rawGroupY = 8;
std::atomic<uint64_t> next{1};

void check(VkResult r, const char* action) {
    if (r != VK_SUCCESS)
        throw std::runtime_error(std::string(action) + ": " + std::to_string(r));
}

// One low-memory guard for new GPU allocations; cached buffers need no admission.
bool systemMemoryLow() noexcept {
    bool low = false;
    if (auto* file = std::fopen("/proc/meminfo", "r")) {
        char line[256];
        unsigned long long kib;
        while (std::fgets(line, sizeof(line), file)) {
            if (std::sscanf(line, "MemAvailable: %llu kB", &kib) == 1) {
                low = kib < 256ull * 1024;
                break;
            }
        }
        std::fclose(file);
    }
    return low; // If counters cannot be read, rely on actual allocation results.
}
}

extern "C" void fc_gpu_test_range(bool enabled) noexcept {
    limitRangeForTest = enabled;
}

extern "C" void fc_vkUpdateDescriptorSets(VkDevice d, uint32_t count,
                                          const VkWriteDescriptorSet* writes, uint32_t copies,
                                          const VkCopyDescriptorSet* src) noexcept {
    for (uint32_t i = 0; i < count; i++) {
        const auto& w = writes[i];
        if (w.descriptorType != VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
            continue;
        for (uint32_t j = 0; j < w.descriptorCount; j++)
            transfers.largestBufferRange =
                std::max<uint64_t>(transfers.largestBufferRange, w.pBufferInfo[j].range);
    }
    vkUpdateDescriptorSets(d, count, writes, copies, src);
}

extern "C" void fc_gpu_clear_memory_error() noexcept {
    memoryFailed = false;
}

extern "C" bool fc_gpu_memory_failed() noexcept {
    return memoryFailed;
}

extern "C" int fc_gpu_selected_storage(uint32_t width, uint32_t height) noexcept {
    if (storageMode != FC_DENSITY_AUTO)
        return storageMode;
    return owner ? owner->gpu.selectDensity(width, height) : FC_DENSITY_UNSUPPORTED;
}

extern "C" void fc_gpu_set_storage(int mode) noexcept {
    storageMode = mode;
}

extern "C" bool fc_gpu_relaxed() noexcept {
    return relaxedMath;
}

extern "C" void fc_gpu_set_relaxed(bool enabled) noexcept {
    relaxedMath = enabled;
}

extern "C" uint32_t fc_gpu_workgroup() noexcept {
    // Capability fallback only; no startup benchmarking or runtime retry.
    if (owner && (groupSize > owner->gpu.properties.limits.maxComputeWorkGroupInvocations ||
                  groupSize > owner->gpu.properties.limits.maxComputeWorkGroupSize[0]))
        return 64;
    return groupSize;
}

extern "C" uint32_t fc_gpu_raw_group_y() noexcept {
    return rawGroupY;
}

extern "C" uint32_t fc_gpu_raw_group_x() noexcept {
    return rawGroupX;
}

extern "C" void fc_gpu_set_workgroup(uint32_t group, uint32_t rawX, uint32_t rawY) noexcept {
    if (group == 64 || group == 128 || group == 256)
        groupSize = group;
    if (rawX == 8 || rawX == 16)
        rawGroupX = rawX;
    if (rawY == 8 || rawY == 16)
        rawGroupY = rawY;
}

extern "C" FcGpuContext* fc_gpu_acquire() noexcept {
    try {
        if (!owner) {
            auto o = std::make_unique<Owner>();
            auto& g = o->gpu;
            VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
            app.pApplicationName = "FILCamera";
            app.apiVersion = VK_API_VERSION_1_1;
            VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
            info.pApplicationInfo = &app;
            check(vkCreateInstance(&info, nullptr, &g.instance), "create shared Vulkan instance");
            uint32_t n = 0;
            check(vkEnumeratePhysicalDevices(g.instance, &n, nullptr), "enumerate devices");
            std::vector<VkPhysicalDevice> devices(n);
            check(vkEnumeratePhysicalDevices(g.instance, &n, devices.data()), "enumerate devices");
            for (auto d : devices) {
                uint32_t count = 0;
                vkGetPhysicalDeviceQueueFamilyProperties(d, &count, nullptr);
                std::vector<VkQueueFamilyProperties> families(count);
                vkGetPhysicalDeviceQueueFamilyProperties(d, &count, families.data());
                for (uint32_t i = 0; i < count; ++i)
                    if (families[i].queueCount && (families[i].queueFlags & VK_QUEUE_COMPUTE_BIT)) {
                        g.physical = d;
                        g.family = i;
                        g.timestampBits = families[i].timestampValidBits;
                        break;
                    }
                if (g.physical)
                    break;
            }
            if (!g.physical)
                throw std::runtime_error("No Vulkan compute queue");
            vkGetPhysicalDeviceProperties(g.physical, &g.properties);
            vkGetPhysicalDeviceMemoryProperties(g.physical, &g.memory);
            if (limitRangeForTest)
                g.properties.limits.maxStorageBufferRange =
                    std::min(g.properties.limits.maxStorageBufferRange, 128u << 20);
            float priority = 1;
            VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
            q.queueFamilyIndex = g.family;
            q.queueCount = 1;
            q.pQueuePriorities = &priority;
            VkDeviceCreateInfo ci{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
            ci.queueCreateInfoCount = 1;
            ci.pQueueCreateInfos = &q;
            VkPhysicalDeviceFeatures available{};
            vkGetPhysicalDeviceFeatures(g.physical, &available);
            VkPhysicalDeviceFeatures enabled{};
            enabled.shaderStorageImageExtendedFormats = available.shaderStorageImageExtendedFormats;
            ci.pEnabledFeatures = &enabled;
            auto densityLimits = [&](VkFormat format) {
                VkFormatProperties props{};
                vkGetPhysicalDeviceFormatProperties(g.physical, format, &props);
                constexpr auto required =
                    VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
                VkImageFormatProperties limits{};
                if ((props.optimalTilingFeatures & required) != required ||
                    vkGetPhysicalDeviceImageFormatProperties(
                        g.physical, format, VK_IMAGE_TYPE_2D, VK_IMAGE_TILING_OPTIMAL,
                        VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT, 0,
                        &limits) != VK_SUCCESS)
                    return VkImageFormatProperties{};
                return limits;
            };
            if (enabled.shaderStorageImageExtendedFormats)
                g.density16 = densityLimits(VK_FORMAT_R16_SFLOAT);
            g.density32 = densityLimits(VK_FORMAT_R32_SFLOAT);
            check(vkCreateDevice(g.physical, &ci, nullptr, &g.device),
                  "create shared Vulkan device");
            vkGetDeviceQueue(g.device, g.family, 0, &g.queue);
            owner = std::move(o);
        }
        ++owner->refs;
        return &owner->gpu;
    } catch (const std::exception& e) {
        error = e.what();
        return nullptr;
    } catch (...) {
        error = "Shared Vulkan allocation failed";
        return nullptr;
    }
}

extern "C" void fc_gpu_release(FcGpuContext* g) noexcept {
    if (!owner || g != &owner->gpu || !owner->refs)
        return;
    if (--owner->refs == 0)
        owner.reset();
}

extern "C" const char* fc_gpu_error() noexcept {
    return error.c_str();
}

extern "C" uint64_t fc_gpu_adopt(FcGpuContext* g, const FcGpuImage* image) noexcept {
    try {
        if (!owner || g != &owner->gpu || !image || !image->surface ||
            image->surface->layers != 3 || image->surface->width != image->width ||
            image->surface->height != image->height || !image->width || !image->height ||
            image->color != 1 || uint64_t(image->width) * image->height > FC_MAX_PIXELS ||
            image->bytes != uint64_t(image->width) * image->height * 12)
            throw std::runtime_error("Invalid GPU image adoption");
        const auto id = next.fetch_add(1);
        if (!id)
            throw std::runtime_error("GPU image identifier exhausted");
        owner->images.emplace(id, *image);
        ++owner->refs;
        return id;
    } catch (const std::exception& e) {
        error = e.what();
        return 0;
    } catch (...) {
        error = "GPU image registry allocation failed";
        return 0;
    }
}

extern "C" const FcGpuImage* fc_gpu_image(uint64_t id, FcGpuContext* g) noexcept {
    if (!owner || (g && g != &owner->gpu)) {
        error = "GPU image context mismatch";
        return nullptr;
    }
    const auto it = owner->images.find(id);
    if (it == owner->images.end()) {
        error = "GPU image closed, invalid, or used off its owner thread";
        return nullptr;
    }
    return &it->second;
}

extern "C" bool fc_gpu_drop(uint64_t id) noexcept {
    if (!owner)
        return false;
    const auto it = owner->images.find(id);
    if (it == owner->images.end())
        return false;
    auto g = &owner->gpu;
    const auto image = it->second;
    vkDeviceWaitIdle(g->device);
    fc_surface_put(g, image.surface);
    owner->images.erase(it);
    fc_gpu_release(g);
    return true;
}

extern "C" uint64_t fc_gpu_live_images() noexcept {
    return owner ? owner->images.size() : 0;
}

extern "C" void fc_gpu_reset_counts() noexcept {
    transfers = {};
    transfers.peakAllocationBytes = owner ? owner->allocated : 0;
}

extern "C" FcGpuTransfers fc_gpu_counts() noexcept {
    auto result = transfers;
    result.currentAllocationBytes = owner ? owner->allocated : 0;
    return result;
}

extern "C" uint32_t fc_gpu_optimizations() noexcept {
    return optimizations;
}

extern "C" void fc_gpu_set_optimizations(uint32_t value) noexcept {
    optimizations = value;
}

namespace {
void collectTimers() noexcept {
    if (!owner)
        return;
    for (auto& entry : owner->timers) {
        auto& t = entry.second;
        if (!t.pending || !t.query)
            continue;
        uint64_t values[2]{};
        if (vkGetQueryPoolResults(owner->gpu.device, t.query, 0, 2, sizeof(values), values,
                                  sizeof(uint64_t), VK_QUERY_RESULT_64_BIT) != VK_SUCCESS)
            continue;
        const uint32_t bits = owner->gpu.timestampBits;
        const uint64_t mask = bits >= 64 ? UINT64_MAX : ((uint64_t(1) << bits) - 1);
        transfers.gpuNs += uint64_t(double((values[1] - values[0]) & mask) *
                                    owner->gpu.properties.limits.timestampPeriod);
        ++transfers.timedSubmissionCount;
        t.pending = false;
    }
}
}

extern "C" VkResult fc_vkAllocateCommandBuffers(VkDevice d, const VkCommandBufferAllocateInfo* info,
                                                VkCommandBuffer* commands) noexcept {
    auto result = vkAllocateCommandBuffers(d, info, commands);
    if (result != VK_SUCCESS || !owner || owner->gpu.device != d || !owner->gpu.timestampBits)
        return result;
    try {
        for (uint32_t i = 0; i < info->commandBufferCount; ++i)
            owner->timers.emplace(commands[i], Owner::Timer{info->commandPool});
    } catch (...) { /* Optional diagnostics must not break image processing. */
    }
    return result;
}

extern "C" void fc_vkFreeCommandBuffers(VkDevice d, VkCommandPool pool, uint32_t n,
                                        const VkCommandBuffer* commands) noexcept {
    collectTimers();
    if (owner && owner->gpu.device == d)
        for (uint32_t i = 0; i < n; ++i) {
            auto it = owner->timers.find(commands[i]);
            if (it == owner->timers.end())
                continue;
            if (it->second.query)
                vkDestroyQueryPool(d, it->second.query, nullptr);
            owner->timers.erase(it);
        }
    vkFreeCommandBuffers(d, pool, n, commands);
}

extern "C" void fc_vkDestroyCommandPool(VkDevice d, VkCommandPool pool,
                                        const VkAllocationCallbacks* callbacks) noexcept {
    collectTimers();
    if (owner && owner->gpu.device == d)
        for (auto it = owner->timers.begin(); it != owner->timers.end();) {
            if (it->second.pool == pool) {
                if (it->second.query)
                    vkDestroyQueryPool(d, it->second.query, nullptr);
                it = owner->timers.erase(it);
            } else
                ++it;
        }
    vkDestroyCommandPool(d, pool, callbacks);
}

extern "C" VkResult fc_vkBeginCommandBuffer(VkCommandBuffer command,
                                            const VkCommandBufferBeginInfo* info) noexcept {
    auto result = vkBeginCommandBuffer(command, info);
    if (result != VK_SUCCESS || !owner)
        return result;
    // This worker serializes primary command buffers on a single queue. Attach
    // new layouts to its next recording, including transfer-only first uses.
    // A discarded recording must not make the image look initialized.
    for (auto* p : owner->uninitialized) {
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.image = p->image;
        b.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        b.newLayout = VK_IMAGE_LAYOUT_GENERAL;
        b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        b.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, p->layers};
        b.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT |
                          VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
        vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &b);
        p->transition = command;
    }
    auto it = owner->timers.find(command);
    if (it == owner->timers.end())
        return result;
    auto& t = it->second;
    if (!t.query) {
        VkQueryPoolCreateInfo ci{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
        ci.queryType = VK_QUERY_TYPE_TIMESTAMP;
        ci.queryCount = 2;
        if (vkCreateQueryPool(owner->gpu.device, &ci, nullptr, &t.query) != VK_SUCCESS)
            return result;
    }
    vkCmdResetQueryPool(command, t.query, 0, 2);
    vkCmdWriteTimestamp(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, t.query, 0);
    t.pending = false;
    return result;
}

extern "C" VkResult fc_vkEndCommandBuffer(VkCommandBuffer command) noexcept {
    if (owner) {
        auto it = owner->timers.find(command);
        if (it != owner->timers.end() && it->second.query)
            vkCmdWriteTimestamp(command, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, it->second.query, 1);
    }
    return vkEndCommandBuffer(command);
}

extern "C" void fc_vkCmdDispatch(VkCommandBuffer cmd, uint32_t x, uint32_t y, uint32_t z) noexcept {
    ++transfers.dispatchCount;
    vkCmdDispatch(cmd, x, y, z);
}

extern "C" VkResult fc_vkQueueSubmit(VkQueue q, uint32_t n, const VkSubmitInfo* info,
                                     VkFence fence) noexcept {
    ++transfers.submitCount;
    auto result = vkQueueSubmit(q, n, info, fence);
    if (result == VK_SUCCESS && owner)
        for (uint32_t i = 0; i < n; ++i)
            for (uint32_t j = 0; j < info[i].commandBufferCount; ++j) {
                const auto command = info[i].pCommandBuffers[j];
                auto& pending = owner->uninitialized;
                pending.erase(
                    std::remove_if(pending.begin(), pending.end(),
                                   [command](auto* p) { return p->transition == command; }),
                    pending.end());
                auto it = owner->timers.find(command);
                if (it != owner->timers.end())
                    it->second.pending = true;
            }
    return result;
}

extern "C" VkResult fc_vkAllocateMemory(VkDevice d, const VkMemoryAllocateInfo* info,
                                        const VkAllocationCallbacks* callbacks,
                                        VkDeviceMemory* memory) noexcept {
    if (systemMemoryLow()) {
        if (owner && !owner->idle.empty())
            owner->trim();
        if (systemMemoryLow()) {
            memoryFailed = true;
            *memory = VK_NULL_HANDLE;
            return VK_ERROR_OUT_OF_DEVICE_MEMORY;
        }
    }
    const auto result = vkAllocateMemory(d, info, callbacks, memory);
    if (result == VK_ERROR_OUT_OF_HOST_MEMORY || result == VK_ERROR_OUT_OF_DEVICE_MEMORY)
        memoryFailed = true;
    if (result != VK_SUCCESS)
        return result;
    if (owner && owner->gpu.device == d) {
        try {
            owner->allocations.emplace(*memory, info->allocationSize);
            owner->allocated += info->allocationSize;
            ++transfers.allocationCount;
            transfers.peakAllocationBytes =
                std::max(transfers.peakAllocationBytes, owner->allocated);
        } catch (...) {
            memoryFailed = true;
            vkFreeMemory(d, *memory, callbacks);
            *memory = VK_NULL_HANDLE;
            return VK_ERROR_OUT_OF_HOST_MEMORY;
        }
    }
    return result;
}

extern "C" void fc_vkFreeMemory(VkDevice d, VkDeviceMemory memory,
                                const VkAllocationCallbacks* callbacks) noexcept {
    if (owner && owner->gpu.device == d) {
        const auto it = owner->allocations.find(memory);
        if (it != owner->allocations.end()) {
            owner->allocated -= it->second;
            owner->allocations.erase(it);
        }
    }
    vkFreeMemory(d, memory, callbacks);
}

extern "C" VkResult fc_vkWaitForFences(VkDevice d, uint32_t n, const VkFence* f, VkBool32 all,
                                       uint64_t timeout) noexcept {
    ++transfers.waitCount;
    const auto start = std::chrono::steady_clock::now();
    const auto result = vkWaitForFences(d, n, f, all, timeout);
    transfers.waitNs += std::chrono::duration_cast<std::chrono::nanoseconds>(
                            std::chrono::steady_clock::now() - start)
                            .count();
    collectTimers();
    return result;
}

extern "C" VkResult fc_vkDeviceWaitIdle(VkDevice d) noexcept {
    ++transfers.waitCount;
    const auto start = std::chrono::steady_clock::now();
    const auto result = vkDeviceWaitIdle(d);
    transfers.waitNs += std::chrono::duration_cast<std::chrono::nanoseconds>(
                            std::chrono::steady_clock::now() - start)
                            .count();
    collectTimers();
    return result;
}

extern "C" void fc_gpu_count(FcTransferKind kind, uint64_t bytes) noexcept {
    switch (kind) {
    case FC_IMAGE_UPLOAD:
        transfers.imageUpload += bytes;
        break;
    case FC_INTERMEDIATE_READBACK:
        transfers.intermediateReadback += bytes;
        break;
    case FC_OUTPUT_READBACK:
        transfers.outputReadback += bytes;
        break;
    case FC_STATISTIC_READBACK:
        transfers.statisticsReadback += bytes;
        break;
    case FC_CONSTANT_UPLOAD:
        transfers.constantsUpload += bytes;
        break;
    case FC_DEVICE_COPY:
        transfers.deviceCopy += bytes;
        break;
    }
}

// Synchronous boundaries for cache snapshots and
// explicit CPU input/output only. GPU stages share the view directly.
template <class Record> static bool submitSurface(FcGpuContext* g, Record record) noexcept {
    VkCommandPool pool{};
    VkFence fence{};
    bool success = false;
    try {
        if (!owner || g != &owner->gpu)
            throw std::runtime_error("Invalid GPU copy");
        VkCommandPoolCreateInfo pi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pi.queueFamilyIndex = g->family;
        check(vkCreateCommandPool(g->device, &pi, nullptr, &pool), "copy command pool");
        VkCommandBuffer cmd{};
        VkCommandBufferAllocateInfo ai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ai.commandPool = pool;
        ai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        ai.commandBufferCount = 1;
        check(fc_vkAllocateCommandBuffers(g->device, &ai, &cmd), "copy command");
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(g->device, &fi, nullptr, &fence), "copy fence");
        VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(fc_vkBeginCommandBuffer(cmd, &bi), "begin copy");
        VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        barrier.srcAccessMask =
            VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_HOST_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
        vkCmdPipelineBarrier(cmd,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT |
                                 VK_PIPELINE_STAGE_HOST_BIT,
                             VK_PIPELINE_STAGE_TRANSFER_BIT, 0, 1, &barrier, 0, nullptr, 0,
                             nullptr);
        record(cmd);
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT |
                                VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT |
                                 VK_PIPELINE_STAGE_HOST_BIT,
                             0, 1, &barrier, 0, nullptr, 0, nullptr);
        check(fc_vkEndCommandBuffer(cmd), "end copy");
        VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        si.commandBufferCount = 1;
        si.pCommandBuffers = &cmd;
        check(fc_vkQueueSubmit(g->queue, 1, &si, fence), "submit copy");
        check(fc_vkWaitForFences(g->device, 1, &fence, VK_TRUE, UINT64_MAX), "wait copy");
        success = true;
    } catch (const std::exception& e) {
        error = e.what();
    } catch (...) {
        error = "GPU copy failed";
    }
    if (!success && g && g->device)
        fc_vkDeviceWaitIdle(g->device);
    if (fence)
        vkDestroyFence(g->device, fence, nullptr);
    if (pool)
        fc_vkDestroyCommandPool(g->device, pool, nullptr);
    return success;
}

// The allocation owns its budget charge through checkout, pooling and reuse.
static FcSurface* createArray(FcGpuContext* g, uint32_t w, uint32_t h, uint32_t layers,
                              VkFormat format, VkImageUsageFlags usage) {
    auto* p = new ImageAllocation{};
    try {
        p->width = w;
        p->height = h;
        p->layers = layers;
        VkImageCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ci.imageType = VK_IMAGE_TYPE_2D;
        ci.format = format;
        ci.extent = {w, h, 1};
        ci.mipLevels = 1;
        ci.arrayLayers = layers;
        ci.samples = VK_SAMPLE_COUNT_1_BIT;
        ci.tiling = VK_IMAGE_TILING_OPTIMAL;
        ci.usage = usage;
        check(vkCreateImage(g->device, &ci, nullptr, &p->image), "create array image");
        VkMemoryRequirements req;
        vkGetImageMemoryRequirements(g->device, p->image, &req);
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        ai.allocationSize = req.size;
        ai.memoryTypeIndex = UINT32_MAX;
        for (uint32_t i = 0; i < g->memory.memoryTypeCount; i++) {
            if (!(req.memoryTypeBits & (1u << i)))
                continue;
            const auto flags = g->memory.memoryTypes[i].propertyFlags;
            if (!(flags & VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT))
                continue;
            ai.memoryTypeIndex = i;
            if (!(flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT))
                break;
        }
        if (ai.memoryTypeIndex == UINT32_MAX)
            throw std::runtime_error("No device-local array memory");
        using namespace spk::memory;
        auto reserve = [&] {
            return process_memory_budget().try_reserve(req.size, MemoryDomain::GpuDevice,
                                                       MemoryStage::Gpu);
        };
        p->charge = reserve();
        if (!p->charge && !owner->idle.empty()) {
            owner->trim();
            p->charge = reserve();
        }
        if (!p->charge) {
            memoryFailed = true;
            throw std::runtime_error("GPU image memory budget exceeded");
        }
        check(fc_vkAllocateMemory(g->device, &ai, nullptr, &p->memory), "allocate array image");
        p->allocated = req.size;
        check(vkBindImageMemory(g->device, p->image, p->memory, 0), "bind array image");
        VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        vi.image = p->image;
        vi.viewType = VK_IMAGE_VIEW_TYPE_2D_ARRAY;
        vi.format = ci.format;
        vi.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, layers};
        check(vkCreateImageView(g->device, &vi, nullptr, &p->view), "create array image view");
        owner->uninitialized.push_back(p);
        return p;
    } catch (...) {
        owner->destroy(p);
        throw;
    }
}

extern "C" FcSurface* fc_density_create(FcGpuContext* g, uint32_t w, uint32_t h,
                                        int mode) noexcept {
    if (!owner || g != &owner->gpu || !g->supportsDensity(mode, w, h) ||
        uint64_t(w) * h > FC_MAX_PIXELS) {
        error = "Density format or dimensions unsupported";
        return nullptr;
    }
    try {
        return createArray(g, w, h, 9,
                           mode == FC_DENSITY_R16F ? VK_FORMAT_R16_SFLOAT : VK_FORMAT_R32_SFLOAT,
                           VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
    } catch (const std::exception& e) {
        error = e.what();
        return nullptr;
    }
}

extern "C" FcSurface* fc_surface_get(FcGpuContext* g, uint32_t w, uint32_t h,
                                     uint32_t layers) noexcept {
    if (!owner || g != &owner->gpu || !w || !h || (layers != 2 && layers != 3)) {
        error = "Invalid surface request";
        return nullptr;
    }
    try {
        for (auto it = owner->idle.begin(); it != owner->idle.end(); ++it) {
            auto* entry = *it;
            if (entry->width == w && entry->height == h && entry->layers == layers) {
                owner->idle.erase(it);
                owner->cached -= entry->allocated;
                ++transfers.surfaceReuses;
                return entry;
            }
        }
        owner->trim();
        constexpr auto usage = VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT |
                               VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        VkImageFormatProperties limits{};
        check(vkGetPhysicalDeviceImageFormatProperties(g->physical, VK_FORMAT_R32_SFLOAT,
                                                       VK_IMAGE_TYPE_2D, VK_IMAGE_TILING_OPTIMAL,
                                                       usage, 0, &limits),
              "R32F storage image support");
        if (w > limits.maxExtent.width || h > limits.maxExtent.height ||
            layers > limits.maxArrayLayers || uint64_t(w) * h * layers * 4 > limits.maxResourceSize)
            throw std::runtime_error("R32F image dimensions exceed device limits");
        return createArray(g, w, h, layers, VK_FORMAT_R32_SFLOAT, usage);
    } catch (const std::exception& e) {
        error = e.what();
        return nullptr;
    }
}

extern "C" void fc_surface_put(FcGpuContext* g, FcSurface* p) noexcept {
    if (!p || !owner || g != &owner->gpu)
        return;
    if (p->layers != 9 && owner->idle.size() < 3 &&
        owner->cached + p->allocated <= 256ull * 1024 * 1024) {
        try {
            owner->idle.push_back(p);
            owner->cached += p->allocated;
            return;
        } catch (...) {
        }
    }
    owner->destroy(p);
}

extern "C" bool fc_surface_copy(FcGpuContext* g, const FcSurface* src, FcSurface* dst) noexcept {
    if (!src || !dst || src->width != dst->width || src->height != dst->height ||
        src->layers != dst->layers)
        return false;
    if (src == dst)
        return true;
    const bool ok = submitSurface(g, [&](VkCommandBuffer cmd) {
        VkImageCopy region{};
        region.srcSubresource =
            region.dstSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, src->layers};
        region.extent = {src->width, src->height, 1};
        vkCmdCopyImage(cmd, src->image, VK_IMAGE_LAYOUT_GENERAL, dst->image,
                       VK_IMAGE_LAYOUT_GENERAL, 1, &region);
    });
    if (ok)
        fc_gpu_count(FC_DEVICE_COPY, uint64_t(src->width) * src->height * src->layers * 4);
    return ok;
}

// The explicit CPU interface transfers only. No storage descriptor spans
// the interleaved host frame, even when it is larger than the range limit.
#include "compute.h"

extern "C" bool fc_surface_transfer(FcGpuContext* g, FcSurface* p, void* data,
                                    bool upload) noexcept {
    if (!g || !p || !data)
        return false;
    try {
        const size_t pixels = size_t(p->width) * p->height;
        fc::Buffer staging(g, pixels * p->layers * 4, true, true);
        auto* linear = static_cast<float*>(data);
        auto* planes = static_cast<float*>(staging.mapped);
        if (upload)
            for (size_t i = 0; i < pixels; i++)
                for (uint32_t c = 0; c < p->layers; c++)
                    planes[c * pixels + i] = linear[i * p->layers + c];
        if (!submitSurface(g, [&](VkCommandBuffer cmd) {
                VkBufferImageCopy r{};
                r.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, p->layers};
                r.imageExtent = {p->width, p->height, 1};
                if (upload)
                    vkCmdCopyBufferToImage(cmd, staging.buffer, p->image, VK_IMAGE_LAYOUT_GENERAL,
                                           1, &r);
                else
                    vkCmdCopyImageToBuffer(cmd, p->image, VK_IMAGE_LAYOUT_GENERAL, staging.buffer,
                                           1, &r);
            }))
            return false;
        if (!upload)
            for (size_t i = 0; i < pixels; i++)
                for (uint32_t c = 0; c < p->layers; c++)
                    linear[i * p->layers + c] = planes[c * pixels + i];
        return true;
    } catch (const std::exception& e) {
        error = e.what();
        return false;
    }
}
