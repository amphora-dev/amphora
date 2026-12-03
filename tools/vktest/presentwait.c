/*
 * VK_KHR_present_id / VK_KHR_present_wait / VK_KHR_present_id2 / VK_KHR_present_wait2
 * end-to-end verification test (64-bit ARM64EC and 32-bit WoW64).
 *
 *   x86_64-w64-mingw32-clang -O2 -Wall -I<vk-inc> -o presentwait64.exe presentwait.c -luser32
 *   i686-w64-mingw32-clang   -O2 -Wall -I<vk-inc> -o presentwait32.exe presentwait.c -luser32
 *
 * Verifies:
 *   1. Extension enumeration (present_id, present_wait, present_id2, present_wait2)
 *   2. vkGetPhysicalDeviceFeatures2 (presentId, presentWait, presentId2, presentWait2)
 *   3. vkGetPhysicalDeviceSurfaceCapabilities2KHR (presentId2Supported, presentWait2Supported)
 *   4. vkGetDeviceProcAddr gating (NULL when extension not enabled; non-NULL when enabled)
 *   5. VK_KHR_present_wait (FIFO): timeout=0 -> VK_TIMEOUT, wait on presented ID -> VK_SUCCESS,
 *      wait on already-completed ID with timeout=0 -> VK_SUCCESS
 *   6. Concurrent background waiter thread + oldSwapchain retirement -> VK_ERROR_OUT_OF_DATE_KHR
 *   7. VK_KHR_present_wait2 (MAILBOX & IMMEDIATE): VkPresentId2KHR + vkWaitForPresent2KHR
 */
#define VK_NO_PROTOTYPES
#define VK_USE_PLATFORM_WIN32_KHR
#include <windows.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <vulkan/vulkan.h>

/* Define KHR_present_id2 / KHR_present_wait2 structs if Vulkan headers predate them. */
#ifndef VK_KHR_PRESENT_ID_2_EXTENSION_NAME
#define VK_KHR_PRESENT_ID_2_EXTENSION_NAME "VK_KHR_present_id2"
#define VK_STRUCTURE_TYPE_SURFACE_CAPABILITIES_PRESENT_ID_2_KHR ((VkStructureType)1000479000)
#define VK_STRUCTURE_TYPE_PRESENT_ID_2_KHR ((VkStructureType)1000479001)
#define VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_2_FEATURES_KHR ((VkStructureType)1000479002)
#define VK_SWAPCHAIN_CREATE_PRESENT_ID_2_BIT_KHR ((VkSwapchainCreateFlagBitsKHR)0x00000040)
typedef struct VkSurfaceCapabilitiesPresentId2KHR {
    VkStructureType sType;
    void *pNext;
    VkBool32 presentId2Supported;
} VkSurfaceCapabilitiesPresentId2KHR;
typedef struct VkPresentId2KHR {
    VkStructureType sType;
    const void *pNext;
    uint32_t swapchainCount;
    const uint64_t *pPresentIds;
} VkPresentId2KHR;
typedef struct VkPhysicalDevicePresentId2FeaturesKHR {
    VkStructureType sType;
    void *pNext;
    VkBool32 presentId2;
} VkPhysicalDevicePresentId2FeaturesKHR;
#endif

#ifndef VK_KHR_PRESENT_WAIT_2_EXTENSION_NAME
#define VK_KHR_PRESENT_WAIT_2_EXTENSION_NAME "VK_KHR_present_wait2"
#define VK_STRUCTURE_TYPE_SURFACE_CAPABILITIES_PRESENT_WAIT_2_KHR ((VkStructureType)1000480000)
#define VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_2_FEATURES_KHR ((VkStructureType)1000480001)
#define VK_STRUCTURE_TYPE_PRESENT_WAIT_2_INFO_KHR ((VkStructureType)1000480002)
#define VK_SWAPCHAIN_CREATE_PRESENT_WAIT_2_BIT_KHR ((VkSwapchainCreateFlagBitsKHR)0x00000080)
typedef struct VkSurfaceCapabilitiesPresentWait2KHR {
    VkStructureType sType;
    void *pNext;
    VkBool32 presentWait2Supported;
} VkSurfaceCapabilitiesPresentWait2KHR;
typedef struct VkPhysicalDevicePresentWait2FeaturesKHR {
    VkStructureType sType;
    void *pNext;
    VkBool32 presentWait2;
} VkPhysicalDevicePresentWait2FeaturesKHR;
typedef struct VkPresentWait2InfoKHR {
    VkStructureType sType;
    const void *pNext;
    uint64_t presentId;
    uint64_t timeout;
} VkPresentWait2InfoKHR;
typedef VkResult (VKAPI_PTR *PFN_vkWaitForPresent2KHR)(VkDevice, VkSwapchainKHR, const VkPresentWait2InfoKHR *);
#endif

static FILE *g_log;
static int g_fails;

static void log_line(const char *fmt, ...)
{
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    printf("%s\n", buf);
    fflush(stdout);
    if (g_log) {
        fprintf(g_log, "%s\n", buf);
        fflush(g_log);
    }
}

static void check(int ok, const char *fmt, ...)
{
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    log_line("%s %s", ok ? "PASS" : "FAIL", buf);
    if (!ok) g_fails++;
}

static int has_ext(const VkExtensionProperties *exts, uint32_t count, const char *name)
{
    for (uint32_t i = 0; i < count; i++)
        if (strcmp(exts[i].extensionName, name) == 0) return 1;
    return 0;
}

static LRESULT CALLBACK wnd_proc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp)
{
    return DefWindowProcA(hwnd, msg, wp, lp);
}

struct waiter_ctx {
    PFN_vkWaitForPresentKHR wait_fn;
    VkDevice dev;
    VkSwapchainKHR sc;
    uint64_t id;
    uint64_t timeout_ns;
    VkResult result;
    DWORD elapsed_ms;
};

static DWORD WINAPI waiter_thread(LPVOID arg)
{
    struct waiter_ctx *ctx = (struct waiter_ctx *)arg;
    DWORD t0 = GetTickCount();
    ctx->result = ctx->wait_fn(ctx->dev, ctx->sc, ctx->id, ctx->timeout_ns);
    ctx->elapsed_ms = GetTickCount() - t0;
    return 0;
}

static VkSwapchainKHR create_swapchain(
    PFN_vkCreateSwapchainKHR pCreateSwapchain,
    VkDevice dev, VkSurfaceKHR surface, VkFormat fmt, VkColorSpaceKHR cs, VkExtent2D extent,
    VkPresentModeKHR mode, VkSwapchainCreateFlagsKHR flags, VkSwapchainKHR old_sc)
{
    VkSwapchainCreateInfoKHR ci = {0};
    ci.sType = VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR;
    ci.flags = flags;
    ci.surface = surface;
    ci.minImageCount = 3;
    ci.imageFormat = fmt;
    ci.imageColorSpace = cs;
    ci.imageExtent = extent;
    ci.imageArrayLayers = 1;
    ci.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
    ci.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
    ci.preTransform = VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR;
    ci.compositeAlpha = VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
    ci.presentMode = mode;
    ci.clipped = VK_TRUE;
    ci.oldSwapchain = old_sc;

    VkSwapchainKHR sc = VK_NULL_HANDLE;
    VkResult res = pCreateSwapchain(dev, &ci, NULL, &sc);
    if (res != VK_SUCCESS) {
        log_line("FAIL vkCreateSwapchainKHR(mode=%d, flags=0x%x) -> %d", mode, flags, res);
        g_fails++;
        return VK_NULL_HANDLE;
    }
    return sc;
}

int main(int argc, char **argv)
{
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--log") == 0 && i + 1 < argc) {
            g_log = fopen(argv[++i], "w");
        }
    }

    log_line("presentwait test (%u-bit)", (unsigned)(sizeof(void *) * 8));

    HMODULE vk = LoadLibraryA("vulkan-1.dll");
    check(vk != NULL, "LoadLibrary(vulkan-1.dll)");
    if (!vk) goto done;

    PFN_vkGetInstanceProcAddr pGIPA = (PFN_vkGetInstanceProcAddr)(void *)GetProcAddress(vk, "vkGetInstanceProcAddr");
    check(pGIPA != NULL, "vkGetInstanceProcAddr resolved");
    if (!pGIPA) goto done;
    PFN_vkCreateInstance pCreateInstance = (PFN_vkCreateInstance)pGIPA(VK_NULL_HANDLE, "vkCreateInstance");
    check(pCreateInstance != NULL, "vkCreateInstance resolved");
    if (!pCreateInstance) goto done;

    const char *inst_exts[] = {
        VK_KHR_SURFACE_EXTENSION_NAME,
        VK_KHR_WIN32_SURFACE_EXTENSION_NAME,
        VK_KHR_GET_SURFACE_CAPABILITIES_2_EXTENSION_NAME,
    };
    VkApplicationInfo app = {0};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.apiVersion = VK_API_VERSION_1_1;
    VkInstanceCreateInfo ici = {0};
    ici.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    ici.pApplicationInfo = &app;
    ici.enabledExtensionCount = 3;
    ici.ppEnabledExtensionNames = inst_exts;

    VkInstance inst = VK_NULL_HANDLE;
    VkResult res = pCreateInstance(&ici, NULL, &inst);
    check(res == VK_SUCCESS, "vkCreateInstance -> %d", res);
    if (res != VK_SUCCESS) goto done;

#define LOAD_I(fn) PFN_##fn p_##fn = (PFN_##fn)pGIPA(inst, #fn)
    LOAD_I(vkDestroyInstance);
    LOAD_I(vkEnumeratePhysicalDevices);
    LOAD_I(vkEnumerateDeviceExtensionProperties);
    LOAD_I(vkGetPhysicalDeviceFeatures2);
    LOAD_I(vkCreateDevice);
    LOAD_I(vkGetDeviceProcAddr);
    LOAD_I(vkCreateWin32SurfaceKHR);
    LOAD_I(vkDestroySurfaceKHR);
    LOAD_I(vkGetPhysicalDeviceSurfaceFormatsKHR);
    LOAD_I(vkGetPhysicalDeviceSurfaceCapabilities2KHR);
#undef LOAD_I
    check(p_vkEnumeratePhysicalDevices && p_vkEnumerateDeviceExtensionProperties &&
          p_vkGetPhysicalDeviceFeatures2 && p_vkCreateDevice && p_vkGetDeviceProcAddr &&
          p_vkCreateWin32SurfaceKHR && p_vkDestroySurfaceKHR &&
          p_vkGetPhysicalDeviceSurfaceFormatsKHR && p_vkGetPhysicalDeviceSurfaceCapabilities2KHR,
          "instance Vulkan entry points resolved");
    if (!p_vkEnumeratePhysicalDevices || !p_vkEnumerateDeviceExtensionProperties ||
        !p_vkGetPhysicalDeviceFeatures2 || !p_vkCreateDevice || !p_vkGetDeviceProcAddr ||
        !p_vkCreateWin32SurfaceKHR || !p_vkDestroySurfaceKHR ||
        !p_vkGetPhysicalDeviceSurfaceFormatsKHR || !p_vkGetPhysicalDeviceSurfaceCapabilities2KHR)
        goto done;

    uint32_t gpu_count = 1;
    VkPhysicalDevice gpu = VK_NULL_HANDLE;
    res = p_vkEnumeratePhysicalDevices(inst, &gpu_count, &gpu);
    check((res == VK_SUCCESS || res == VK_INCOMPLETE) && gpu != VK_NULL_HANDLE, "physical device found");
    if (!gpu) goto done;

    uint32_t ext_count = 0;
    p_vkEnumerateDeviceExtensionProperties(gpu, NULL, &ext_count, NULL);
    VkExtensionProperties *exts = (VkExtensionProperties *)calloc(ext_count + 1, sizeof(*exts));
    p_vkEnumerateDeviceExtensionProperties(gpu, NULL, &ext_count, exts);

    check(has_ext(exts, ext_count, VK_KHR_PRESENT_ID_EXTENSION_NAME), "ext VK_KHR_present_id advertised");
    check(has_ext(exts, ext_count, VK_KHR_PRESENT_WAIT_EXTENSION_NAME), "ext VK_KHR_present_wait advertised");
    check(has_ext(exts, ext_count, VK_KHR_PRESENT_ID_2_EXTENSION_NAME), "ext VK_KHR_present_id2 advertised");
    check(has_ext(exts, ext_count, VK_KHR_PRESENT_WAIT_2_EXTENSION_NAME), "ext VK_KHR_present_wait2 advertised");
    free(exts);

    /* Query Features2 */
    VkPhysicalDevicePresentWait2FeaturesKHR f_pw2 = { VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_2_FEATURES_KHR, NULL, VK_FALSE };
    VkPhysicalDevicePresentId2FeaturesKHR f_pi2 = { VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_2_FEATURES_KHR, &f_pw2, VK_FALSE };
    VkPhysicalDevicePresentWaitFeaturesKHR f_pw1 = { VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_WAIT_FEATURES_KHR, &f_pi2, VK_FALSE };
    VkPhysicalDevicePresentIdFeaturesKHR f_pi1 = { VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PRESENT_ID_FEATURES_KHR, &f_pw1, VK_FALSE };
    VkPhysicalDeviceFeatures2 f2 = { VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2, &f_pi1 };
    p_vkGetPhysicalDeviceFeatures2(gpu, &f2);
    check(f_pi1.presentId == VK_TRUE, "Features2.presentId == TRUE (%u)", f_pi1.presentId);
    check(f_pw1.presentWait == VK_TRUE, "Features2.presentWait == TRUE (%u)", f_pw1.presentWait);
    check(f_pi2.presentId2 == VK_TRUE, "Features2.presentId2 == TRUE (%u)", f_pi2.presentId2);
    check(f_pw2.presentWait2 == VK_TRUE, "Features2.presentWait2 == TRUE (%u)", f_pw2.presentWait2);

    /* Create window & surface */
    WNDCLASSA wc = {0};
    wc.lpfnWndProc = wnd_proc;
    wc.hInstance = GetModuleHandleA(NULL);
    wc.lpszClassName = "AmphoraPresentWaitTest";
    RegisterClassA(&wc);
    HWND hwnd = CreateWindowA(wc.lpszClassName, "presentwait", WS_OVERLAPPEDWINDOW | WS_VISIBLE,
                              40, 40, 300, 300, NULL, NULL, wc.hInstance, NULL);
    check(hwnd != NULL, "CreateWindowA");
    if (!hwnd) goto done;

    VkWin32SurfaceCreateInfoKHR sci = {0};
    sci.sType = VK_STRUCTURE_TYPE_WIN32_SURFACE_CREATE_INFO_KHR;
    sci.hinstance = wc.hInstance;
    sci.hwnd = hwnd;
    VkSurfaceKHR surface = VK_NULL_HANDLE;
    res = p_vkCreateWin32SurfaceKHR(inst, &sci, NULL, &surface);
    check(res == VK_SUCCESS, "vkCreateWin32SurfaceKHR -> %d", res);
    if (res != VK_SUCCESS) goto done;

    /* Query SurfaceCapabilities2KHR for present_id2 / present_wait2 */
    VkSurfaceCapabilitiesPresentWait2KHR cap_pw2 = { VK_STRUCTURE_TYPE_SURFACE_CAPABILITIES_PRESENT_WAIT_2_KHR, NULL, VK_FALSE };
    VkSurfaceCapabilitiesPresentId2KHR cap_pi2 = { VK_STRUCTURE_TYPE_SURFACE_CAPABILITIES_PRESENT_ID_2_KHR, &cap_pw2, VK_FALSE };
    VkSurfaceCapabilities2KHR caps2 = { VK_STRUCTURE_TYPE_SURFACE_CAPABILITIES_2_KHR, &cap_pi2 };
    VkPhysicalDeviceSurfaceInfo2KHR sinfo = { VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SURFACE_INFO_2_KHR, NULL, surface };
    res = p_vkGetPhysicalDeviceSurfaceCapabilities2KHR(gpu, &sinfo, &caps2);
    check(res == VK_SUCCESS, "vkGetPhysicalDeviceSurfaceCapabilities2KHR -> %d", res);
    check(cap_pi2.presentId2Supported == VK_TRUE, "SurfaceCaps2.presentId2Supported == TRUE (%u)", cap_pi2.presentId2Supported);
    check(cap_pw2.presentWait2Supported == VK_TRUE, "SurfaceCaps2.presentWait2Supported == TRUE (%u)", cap_pw2.presentWait2Supported);

    VkExtent2D extent = caps2.surfaceCapabilities.currentExtent;
    if (extent.width == 0 || extent.width == 0xffffffffu) extent.width = 256;
    if (extent.height == 0 || extent.height == 0xffffffffu) extent.height = 256;

    /* Check gating: device WITHOUT present_wait returns NULL for vkWaitForPresentKHR */
    float prio = 1.0f;
    VkDeviceQueueCreateInfo qci = { VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO, NULL, 0, 0, 1, &prio };
    const char *plain_exts[] = { VK_KHR_SWAPCHAIN_EXTENSION_NAME };
    VkDeviceCreateInfo plain_dci = { VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, NULL, 0, 1, &qci, 0, NULL, 1, plain_exts, NULL };
    VkDevice plain_dev = VK_NULL_HANDLE;
    res = p_vkCreateDevice(gpu, &plain_dci, NULL, &plain_dev);
    check(res == VK_SUCCESS, "vkCreateDevice(plain swapchain) -> %d", res);
    if (res == VK_SUCCESS) {
        PFN_vkVoidFunction fn1 = p_vkGetDeviceProcAddr(plain_dev, "vkWaitForPresentKHR");
        PFN_vkVoidFunction fn2 = p_vkGetDeviceProcAddr(plain_dev, "vkWaitForPresent2KHR");
        check(fn1 == NULL, "vkGetDeviceProcAddr(vkWaitForPresentKHR) == NULL when disabled");
        check(fn2 == NULL, "vkGetDeviceProcAddr(vkWaitForPresent2KHR) == NULL when disabled");
        PFN_vkDestroyDevice pDestroyPlain = (PFN_vkDestroyDevice)p_vkGetDeviceProcAddr(plain_dev, "vkDestroyDevice");
        if (pDestroyPlain) pDestroyPlain(plain_dev, NULL);
    }

    /* Create device WITH present_id + present_wait + present_id2 + present_wait2 */
    const char *dev_exts[] = {
        VK_KHR_SWAPCHAIN_EXTENSION_NAME,
        VK_KHR_PRESENT_ID_EXTENSION_NAME,
        VK_KHR_PRESENT_WAIT_EXTENSION_NAME,
        VK_KHR_PRESENT_ID_2_EXTENSION_NAME,
        VK_KHR_PRESENT_WAIT_2_EXTENSION_NAME,
    };
    VkDeviceCreateInfo dci = { VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO, &f_pi1, 0, 1, &qci, 0, NULL, 5, dev_exts, NULL };
    VkDevice dev = VK_NULL_HANDLE;
    res = p_vkCreateDevice(gpu, &dci, NULL, &dev);
    check(res == VK_SUCCESS, "vkCreateDevice(all present_wait exts) -> %d", res);
    if (res != VK_SUCCESS) goto done;

#define LOAD_D(fn) PFN_##fn p_##fn = (PFN_##fn)p_vkGetDeviceProcAddr(dev, #fn)
    LOAD_D(vkDestroyDevice);
    LOAD_D(vkGetDeviceQueue);
    LOAD_D(vkDeviceWaitIdle);
    LOAD_D(vkCreateSemaphore);
    LOAD_D(vkDestroySemaphore);
    LOAD_D(vkCreateSwapchainKHR);
    LOAD_D(vkDestroySwapchainKHR);
    LOAD_D(vkAcquireNextImageKHR);
    LOAD_D(vkQueuePresentKHR);
    LOAD_D(vkWaitForPresentKHR);
    LOAD_D(vkWaitForPresent2KHR);
#undef LOAD_D
    check(p_vkWaitForPresentKHR != NULL, "vkWaitForPresentKHR resolved when enabled");
    check(p_vkWaitForPresent2KHR != NULL, "vkWaitForPresent2KHR resolved when enabled");
    if (!p_vkWaitForPresentKHR || !p_vkWaitForPresent2KHR || !p_vkCreateSwapchainKHR ||
        !p_vkDestroySwapchainKHR || !p_vkAcquireNextImageKHR || !p_vkQueuePresentKHR)
        goto done;

    VkQueue queue = VK_NULL_HANDLE;
    p_vkGetDeviceQueue(dev, 0, 0, &queue);

    uint32_t fmt_count = 1;
    VkSurfaceFormatKHR sfmt = { VK_FORMAT_R8G8B8A8_UNORM, VK_COLOR_SPACE_SRGB_NONLINEAR_KHR };
    p_vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &fmt_count, &sfmt);

    VkSemaphoreCreateInfo sem_ci = { VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO, NULL, 0 };
    VkSemaphore acq_sems[4] = {0};
    for (int i = 0; i < 4; i++) {
        res = p_vkCreateSemaphore(dev, &sem_ci, NULL, &acq_sems[i]);
        if (res != VK_SUCCESS) { check(0, "vkCreateSemaphore[%d] -> %d", i, res); goto done; }
    }
    unsigned sem_idx = 0;

    /* 1. FIFO + VK_KHR_present_id / VK_KHR_present_wait */
    VkSwapchainKHR sc1 = create_swapchain(p_vkCreateSwapchainKHR, dev, surface, sfmt.format, sfmt.colorSpace,
                                          extent, VK_PRESENT_MODE_FIFO_KHR, 0, VK_NULL_HANDLE);
    if (!sc1) goto done;

    /* Timeout=0 on future ID must return VK_TIMEOUT (NOT VK_NOT_READY) */
    res = p_vkWaitForPresentKHR(dev, sc1, 9999, 0);
    check(res == VK_TIMEOUT, "vkWaitForPresentKHR(future, timeout=0) == VK_TIMEOUT (got %d)", res);

    for (uint64_t id = 10; id <= 30; id += 10) {
        VkSemaphore sem = acq_sems[sem_idx++ & 3u];
        uint32_t idx = 0;
        res = p_vkAcquireNextImageKHR(dev, sc1, 5000000000ULL, sem, VK_NULL_HANDLE, &idx);
        if (res < 0) { check(0, "FIFO acquire id=%llu -> %d", (unsigned long long)id, res); break; }
        VkPresentIdKHR pid = { VK_STRUCTURE_TYPE_PRESENT_ID_KHR, NULL, 1, &id };
        VkPresentInfoKHR pi = { VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, &pid, 1, &sem, 1, &sc1, &idx, NULL };
        res = p_vkQueuePresentKHR(queue, &pi);
        if (res < 0) { check(0, "FIFO present id=%llu -> %d", (unsigned long long)id, res); break; }
    }
    res = p_vkWaitForPresentKHR(dev, sc1, 30, 5000000000ULL);
    check(res == VK_SUCCESS, "FIFO vkWaitForPresentKHR(30, 5s) == VK_SUCCESS (got %d)", res);
    res = p_vkWaitForPresentKHR(dev, sc1, 10, 0);
    check(res == VK_SUCCESS, "FIFO vkWaitForPresentKHR(10, 0) already completed == VK_SUCCESS (got %d)", res);

    /* 2. Concurrent waiter thread + oldSwapchain retirement */
    struct waiter_ctx wctx = { p_vkWaitForPresentKHR, dev, sc1, 999999, 5000000000ULL, VK_SUCCESS, 0 };
    HANDLE th = CreateThread(NULL, 0, waiter_thread, &wctx, 0, NULL);
    check(th != NULL, "CreateThread(waiter_thread)");
    if (th) Sleep(80);
    VkSwapchainKHR sc2 = create_swapchain(
        p_vkCreateSwapchainKHR, dev, surface, sfmt.format, sfmt.colorSpace, extent,
        VK_PRESENT_MODE_MAILBOX_KHR,
        VK_SWAPCHAIN_CREATE_PRESENT_ID_2_BIT_KHR | VK_SWAPCHAIN_CREATE_PRESENT_WAIT_2_BIT_KHR,
        sc1);
    DWORD wait_res = th ? WaitForSingleObject(th, 5000) : WAIT_OBJECT_0;
    if (th) {
        if (wait_res == WAIT_OBJECT_0) {
            CloseHandle(th);
            check(wctx.result == VK_ERROR_OUT_OF_DATE_KHR && wctx.elapsed_ms < 2000,
                  "retired oldSwapchain woke concurrent waiter with VK_ERROR_OUT_OF_DATE_KHR (got %d in %lu ms)",
                  wctx.result, (unsigned long)wctx.elapsed_ms);
            p_vkDestroySwapchainKHR(dev, sc1, NULL);
        } else {
            check(0, "waiter_thread did not exit within 5s (wait_res=%lu); skipping sc1 destroy",
                  (unsigned long)wait_res);
            CloseHandle(th);
        }
    } else {
        p_vkDestroySwapchainKHR(dev, sc1, NULL);
    }

    /* 3. MAILBOX + VK_KHR_present_id2 / VK_KHR_present_wait2 */
    if (sc2) {
        VkPresentWait2InfoKHR wi_future = { VK_STRUCTURE_TYPE_PRESENT_WAIT_2_INFO_KHR, NULL, 9999, 0 };
        res = p_vkWaitForPresent2KHR(dev, sc2, &wi_future);
        check(res == VK_TIMEOUT, "vkWaitForPresent2KHR(future, 0) == VK_TIMEOUT (got %d)", res);

        for (uint64_t id = 1; id <= 10; id++) {
            VkSemaphore sem = acq_sems[sem_idx++ & 3u];
            uint32_t idx = 0;
            res = p_vkAcquireNextImageKHR(dev, sc2, 5000000000ULL, sem, VK_NULL_HANDLE, &idx);
            if (res < 0) { check(0, "MAILBOX acquire id=%llu -> %d", (unsigned long long)id, res); break; }
            VkPresentId2KHR pid2 = { VK_STRUCTURE_TYPE_PRESENT_ID_2_KHR, NULL, 1, &id };
            VkPresentInfoKHR pi = { VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, &pid2, 1, &sem, 1, &sc2, &idx, NULL };
            res = p_vkQueuePresentKHR(queue, &pi);
            if (res < 0) { check(0, "MAILBOX present id=%llu -> %d", (unsigned long long)id, res); break; }
            if (id >= 4) {
                VkPresentWait2InfoKHR wi = { VK_STRUCTURE_TYPE_PRESENT_WAIT_2_INFO_KHR, NULL, id - 3, 5000000000ULL };
                res = p_vkWaitForPresent2KHR(dev, sc2, &wi);
                if (res != VK_SUCCESS) { check(0, "MAILBOX wait id=%llu -> %d", (unsigned long long)(id - 3), res); break; }
            }
        }
        VkPresentWait2InfoKHR wi10 = { VK_STRUCTURE_TYPE_PRESENT_WAIT_2_INFO_KHR, NULL, 10, 5000000000ULL };
        res = p_vkWaitForPresent2KHR(dev, sc2, &wi10);
        check(res == VK_SUCCESS, "MAILBOX vkWaitForPresent2KHR(10, 5s) == VK_SUCCESS (got %d)", res);

        /* 4. IMMEDIATE rapid burst + VK_KHR_present_wait2 */
        VkSwapchainKHR sc3 = create_swapchain(
            p_vkCreateSwapchainKHR, dev, surface, sfmt.format, sfmt.colorSpace, extent,
            VK_PRESENT_MODE_IMMEDIATE_KHR,
            VK_SWAPCHAIN_CREATE_PRESENT_ID_2_BIT_KHR | VK_SWAPCHAIN_CREATE_PRESENT_WAIT_2_BIT_KHR,
            sc2);
        p_vkDestroySwapchainKHR(dev, sc2, NULL);
        if (sc3) {
            DWORD t0 = GetTickCount();
            for (uint64_t id = 1; id <= 30; id++) {
                VkSemaphore sem = acq_sems[sem_idx++ & 3u];
                uint32_t idx = 0;
                res = p_vkAcquireNextImageKHR(dev, sc3, 5000000000ULL, sem, VK_NULL_HANDLE, &idx);
                if (res < 0) { check(0, "IMMEDIATE acquire id=%llu -> %d", (unsigned long long)id, res); break; }
                VkPresentId2KHR pid2 = { VK_STRUCTURE_TYPE_PRESENT_ID_2_KHR, NULL, 1, &id };
                VkPresentInfoKHR pi = { VK_STRUCTURE_TYPE_PRESENT_INFO_KHR, &pid2, 1, &sem, 1, &sc3, &idx, NULL };
                res = p_vkQueuePresentKHR(queue, &pi);
                if (res < 0) { check(0, "IMMEDIATE present id=%llu -> %d", (unsigned long long)id, res); break; }
                if (id > 2) {
                    VkPresentWait2InfoKHR wi = { VK_STRUCTURE_TYPE_PRESENT_WAIT_2_INFO_KHR, NULL, id - 2, 5000000000ULL };
                    res = p_vkWaitForPresent2KHR(dev, sc3, &wi);
                    if (res != VK_SUCCESS) { check(0, "IMMEDIATE wait id=%llu -> %d", (unsigned long long)(id - 2), res); break; }
                }
            }
            DWORD dt = GetTickCount() - t0;
            VkPresentWait2InfoKHR wi30 = { VK_STRUCTURE_TYPE_PRESENT_WAIT_2_INFO_KHR, NULL, 30, 5000000000ULL };
            res = p_vkWaitForPresent2KHR(dev, sc3, &wi30);
            check(res == VK_SUCCESS, "IMMEDIATE 30-frame burst + wait2(30) == VK_SUCCESS (burst=%lu ms, res=%d)",
                  (unsigned long)dt, res);
            p_vkDeviceWaitIdle(dev);
            p_vkDestroySwapchainKHR(dev, sc3, NULL);
        }
    }

    log_line("INFO cleanup: device");
    p_vkDeviceWaitIdle(dev);
    for (int i = 0; i < 4; i++)
        p_vkDestroySemaphore(dev, acq_sems[i], NULL);
    p_vkDestroyDevice(dev, NULL);
    log_line("INFO cleanup: surface/window/instance");
    p_vkDestroySurfaceKHR(inst, surface, NULL);
    DestroyWindow(hwnd);
    p_vkDestroyInstance(inst, NULL);

done:
    log_line("RESULT %s (fails=%d)", g_fails == 0 ? "PASS" : "FAIL", g_fails);
    if (g_log) fclose(g_log);
    return g_fails == 0 ? 0 : 1;
}
