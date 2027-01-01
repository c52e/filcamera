#include "runtime.h"
#include "tracking.h"
#include <cstdlib>
#include <jni.h>
#include <vulkan/vulkan.h>
#include <array>
#include <vector>
#include <stdexcept>
#include <string>
#include <cstring>
#include <chrono>
#include <algorithm>
#include "raw_spv.h"
#include "raw_relaxed_spv.h"

namespace {
using Clock = std::chrono::steady_clock;

double ms(Clock::time_point t) {
    return std::chrono::duration<double, std::milli>(Clock::now() - t).count();
}

void check(VkResult r, const char* name) {
    if (r != VK_SUCCESS)
        throw std::runtime_error(std::string(name) + ": Vulkan result " + std::to_string(r));
}

void require(bool ok, const char* message) {
    if (!ok)
        throw std::runtime_error(message);
}

struct Buffer {
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    void* mapped{};
    VkDeviceSize size{};
};

// Per-call resources have one owner and are released on the calling native worker, including errors.
struct Session {
    FcGpuContext* shared = nullptr;
    VkInstance instance{};
    VkPhysicalDevice physical{};
    VkDevice device{};
    VkQueue queue{};
    VkDescriptorSetLayout setLayout{};
    VkPipelineLayout layout{};
    VkShaderModule shader{};
    VkPipeline pipeline{};
    VkDescriptorPool descriptors{};
    VkDescriptorSet set{};
    VkCommandPool commands{};
    VkCommandBuffer command{};
    VkFence fence{};
    VkQueryPool timestamps{};
    uint32_t timestampBits = 0;
    bool pending = false;
    VkPhysicalDeviceProperties properties{};
    VkPhysicalDeviceMemoryProperties memoryProperties{};
    std::array<FcSurface*, 4> surfaces{};

    void surface(unsigned slot, uint32_t w, uint32_t h, uint32_t layers = 3) {
        surfaces[slot] = fc_surface_get(shared, w, h, layers);
        require(surfaces[slot], fc_gpu_error());
        allocated += surfaces[slot]->allocated;
    }

    std::array<Buffer, 2> buffers{};
    uint32_t family = 0;
    uint64_t allocated = 0;
    uint32_t groupX = 16, groupY = 16;

    ~Session() {
        close();
    }

    void close() {
        if (device) {
            if (pending)
                vkDeviceWaitIdle(device);
            if (fence)
                vkDestroyFence(device, fence, nullptr);
            if (timestamps)
                vkDestroyQueryPool(device, timestamps, nullptr);
            if (commands)
                vkDestroyCommandPool(device, commands, nullptr);
            if (descriptors)
                vkDestroyDescriptorPool(device, descriptors, nullptr);
            if (pipeline)
                vkDestroyPipeline(device, pipeline, nullptr);
            if (shader)
                vkDestroyShaderModule(device, shader, nullptr);
            if (layout)
                vkDestroyPipelineLayout(device, layout, nullptr);
            if (setLayout)
                vkDestroyDescriptorSetLayout(device, setLayout, nullptr);
            for (auto* p : surfaces)
                fc_surface_put(shared, p);
            for (auto& b : buffers) {
                if (b.mapped)
                    vkUnmapMemory(device, b.memory);
                if (b.buffer)
                    vkDestroyBuffer(device, b.buffer, nullptr);
                if (b.memory)
                    vkFreeMemory(device, b.memory, nullptr);
            }
            device = VK_NULL_HANDLE;
        }
        fc_gpu_release(shared);
        shared = nullptr;
        instance = VK_NULL_HANDLE;
    }

    void init(bool highlights) {
        shared = fc_gpu_acquire();
        require(shared, fc_gpu_error());
        instance = shared->instance;
        physical = shared->physical;
        device = shared->device;
        queue = shared->queue;
        family = shared->family;
        properties = shared->properties;
        memoryProperties = shared->memory;
        timestampBits = shared->timestampBits;
        if (highlights && timestampBits) {
            VkQueryPoolCreateInfo qi{VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO};
            qi.queryType = VK_QUERY_TYPE_TIMESTAMP;
            qi.queryCount = 2;
            check(vkCreateQueryPool(device, &qi, nullptr, &timestamps), "RAW timestamps");
        }
        require(properties.limits.maxPerStageDescriptorStorageImages >= 4 &&
                    properties.limits.maxDescriptorSetStorageImages >= 4,
                "RAW requires four storage images");
        require(properties.limits.maxComputeWorkGroupInvocations >= 256 &&
                    properties.limits.maxComputeWorkGroupSize[0] >= 16 &&
                    properties.limits.maxComputeWorkGroupSize[1] >= 16,
                "RAW workgroup unsupported");
        std::array<VkDescriptorSetLayoutBinding, 6> bindings{};
        for (uint32_t i = 0; i < 6; i++)
            bindings[i] = {i < 3 ? i : i + 1,
                           i < 2 ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER
                                 : VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                           1, VK_SHADER_STAGE_COMPUTE_BIT, nullptr};
        VkDescriptorSetLayoutCreateInfo si{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        si.bindingCount = 6;
        si.pBindings = bindings.data();
        check(vkCreateDescriptorSetLayout(device, &si, nullptr, &setLayout), "descriptor layout");
        VkPushConstantRange push{VK_SHADER_STAGE_COMPUTE_BIT, 0, 4};
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        li.setLayoutCount = 1;
        li.pSetLayouts = &setLayout;
        li.pushConstantRangeCount = 1;
        li.pPushConstantRanges = &push;
        check(vkCreatePipelineLayout(device, &li, nullptr, &layout), "pipeline layout");
        VkShaderModuleCreateInfo sm{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        sm.codeSize = sizeof(raw_spv);
        sm.pCode = raw_spv;
        if (fc_gpu_relaxed()) {
            sm.codeSize = sizeof(raw_relaxed_spv);
            sm.pCode = raw_relaxed_spv;
        }
        check(vkCreateShaderModule(device, &sm, nullptr, &shader), "shader module");
        VkComputePipelineCreateInfo pi{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
        pi.layout = layout;
        pi.stage = {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO};
        pi.stage.stage = VK_SHADER_STAGE_COMPUTE_BIT;
        pi.stage.module = shader;
        pi.stage.pName = "main";
        groupY = fc_gpu_raw_group_y();
        groupX = fc_gpu_raw_group_x();
        require(groupY == 8 || groupY == 16, "RAW workgroup invalid");
        const uint32_t size[] = {groupX, groupY};
        VkSpecializationMapEntry entries[] = {{0, 0, 4}, {1, 4, 4}};
        VkSpecializationInfo spec{2, entries, sizeof(size), size};
        pi.stage.pSpecializationInfo = &spec;
        check(vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pi, nullptr, &pipeline),
              "compute pipeline");
        VkCommandPoolCreateInfo ci{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        ci.queueFamilyIndex = family;
        ci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        check(vkCreateCommandPool(device, &ci, nullptr, &commands), "command pool");
        VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ca.commandPool = commands;
        ca.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        ca.commandBufferCount = 1;
        check(vkAllocateCommandBuffers(device, &ca, &command), "command buffer");
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        check(vkCreateFence(device, &fi, nullptr, &fence), "fence");
    }

    void buffer(uint32_t index, VkDeviceSize size) {
        if (!size || size > properties.limits.maxStorageBufferRange)
            throw std::runtime_error("RAW buffer " + std::to_string(index) + " requests " +
                                     std::to_string(size) + " bytes, device limit " +
                                     std::to_string(properties.limits.maxStorageBufferRange));
        auto& b = buffers[index];
        b.size = size;
        VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bi.size = size;
        bi.usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT |
                   VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        bi.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        check(vkCreateBuffer(device, &bi, nullptr, &b.buffer), "create buffer");
        VkMemoryRequirements requirements;
        vkGetBufferMemoryRequirements(device, b.buffer, &requirements);
        uint32_t type = UINT32_MAX;
        for (uint32_t i = 0; i < memoryProperties.memoryTypeCount; i++) {
            auto flags = memoryProperties.memoryTypes[i].propertyFlags;
            if ((requirements.memoryTypeBits & (1u << i)) &&
                (flags &
                 (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) ==
                    (VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)) {
                type = i;
                if (flags & VK_MEMORY_PROPERTY_HOST_CACHED_BIT)
                    break;
            }
        }
        require(type != UINT32_MAX, "No coherent host-visible Vulkan memory");
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        ai.allocationSize = requirements.size;
        ai.memoryTypeIndex = type;
        check(vkAllocateMemory(device, &ai, nullptr, &b.memory), "allocate buffer");
        allocated += requirements.size;
        check(vkBindBufferMemory(device, b.buffer, b.memory, 0), "bind buffer");
        check(vkMapMemory(device, b.memory, 0, size, 0, &b.mapped), "map buffer");
    }

    void bind() {
        VkDescriptorPoolSize size[] = {{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 2},
                                       {VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 4}};
        VkDescriptorPoolCreateInfo di{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        di.maxSets = 1;
        di.poolSizeCount = 2;
        di.pPoolSizes = size;
        check(vkCreateDescriptorPool(device, &di, nullptr, &descriptors), "descriptor pool");
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool = descriptors;
        ai.descriptorSetCount = 1;
        ai.pSetLayouts = &setLayout;
        check(vkAllocateDescriptorSets(device, &ai, &set), "descriptor set");
        VkDescriptorBufferInfo infos[2]{};
        VkDescriptorImageInfo images[4]{};
        VkWriteDescriptorSet writes[6]{};
        for (uint32_t i = 0; i < 6; i++) {
            auto& write = writes[i];
            write.sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            write.dstSet = set;
            write.dstBinding = i < 3 ? i : i + 1;
            write.descriptorCount = 1;
            if (i < 2) {
                infos[i] = {buffers[i].buffer, 0, buffers[i].size};
                write.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                write.pBufferInfo = &infos[i];
            } else {
                images[i - 2] = surfaces[i - 2]->descriptor();
                write.descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
                write.pImageInfo = &images[i - 2];
            }
        }
        vkUpdateDescriptorSets(device, 6, writes, 0, nullptr);
    }

    void begin() {
        check(vkResetCommandBuffer(command, 0), "reset command");
        check(vkResetFences(device, 1, &fence), "reset fence");
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(command, &begin), "begin command");
    }

    void dispatch(uint32_t pass, uint32_t width, uint32_t height) {
        require((width + groupX - 1) / groupX <= properties.limits.maxComputeWorkGroupCount[0] &&
                    (height + groupY - 1) / groupY <= properties.limits.maxComputeWorkGroupCount[1],
                "RAW dispatch exceeds device limit");
        VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        barrier.srcAccessMask = VK_ACCESS_HOST_WRITE_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
        vkCmdPipelineBarrier(
            command, VK_PIPELINE_STAGE_HOST_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
            VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, 1, &barrier, 0, nullptr, 0, nullptr);
        vkCmdBindPipeline(command, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
        vkCmdBindDescriptorSets(command, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, 1, &set, 0,
                                nullptr);
        vkCmdPushConstants(command, layout, VK_SHADER_STAGE_COMPUTE_BIT, 0, 4, &pass);
        vkCmdDispatch(command, (width + groupX - 1) / groupX, (height + groupY - 1) / groupY, 1);
        if (pass == 4 || pass == 5) {
            barrier.srcAccessMask = VK_ACCESS_SHADER_WRITE_BIT;
            barrier.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                 VK_PIPELINE_STAGE_HOST_BIT, 0, 1, &barrier, 0, nullptr, 0,
                                 nullptr);
        }
    }

    void submit() {
        check(vkEndCommandBuffer(command), "end command");
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount = 1;
        submit.pCommandBuffers = &command;
        check(vkQueueSubmit(queue, 1, &submit, fence), "submit compute");
        pending = true;
        check(vkWaitForFences(device, 1, &fence, VK_TRUE, 10'000'000'000ULL), "wait compute");
        pending = false;
    }
};
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_c52e_filcamera_rawvulkan_VulkanRawDeveloper_process(
    JNIEnv* env, jobject, jobject input, jintArray parameters, jobject output, jdoubleArray timing,
    jlongArray imageHandle) {
    try {
        fc_gpu_clear_memory_error();
        const auto started = Clock::now();
        std::array<double, 22> times{};
        auto length = env->GetArrayLength(parameters);
        require(length >= 53, "RAW parameters truncated");
        std::vector<uint32_t> p(length);
        env->GetIntArrayRegion(parameters, 0, length, reinterpret_cast<jint*>(p.data()));
        if (env->ExceptionCheck())
            return nullptr;
        require(p[0] >= 2 && p[1] >= 2 && uint64_t(p[0]) * p[1] <= FC_MAX_PIXELS && p[2] > 0 &&
                    p[3] > 0 && uint64_t(p[2]) * p[3] <= FC_MAX_PIXELS,
                "Invalid RAW dimensions");
        auto data = env->GetDirectBufferAddress(input);
        auto bytes = env->GetDirectBufferCapacity(input);
        require(data && bytes > 0 && bytes <= 256 * 1024 * 1024 && bytes % 4 == 0,
                "Invalid RAW upload");
        auto destination = output ? env->GetDirectBufferAddress(output) : nullptr;
        require(env->GetArrayLength(timing) == 22, "RAW timing size mismatch");
        require(output ? (destination &&
                          env->GetDirectBufferCapacity(output) == int64_t(p[2]) * p[3] * 12)
                       : (imageHandle && env->GetArrayLength(imageHandle) == 1 && p[38] == 1),
                "RAW output size mismatch");
        require(p[38] <= 1 && (p[39] == 0 || p[39] == 90 || p[39] == 180 || p[39] == 270),
                "Invalid RAW output mode");
        fc_gpu_reset_counts();
        Session s;
        s.init(p[45] != 0);
        auto identityAxis = [&](uint32_t n, uint32_t offsets, uint32_t weights) {
            if (uint64_t(offsets) + n >= p.size())
                return false;
            for (uint32_t i = 0; i < n; ++i) {
                const uint64_t pos = uint64_t(weights) + uint64_t(p[offsets + i]) * 2;
                if (p[offsets + i + 1] != p[offsets + i] + 1 || pos + 1 >= p.size() ||
                    p[pos + 1] != 0x3f800000u)
                    return false;
            }
            return true;
        };
        const bool fast = (fc_gpu_optimizations() & FC_RAW_BATCH_AND_NATIVE) &&
                          identityAxis(p[2], p[10], p[12]) && identityAxis(p[3], p[11], p[13]);
        const bool batch = fc_gpu_optimizations() & FC_RAW_BATCH_AND_NATIVE;
        require(p[45] <= 1, "Invalid RAW highlight mode");
        const bool highlights = p[45] != 0;
        const size_t originalWords = p.size();
        uint64_t parameterWords = originalWords;
        if (highlights) {
            const uint64_t maskWords = uint64_t((p[0] + 2) / 3) * ((p[1] + 2) / 3);
            p[50] = (p[0] + s.groupX - 1) / s.groupX;
            p[51] = (p[1] + s.groupY - 1) / s.groupY;
            const uint64_t statsWords = uint64_t(p[50]) * p[51] * 6;
            const uint64_t words = p.size() + 2 * maskWords + statsWords + 3;
            if (words > UINT32_MAX || words * 4 > s.properties.limits.maxStorageBufferRange)
                throw std::runtime_error("RAW highlight scratch requests " +
                                         std::to_string(words * 4) + " bytes, device limit " +
                                         std::to_string(s.properties.limits.maxStorageBufferRange));
            p[46] = uint32_t(p.size());
            p[47] = uint32_t(p.size() + maskWords);
            p[48] = uint32_t(p.size() + 2 * maskWords);
            p[49] = uint32_t(p.size() + 2 * maskWords + statsWords);
            parameterWords = words;
            times[18] = double((words - originalWords) * 4);
        }
        times[20] = s.properties.limits.maxStorageBufferRange;
        s.buffer(0, bytes);
        s.buffer(1, parameterWords * 4);
        const bool rotated = p[38] == 1 && (p[39] == 90 || p[39] == 270);
        s.surface(0, p[0], p[1], 2);
        s.surface(1, fast ? 1 : p[0], fast ? 1 : p[1]);
        s.surface(2, fast ? 1 : p[2], fast ? 1 : p[1]);
        s.surface(3, rotated ? p[3] : p[2], rotated ? p[2] : p[3]);
        std::memcpy(s.buffers[0].mapped, data, bytes);
        std::memcpy(s.buffers[1].mapped, p.data(), p.size() * 4);
        s.bind();
        times[0] = ms(started);
        auto batchStart = Clock::now();
        if (batch)
            s.begin();
        for (uint32_t stage = 0; stage < (fast ? 3u : 5u); ++stage) {
            uint32_t pass = fast && stage == 2 ? 5 : stage;
            auto begin = Clock::now();
            if (!batch)
                s.begin();
            if (stage == 0 && s.timestamps)
                vkCmdResetQueryPool(s.command, s.timestamps, 0, 2);
            s.dispatch(pass, pass < 3 ? p[0] : p[2], pass < 3 ? p[1] : (pass == 3 ? p[1] : p[3]));
            if (stage == 0 && highlights) {
                if (s.timestamps)
                    vkCmdWriteTimestamp(s.command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                        s.timestamps, 0);
                for (uint32_t hp = 6; hp <= 11; ++hp) {
                    s.dispatch(hp, hp < 8 ? (p[0] + 2) / 3 : (hp == 9 ? s.groupX : p[0]),
                               hp < 8 ? (p[1] + 2) / 3 : (hp == 9 ? s.groupY : p[1]));
                }
                if (s.timestamps)
                    vkCmdWriteTimestamp(s.command, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                                        s.timestamps, 1);
            }
            if (!batch)
                s.submit();
            times[stage + 1] = ms(begin);
        }
        if (batch) {
            s.submit();
            times[1] = ms(batchStart);
            times[2] = times[3] = times[4] = times[5] = 0;
        }
        auto read = Clock::now();
        require(static_cast<const uint32_t*>(s.buffers[1].mapped)[15] == 0,
                "Nonfinite Vulkan RAW output");
        times[12] = batch ? times[1] : 0;
        times[19] = static_cast<const uint32_t*>(s.buffers[1].mapped)[52];
        if (s.timestamps) {
            uint64_t ticks[2]{};
            check(vkGetQueryPoolResults(s.device, s.timestamps, 0, 2, sizeof(ticks), ticks, 8,
                                        VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WAIT_BIT),
                  "RAW highlight timestamps");
            const uint64_t mask =
                s.timestampBits == 64 ? UINT64_MAX : ((uint64_t(1) << s.timestampBits) - 1);
            times[17] =
                double((ticks[1] - ticks[0]) & mask) * s.properties.limits.timestampPeriod / 1e6;
        }
        uint64_t adopted = 0;
        auto*& result = s.surfaces[3];
        if (destination) {
            if (!fc_surface_transfer(s.shared, result, destination, false))
                throw std::runtime_error(fc_gpu_error());
        } else {
            FcGpuImage image{result, uint64_t(p[2]) * p[3] * 12, result->width, result->height, 1};
            adopted = fc_gpu_adopt(s.shared, &image);
            require(adopted != 0, fc_gpu_error());
            result = nullptr;
        }
        times[6] = ms(read);
        times[7] = double(s.allocated);
        const auto counts = fc_gpu_counts();
        times[10] = counts.dispatchCount;
        times[11] = counts.submitCount;
        times[13] = counts.gpuNs / 1e6;
        times[14] = counts.waitNs / 1e6;
        times[15] = counts.waitCount;
        times[16] = counts.timedSubmissionCount;
        times[21] = counts.largestBufferRange;
        auto cleanup = Clock::now();
        s.close();
        times[8] = ms(cleanup);
        times[9] = ms(started);
        env->SetDoubleArrayRegion(timing, 0, 22, times.data());
        if (adopted) {
            jlong id = static_cast<jlong>(adopted);
            env->SetLongArrayRegion(imageHandle, 0, 1, &id);
            if (env->ExceptionCheck()) {
                fc_gpu_drop(adopted);
                return nullptr;
            }
        }
        return env->NewStringUTF(s.properties.deviceName);
    } catch (const std::bad_alloc&) {
        if (!env->ExceptionCheck())
            env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"), "Native allocation failed");
        return nullptr;
    } catch (const std::exception& e) {
        if (!env->ExceptionCheck())
            env->ThrowNew(env->FindClass(fc_gpu_memory_failed()
                                             ? "java/lang/OutOfMemoryError"
                                             : "java/lang/IllegalStateException"),
                          e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_c52e_filcamera_rawvulkan_VulkanRawDeveloper_dropImage(JNIEnv* env, jclass,
                                                                     jlong id) {
    if (!fc_gpu_drop(uint64_t(id)))
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),
                      "GPU image closed or off owner thread");
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_c52e_filcamera_rawvulkan_NativeBuffer_allocateNative(JNIEnv* env, jclass,
                                                                    jint bytes) {
    if (bytes <= 0 || bytes > (FC_MAX_PIXELS * 12)) {
        env->ThrowNew(env->FindClass("java/lang/IllegalArgumentException"),
                      "Invalid native buffer size");
        return 0;
    }
    void* pointer = std::malloc(size_t(bytes));
    if (!pointer) {
        env->ThrowNew(env->FindClass("java/lang/OutOfMemoryError"),
                      "Native image allocation failed");
        return 0;
    }
    return reinterpret_cast<jlong>(pointer);
}

extern "C" JNIEXPORT jobject JNICALL Java_io_github_c52e_filcamera_rawvulkan_NativeBuffer_view(
    JNIEnv* env, jclass, jlong pointer, jint bytes) {
    return env->NewDirectByteBuffer(reinterpret_cast<void*>(pointer), bytes);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_c52e_filcamera_rawvulkan_NativeBuffer_free(JNIEnv*, jclass, jlong pointer) {
    std::free(reinterpret_cast<void*>(pointer));
}
