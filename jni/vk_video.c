#define VK_USE_PLATFORM_ANDROID_KHR
#include <pthread.h>
#include <string.h>
#include <android/log.h>
#include <vulkan/vulkan.h>
#include "libretro.h"
#include "libretro_vulkan.h"
#include "vk_video.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "DOA-PS1", __VA_ARGS__)
#define CHECK(x) do { VkResult r_ = (x); if (r_ != VK_SUCCESS) { \
    LOGE("Vulkan %s = %d", #x, (int)r_); return false; } } while (0)
#define MAX_IMG 8
#define MAX_SEM 8
#define MAX_CMD 16

static struct retro_hw_render_callback hw;
static bool requested;
static const struct retro_hw_render_context_negotiation_interface_vulkan *nego;
static struct retro_hw_render_interface_vulkan iface;

static VkInstance inst;
static VkPhysicalDevice gpu;
static VkDevice dev;
static VkQueue queue;
static uint32_t family;
static VkSurfaceKHR surf;
static VkSwapchainKHR chain;
static VkImage images[MAX_IMG];
static VkExtent2D extent;
static VkCommandPool pool;
static VkCommandBuffer cmd;
static VkFence fence;
static VkSemaphore done_sem;
static pthread_mutex_t queue_lock = PTHREAD_MUTEX_INITIALIZER;

/* Data titipan core untuk frame berikutnya */
static struct retro_vulkan_image core_img;
static bool has_core_img;
static VkSemaphore waits[MAX_SEM];
static uint32_t wait_count;
static VkCommandBuffer core_cmds[MAX_CMD];
static uint32_t core_cmd_count;
static VkSemaphore core_signal;

/* ---------- Callback untuk core ---------- */
static void set_image(void *h, const struct retro_vulkan_image *img, uint32_t n,
                      const VkSemaphore *sems, uint32_t src_family) {
    (void)h; (void)src_family;
    has_core_img = img != NULL;
    if (img) core_img = *img;
    wait_count = n > MAX_SEM ? MAX_SEM : n;
    if (wait_count) memcpy(waits, sems, wait_count * sizeof(*sems));
}
static uint32_t sync_index(void *h) { (void)h; return 0; }
static uint32_t sync_mask(void *h) { (void)h; return 1; }
static void wait_sync(void *h) { (void)h; /* setiap frame sudah ditunggu */ }
static void set_cmds(void *h, uint32_t n, const VkCommandBuffer *c) {
    (void)h;
    core_cmd_count = n > MAX_CMD ? MAX_CMD : n;
    if (core_cmd_count) memcpy(core_cmds, c, core_cmd_count * sizeof(*c));
}
static void lock_queue(void *h) { (void)h; pthread_mutex_lock(&queue_lock); }
static void unlock_queue(void *h) { (void)h; pthread_mutex_unlock(&queue_lock); }
static void set_signal(void *h, VkSemaphore s) { (void)h; core_signal = s; }

void vk_prepare(void) {
    memset(&hw, 0, sizeof(hw));
    requested = false;
    nego = NULL;
    has_core_img = false;
    wait_count = core_cmd_count = 0;
    core_signal = VK_NULL_HANDLE;
}

bool vk_requested(void) { return requested; }

bool vk_env(unsigned c, void *data) {
    switch (c) {
        case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
            *(unsigned *)data = RETRO_HW_CONTEXT_VULKAN;
            return true;
        case RETRO_ENVIRONMENT_SET_HW_RENDER: {
            struct retro_hw_render_callback *cb = data;
            if (cb->context_type != RETRO_HW_CONTEXT_VULKAN) return false;
            hw = *cb;
            requested = true;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE:
            nego = data;
            return true;
        case RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE:
            if (!dev) return false;
            *(const struct retro_hw_render_interface **)data =
                (const struct retro_hw_render_interface *)&iface;
            return true;
        default:
            return false;
    }
}

/* ---------- Swapchain ---------- */
static void destroy_surface(void) {
    if (dev) vkDeviceWaitIdle(dev);
    if (chain) vkDestroySwapchainKHR(dev, chain, NULL);
    if (surf) vkDestroySurfaceKHR(inst, surf, NULL);
    chain = VK_NULL_HANDLE;
    surf = VK_NULL_HANDLE;
}

static bool create_surface(ANativeWindow *win) {
    VkAndroidSurfaceCreateInfoKHR ci = { VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR };
    ci.window = win;
    CHECK(vkCreateAndroidSurfaceKHR(inst, &ci, NULL, &surf));
    return true;
}

static bool create_chain(void) {
    VkSurfaceCapabilitiesKHR caps;
    CHECK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu, surf, &caps));
    VkSurfaceFormatKHR formats[32];
    uint32_t n = 32;
    vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surf, &n, formats);
    if (!n) return false;
    VkSurfaceFormatKHR fmt = formats[0];
    for (uint32_t i = 0; i < n; i++)
        if (formats[i].format == VK_FORMAT_R8G8B8A8_UNORM) fmt = formats[i];

    VkSwapchainCreateInfoKHR ci = { VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR };
    ci.surface = surf;
    ci.minImageCount = caps.minImageCount + 1;
    if (caps.maxImageCount && ci.minImageCount > caps.maxImageCount)
        ci.minImageCount = caps.maxImageCount;
    ci.imageFormat = fmt.format;
    ci.imageColorSpace = fmt.colorSpace;
    extent = caps.currentExtent;
    ci.imageExtent = extent;
    ci.imageArrayLayers = 1;
    ci.imageUsage = VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    ci.preTransform = (caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
            ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR : caps.currentTransform;
    ci.compositeAlpha = (caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
            ? VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR : VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
    ci.presentMode = VK_PRESENT_MODE_FIFO_KHR;
    /* MAILBOX tidak menahan emulator menunggu vsync, tempo diatur audio */
    VkPresentModeKHR modes[8];
    uint32_t m = 8;
    vkGetPhysicalDeviceSurfacePresentModesKHR(gpu, surf, &m, modes);
    for (uint32_t i = 0; i < m; i++)
        if (modes[i] == VK_PRESENT_MODE_MAILBOX_KHR) ci.presentMode = modes[i];
    LOGE("vk: presentMode=%d", (int)ci.presentMode);
    ci.clipped = VK_TRUE;
    CHECK(vkCreateSwapchainKHR(dev, &ci, NULL, &chain));
    n = MAX_IMG;
    CHECK(vkGetSwapchainImagesKHR(dev, chain, &n, images));
    return true;
}

void vk_set_window(ANativeWindow *win) {
    if (!dev) return;
    destroy_surface();
    if (win && create_surface(win)) {
        VkBool32 ok = VK_FALSE;
        vkGetPhysicalDeviceSurfaceSupportKHR(gpu, family, surf, &ok);
        if (!ok || !create_chain()) LOGE("Swapchain gagal dibuat");
    }
}

/* ---------- Instance dan device ---------- */
bool vk_init(ANativeWindow *win) {
    if (!win || !nego || !nego->create_device) return false;
    const char *iext[] = { "VK_KHR_surface", "VK_KHR_android_surface",
                           "VK_KHR_get_physical_device_properties2" };
    VkApplicationInfo app = { VK_STRUCTURE_TYPE_APPLICATION_INFO };
    app.apiVersion = VK_MAKE_VERSION(1, 0, 0);
    const VkApplicationInfo *core_app =
            nego->get_application_info ? nego->get_application_info() : NULL;
    VkInstanceCreateInfo ici = { VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO };
    ici.pApplicationInfo = core_app ? core_app : &app;
    ici.enabledExtensionCount = 3;
    ici.ppEnabledExtensionNames = iext;
    CHECK(vkCreateInstance(&ici, NULL, &inst));
    if (!create_surface(win)) return false;

    struct retro_vulkan_context ctx;
    memset(&ctx, 0, sizeof(ctx));
    const char *dext[] = { VK_KHR_SWAPCHAIN_EXTENSION_NAME };
    VkPhysicalDeviceFeatures features;
    memset(&features, 0, sizeof(features));
    if (!nego->create_device(&ctx, inst, VK_NULL_HANDLE, surf, vkGetInstanceProcAddr,
                             dext, 1, NULL, 0, &features)) {
        LOGE("Core gagal membuat device Vulkan");
        return false;
    }
    gpu = ctx.gpu;
    dev = ctx.device;
    queue = ctx.queue;
    family = ctx.queue_family_index;

    VkCommandPoolCreateInfo pci = { VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO };
    pci.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    pci.queueFamilyIndex = family;
    CHECK(vkCreateCommandPool(dev, &pci, NULL, &pool));
    VkCommandBufferAllocateInfo ai = { VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO };
    ai.commandPool = pool;
    ai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    ai.commandBufferCount = 1;
    CHECK(vkAllocateCommandBuffers(dev, &ai, &cmd));
    VkFenceCreateInfo fci = { VK_STRUCTURE_TYPE_FENCE_CREATE_INFO };
    CHECK(vkCreateFence(dev, &fci, NULL, &fence));
    VkSemaphoreCreateInfo sci = { VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO };
    CHECK(vkCreateSemaphore(dev, &sci, NULL, &done_sem));

    memset(&iface, 0, sizeof(iface));
    iface.interface_type = RETRO_HW_RENDER_INTERFACE_VULKAN;
    iface.interface_version = RETRO_HW_RENDER_INTERFACE_VULKAN_VERSION;
    iface.handle = &iface;
    iface.instance = inst;
    iface.gpu = gpu;
    iface.device = dev;
    iface.get_device_proc_addr = vkGetDeviceProcAddr;
    iface.get_instance_proc_addr = vkGetInstanceProcAddr;
    iface.queue = queue;
    iface.queue_index = family;
    iface.set_image = set_image;
    iface.get_sync_index = sync_index;
    iface.get_sync_index_mask = sync_mask;
    iface.set_command_buffers = set_cmds;
    iface.wait_sync_index = wait_sync;
    iface.lock_queue = lock_queue;
    iface.unlock_queue = unlock_queue;
    iface.set_signal_semaphore = set_signal;
    return true;
}

void vk_context_reset(void) { if (hw.context_reset) hw.context_reset(); }
void vk_context_destroy(void) {
    if (dev) vkDeviceWaitIdle(dev);
    if (hw.context_destroy) hw.context_destroy();
}

/* ---------- Tampilkan frame ---------- */
static void barrier(VkImage img, VkImageSubresourceRange range,
                    VkImageLayout from, VkImageLayout to) {
    VkImageMemoryBarrier b = { VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER };
    b.srcAccessMask = VK_ACCESS_MEMORY_WRITE_BIT;
    b.dstAccessMask = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
    b.oldLayout = from;
    b.newLayout = to;
    b.srcQueueFamilyIndex = b.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    b.image = img;
    b.subresourceRange = range;
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
            VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, 0, NULL, 0, NULL, 1, &b);
}

static void record_blit(uint32_t index, unsigned w, unsigned h) {
    VkImage src = core_img.create_info.image, dst = images[index];
    VkImageSubresourceRange src_range = core_img.create_info.subresourceRange;
    VkImageSubresourceRange dst_range = { VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1 };
    barrier(src, src_range, core_img.image_layout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
    barrier(dst, dst_range, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
    VkImageBlit r;
    memset(&r, 0, sizeof(r));
    r.srcSubresource.aspectMask = r.dstSubresource.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;
    r.srcSubresource.mipLevel = src_range.baseMipLevel;
    r.srcSubresource.baseArrayLayer = src_range.baseArrayLayer;
    r.srcSubresource.layerCount = r.dstSubresource.layerCount = 1;
    r.srcOffsets[1] = (VkOffset3D){ (int32_t)w, (int32_t)h, 1 };
    r.dstOffsets[1] = (VkOffset3D){ (int32_t)extent.width, (int32_t)extent.height, 1 };
    vkCmdBlitImage(cmd, src, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                   dst, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &r, VK_FILTER_LINEAR);
    barrier(src, src_range, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, core_img.image_layout);
    barrier(dst, dst_range, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR);
}

void vk_frame(bool has_image, unsigned w, unsigned h) {
    if (!dev) return;
    uint32_t index = 0;
    bool show = false;
    static unsigned ticks;
    static unsigned last_h;
    bool changed = h != last_h;
    last_h = h;
    if (ticks++ % 120 == 0 || changed)
        LOGE("vk: gambar=%d core=%d chain=%d layar=%ux%u frame=%ux%u format=%d",
             has_image, has_core_img, chain != VK_NULL_HANDLE,
             extent.width, extent.height, w, h,
             has_core_img ? (int)core_img.create_info.format : 0);
    if (has_image && has_core_img && chain) {
        VkResult r = vkAcquireNextImageKHR(dev, chain, UINT64_MAX, VK_NULL_HANDLE, fence, &index);
        if (r == VK_SUCCESS || r == VK_SUBOPTIMAL_KHR) {
            vkWaitForFences(dev, 1, &fence, VK_TRUE, UINT64_MAX);
            vkResetFences(dev, 1, &fence);
            show = true;
        } else {
            if (ticks % 120 == 1) LOGE("vk: acquire=%d", (int)r);
            if (r == VK_ERROR_OUT_OF_DATE_KHR) { /* layar berubah, buat ulang */
                vkDeviceWaitIdle(dev);
                vkDestroySwapchainKHR(dev, chain, NULL);
                chain = VK_NULL_HANDLE;
                if (!create_chain()) LOGE("Swapchain gagal dibuat ulang");
            }
        }
    }

    VkCommandBuffer list[MAX_CMD + 1];
    uint32_t count = core_cmd_count;
    memcpy(list, core_cmds, count * sizeof(*list));
    if (show) {
        VkCommandBufferBeginInfo bi = { VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
        bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        vkBeginCommandBuffer(cmd, &bi);
        record_blit(index, w, h);
        vkEndCommandBuffer(cmd);
        list[count++] = cmd;
    }

    VkPipelineStageFlags stages[MAX_SEM];
    for (uint32_t i = 0; i < wait_count; i++) stages[i] = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
    VkSemaphore signals[2];
    uint32_t nsig = 0;
    if (core_signal) signals[nsig++] = core_signal;
    if (show) signals[nsig++] = done_sem;

    VkSubmitInfo si = { VK_STRUCTURE_TYPE_SUBMIT_INFO };
    si.waitSemaphoreCount = wait_count;
    si.pWaitSemaphores = waits;
    si.pWaitDstStageMask = stages;
    si.commandBufferCount = count;
    si.pCommandBuffers = list;
    si.signalSemaphoreCount = nsig;
    si.pSignalSemaphores = signals;

    pthread_mutex_lock(&queue_lock);
    if (count || wait_count || nsig) vkQueueSubmit(queue, 1, &si, VK_NULL_HANDLE);
    if (show) {
        VkPresentInfoKHR pi = { VK_STRUCTURE_TYPE_PRESENT_INFO_KHR };
        pi.waitSemaphoreCount = 1;
        pi.pWaitSemaphores = &done_sem;
        pi.swapchainCount = 1;
        pi.pSwapchains = &chain;
        pi.pImageIndices = &index;
        vkQueuePresentKHR(queue, &pi);
    }
    vkQueueWaitIdle(queue);
    pthread_mutex_unlock(&queue_lock);
    wait_count = core_cmd_count = 0;
    core_signal = VK_NULL_HANDLE;
}

void vk_deinit(void) {
    destroy_surface();
    if (dev) {
        if (done_sem) vkDestroySemaphore(dev, done_sem, NULL);
        if (fence) vkDestroyFence(dev, fence, NULL);
        if (pool) vkDestroyCommandPool(dev, pool, NULL);
    }
    if (nego && nego->destroy_device) nego->destroy_device();
    if (dev) vkDestroyDevice(dev, NULL);
    if (inst) vkDestroyInstance(inst, NULL);
    dev = VK_NULL_HANDLE;
    inst = VK_NULL_HANDLE;
    done_sem = VK_NULL_HANDLE;
    fence = VK_NULL_HANDLE;
    pool = VK_NULL_HANDLE;
    vk_prepare();
}
