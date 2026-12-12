// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

// Clean-room SaltOS SDL3 C-ABI Shim for Android (MC 26.3+ / LWJGL 3.4.x).
// Routes window, OpenGL/EGL, Vulkan, and input calls directly into
// libsaltos_core.so (bridge_lwjgl.rs) and SaltRendererPluginV1.

#define _GNU_SOURCE
#include <dlfcn.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#ifdef __ANDROID__
#include <android/log.h>
#define SALT_LOG(fmt, ...) do { \
    __android_log_print(ANDROID_LOG_INFO, "SaltOS-SDL3", fmt, ##__VA_ARGS__); \
    fprintf(stderr, "[SaltOS-SDL3] " fmt "\n", ##__VA_ARGS__); \
    fflush(stderr); \
} while (0)
#else
#define SALT_LOG(fmt, ...) do { \
    fprintf(stderr, "[SaltOS-SDL3] " fmt "\n", ##__VA_ARGS__); \
    fflush(stderr); \
} while (0)
#endif

#define SALT_EXPORT __attribute__((visibility("default")))

// ---------------------------------------------------------------------------
// Dynamic bindings to libsaltos_core.so (already loaded in :game process)
// ---------------------------------------------------------------------------
typedef int32_t (*fn_salt_glfw_init)(void);
typedef void (*fn_salt_glfw_terminate)(void);
typedef uintptr_t (*fn_salt_glfw_create_window)(int32_t w, int32_t h);
typedef void (*fn_salt_glfw_destroy_window)(uintptr_t win);
typedef int32_t (*fn_salt_glfw_make_context_current)(uintptr_t win);
typedef int32_t (*fn_salt_glfw_swap_buffers)(uintptr_t win);
typedef void (*fn_salt_glfw_swap_interval)(int32_t interval);
typedef void (*fn_salt_glfw_get_framebuffer_size)(uintptr_t win, int32_t *w, int32_t *h);
typedef const void *(*fn_salt_glfw_get_proc_address)(const char *name);
typedef void (*fn_salt_glfw_poll_events)(void);
typedef void *(*fn_salt_acquire_vulkan_native_window)(void);

static fn_salt_glfw_init p_salt_init = NULL;
static fn_salt_glfw_terminate p_salt_terminate = NULL;
static fn_salt_glfw_create_window p_salt_create_window = NULL;
static fn_salt_glfw_destroy_window p_salt_destroy_window = NULL;
static fn_salt_glfw_make_context_current p_salt_make_current = NULL;
static fn_salt_glfw_swap_buffers p_salt_swap_buffers = NULL;
static fn_salt_glfw_swap_interval p_salt_swap_interval = NULL;
static fn_salt_glfw_get_framebuffer_size p_salt_get_fb_size = NULL;
static fn_salt_glfw_get_proc_address p_salt_get_proc = NULL;
static fn_salt_glfw_poll_events p_salt_poll_events = NULL;
static fn_salt_acquire_vulkan_native_window p_salt_acquire_vk_window = NULL;
static bool g_core_resolved = false;

typedef struct SaltosCoreApiTable {
    uint32_t magic;
    uint32_t version;
    fn_salt_glfw_init init;
    fn_salt_glfw_terminate terminate;
    fn_salt_glfw_create_window create_window;
    fn_salt_glfw_destroy_window destroy_window;
    fn_salt_glfw_make_context_current make_current;
    fn_salt_glfw_swap_buffers swap_buffers;
    fn_salt_glfw_swap_interval swap_interval;
    fn_salt_glfw_get_framebuffer_size get_fb_size;
    fn_salt_glfw_get_proc_address get_proc;
    fn_salt_glfw_poll_events poll_events;
    fn_salt_acquire_vulkan_native_window acquire_vk_window;
} SaltosCoreApiTable;

static void resolve_saltos_core(void) {
    if (g_core_resolved) return;
    g_core_resolved = true;

    const char *ptr_env = getenv("SALTOS_CORE_API_PTR");
    if (ptr_env && ptr_env[0] != '\0') {
        uintptr_t addr = (uintptr_t)strtoull(ptr_env, NULL, 16);
        const SaltosCoreApiTable *tbl = (const SaltosCoreApiTable *)addr;
        if (tbl && tbl->magic == 0x53414C54u && tbl->version == 1u) {
            p_salt_init = tbl->init;
            p_salt_terminate = tbl->terminate;
            p_salt_create_window = tbl->create_window;
            p_salt_destroy_window = tbl->destroy_window;
            p_salt_make_current = tbl->make_current;
            p_salt_swap_buffers = tbl->swap_buffers;
            p_salt_swap_interval = tbl->swap_interval;
            p_salt_get_fb_size = tbl->get_fb_size;
            p_salt_get_proc = tbl->get_proc;
            p_salt_poll_events = tbl->poll_events;
            p_salt_acquire_vk_window = tbl->acquire_vk_window;
            SALT_LOG("resolve_saltos_core: bound via SALTOS_CORE_API_PTR=%p", (const void *)tbl);
            return;
        }
    }

    void *core_handle = dlopen("libsaltos_core.so", RTLD_NOW | RTLD_NOLOAD);
    void *lookup = core_handle ? core_handle : RTLD_DEFAULT;
    p_salt_init = (fn_salt_glfw_init)dlsym(lookup, "salt_glfw_init");
    p_salt_terminate = (fn_salt_glfw_terminate)dlsym(lookup, "salt_glfw_terminate");
    p_salt_create_window = (fn_salt_glfw_create_window)dlsym(lookup, "salt_glfw_create_window");
    p_salt_destroy_window = (fn_salt_glfw_destroy_window)dlsym(lookup, "salt_glfw_destroy_window");
    p_salt_make_current = (fn_salt_glfw_make_context_current)dlsym(lookup, "salt_glfw_make_context_current");
    p_salt_swap_buffers = (fn_salt_glfw_swap_buffers)dlsym(lookup, "salt_glfw_swap_buffers");
    p_salt_swap_interval = (fn_salt_glfw_swap_interval)dlsym(lookup, "salt_glfw_swap_interval");
    p_salt_get_fb_size = (fn_salt_glfw_get_framebuffer_size)dlsym(lookup, "salt_glfw_get_framebuffer_size");
    p_salt_get_proc = (fn_salt_glfw_get_proc_address)dlsym(lookup, "salt_glfw_get_proc_address");
    p_salt_poll_events = (fn_salt_glfw_poll_events)dlsym(lookup, "salt_glfw_poll_events");
    p_salt_acquire_vk_window = (fn_salt_acquire_vulkan_native_window)dlsym(lookup, "salt_acquire_vulkan_native_window");
    SALT_LOG("resolve_saltos_core: fallback lookup=%p make_current=%p", core_handle, (void *)(uintptr_t)p_salt_make_current);
}

// ---------------------------------------------------------------------------
// SDL3 types & minimal ABI-compatible structures
// ---------------------------------------------------------------------------
typedef uint32_t SDL_InitFlags;
typedef uint32_t SDL_WindowID;
typedef uint64_t SDL_WindowFlags;
typedef uint32_t SDL_DisplayID;
typedef uint32_t SDL_PropertiesID;
typedef uint32_t SDL_PixelFormat;
typedef uint16_t SDL_Keymod;
typedef uint32_t SDL_MouseButtonFlags;

typedef struct SDL_Rect {
    int x, y, w, h;
} SDL_Rect;

typedef struct SDL_DisplayMode {
    SDL_DisplayID displayID;
    SDL_PixelFormat format;
    int w;
    int h;
    float pixel_density;
    float refresh_rate;
    int refresh_rate_numerator;
    int refresh_rate_denominator;
    void *internal;
} SDL_DisplayMode;

// SDL3 SDL_Event is 128 bytes
typedef union SDL_Event {
    uint32_t type;
    uint8_t padding[128];
} SDL_Event;

typedef struct SDL_Window {
    SDL_WindowID id;
    uintptr_t core_handle;
    int width;
    int height;
    SDL_WindowFlags flags;
    bool relative_mouse;
    bool text_input;
    SDL_PropertiesID props;
} SDL_Window;

typedef struct SDL_GLContextState {
    int dummy;
} SDL_GLContextState;

typedef SDL_GLContextState *SDL_GLContext;

static uint32_t g_init_flags = 0;
static SDL_Window g_main_window = {
    .id = 1,
    .core_handle = 1,
    .width = 1280,
    .height = 720,
    .flags = 0x0000000000000002ULL, // SDL_WINDOW_OPENGL
    .relative_mouse = false,
    .text_input = false,
    .props = 1
};
static SDL_GLContextState g_gl_context = { 1 };
static SDL_GLContext g_current_gl_context = NULL;
static SDL_Window *g_current_gl_window = NULL;
static int g_swap_interval = 1;
static bool g_cursor_visible = true;
static uint8_t g_key_state[512] = { 0 };
static char g_error_buf[256] = "";
static char g_clipboard_buf[4096] = "";
static uint64_t g_start_ns = 0;
static void *g_vulkan_lib = NULL;
static int g_gl_attrs[32] = { 0 };
static SDL_DisplayMode g_display_mode = {
    .displayID = 1,
    .format = 0x16362004u, // SDL_PIXELFORMAT_RGBA8888
    .w = 1280,
    .h = 720,
    .pixel_density = 1.0f,
    .refresh_rate = 60.0f,
    .refresh_rate_numerator = 60,
    .refresh_rate_denominator = 1,
    .internal = NULL
};

// Lightweight properties table (sufficient for SDL_CreateWindowWithProperties)
#define MAX_PROPS 128
typedef struct {
    SDL_PropertiesID id;
    char name[96];
    int kind; // 1=ptr, 2=str, 3=num, 4=float, 5=bool
    void *ptr_val;
    char str_val[128];
    int64_t num_val;
    float float_val;
    bool bool_val;
} SaltPropEntry;

static SaltPropEntry g_props[MAX_PROPS];
static SDL_PropertiesID g_next_prop_id = 2;

static uint64_t monotonic_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ULL + (uint64_t)ts.tv_nsec;
}

static void refresh_surface_dimensions(void) {
    resolve_saltos_core();
    if (p_salt_get_fb_size) {
        int32_t w = 0, h = 0;
        p_salt_get_fb_size(g_main_window.core_handle, &w, &h);
        if (w > 0 && h > 0) {
            g_main_window.width = w;
            g_main_window.height = h;
            g_display_mode.w = w;
            g_display_mode.h = h;
        }
    }
}

// ---------------------------------------------------------------------------
// Memory & Version / Platform / Error / Hints / Logging
// ---------------------------------------------------------------------------
SALT_EXPORT void *SDL_malloc(size_t size) { return malloc(size); }
SALT_EXPORT void *SDL_calloc(size_t nmemb, size_t size) { return calloc(nmemb, size); }
SALT_EXPORT void *SDL_realloc(void *mem, size_t size) { return realloc(mem, size); }
SALT_EXPORT void SDL_free(void *mem) { free(mem); }

SALT_EXPORT const char *SDL_GetPlatform(void) { return "Linux"; }
SALT_EXPORT int SDL_GetVersion(void) { return 3004014; } // 3.4.14
SALT_EXPORT const char *SDL_GetRevision(void) { return "SDL-3.4.14-saltos"; }
SALT_EXPORT const char *SDL_GetError(void) { return g_error_buf; }
SALT_EXPORT bool SDL_ClearError(void) { g_error_buf[0] = '\0'; return true; }
SALT_EXPORT bool SDL_SetError(const char *fmt, ...) {
    if (fmt) {
        strncpy(g_error_buf, fmt, sizeof(g_error_buf) - 1);
        g_error_buf[sizeof(g_error_buf) - 1] = '\0';
    }
    return false;
}

SALT_EXPORT bool SDL_SetAppMetadata(const char *appname, const char *appversion, const char *appidentifier) {
    (void)appname; (void)appversion; (void)appidentifier;
    SALT_LOG("AppMetadata: %s %s (%s)", appname ? appname : "", appversion ? appversion : "", appidentifier ? appidentifier : "");
    return true;
}
SALT_EXPORT bool SDL_SetAppMetadataProperty(const char *name, const char *value) {
    (void)name; (void)value;
    return true;
}
SALT_EXPORT bool SDL_SetHint(const char *name, const char *value) {
    (void)name; (void)value;
    return true;
}
SALT_EXPORT bool SDL_SetHintWithPriority(const char *name, const char *value, int priority) {
    (void)name; (void)value; (void)priority;
    return true;
}
SALT_EXPORT const char *SDL_GetHint(const char *name) {
    (void)name;
    return NULL;
}
SALT_EXPORT bool SDL_GetHintBoolean(const char *name, bool default_value) {
    (void)name;
    return default_value;
}
SALT_EXPORT void SDL_SetLogOutputFunction(void *callback, void *userdata) {
    (void)callback; (void)userdata;
}
SALT_EXPORT void SDL_GetLogOutputFunction(void **callback, void **userdata) {
    if (callback) *callback = NULL;
    if (userdata) *userdata = NULL;
}
SALT_EXPORT void *SDL_GetDefaultLogOutputFunction(void) { return NULL; }
SALT_EXPORT void SDL_SetLogPriorities(int priority) { (void)priority; }
SALT_EXPORT void SDL_SetLogPriority(int category, int priority) { (void)category; (void)priority; }
SALT_EXPORT void SDL_Log(const char *fmt, ...) { (void)fmt; }

// ---------------------------------------------------------------------------
// Init / Quit
// ---------------------------------------------------------------------------
SALT_EXPORT bool SDL_Init(SDL_InitFlags flags) {
    resolve_saltos_core();
    if (g_start_ns == 0) g_start_ns = monotonic_ns();
    if (p_salt_init) p_salt_init();
    g_init_flags |= flags;
    refresh_surface_dimensions();
    SALT_LOG("SDL_Init(0x%x) -> %dx%d", flags, g_main_window.width, g_main_window.height);
    return true;
}
SALT_EXPORT bool SDL_InitSubSystem(SDL_InitFlags flags) { return SDL_Init(flags); }
SALT_EXPORT void SDL_QuitSubSystem(SDL_InitFlags flags) { g_init_flags &= ~flags; }
SALT_EXPORT SDL_InitFlags SDL_WasInit(SDL_InitFlags flags) {
    return flags ? (g_init_flags & flags) : g_init_flags;
}
SALT_EXPORT void SDL_Quit(void) {
    g_init_flags = 0;
    if (p_salt_terminate) p_salt_terminate();
}

// ---------------------------------------------------------------------------
// Properties
// ---------------------------------------------------------------------------
static SaltPropEntry *find_or_alloc_prop(SDL_PropertiesID id, const char *name, bool create) {
    if (!name) return NULL;
    for (int i = 0; i < MAX_PROPS; ++i) {
        if (g_props[i].id == id && strcmp(g_props[i].name, name) == 0) {
            return &g_props[i];
        }
    }
    if (!create) return NULL;
    for (int i = 0; i < MAX_PROPS; ++i) {
        if (g_props[i].id == 0) {
            g_props[i].id = id;
            strncpy(g_props[i].name, name, sizeof(g_props[i].name) - 1);
            g_props[i].name[sizeof(g_props[i].name) - 1] = '\0';
            return &g_props[i];
        }
    }
    return NULL;
}

SALT_EXPORT SDL_PropertiesID SDL_CreateProperties(void) { return g_next_prop_id++; }
SALT_EXPORT void SDL_DestroyProperties(SDL_PropertiesID props) {
    for (int i = 0; i < MAX_PROPS; ++i) {
        if (g_props[i].id == props) memset(&g_props[i], 0, sizeof(g_props[i]));
    }
}
SALT_EXPORT bool SDL_HasProperty(SDL_PropertiesID props, const char *name) {
    return find_or_alloc_prop(props, name, false) != NULL;
}
SALT_EXPORT bool SDL_SetPointerProperty(SDL_PropertiesID props, const char *name, void *value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, true);
    if (!e) return false;
    e->kind = 1; e->ptr_val = value;
    return true;
}
SALT_EXPORT void *SDL_GetPointerProperty(SDL_PropertiesID props, const char *name, void *default_value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, false);
    return (e && e->kind == 1) ? e->ptr_val : default_value;
}
SALT_EXPORT bool SDL_SetStringProperty(SDL_PropertiesID props, const char *name, const char *value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, true);
    if (!e) return false;
    e->kind = 2;
    if (value) {
        strncpy(e->str_val, value, sizeof(e->str_val) - 1);
        e->str_val[sizeof(e->str_val) - 1] = '\0';
    } else {
        e->str_val[0] = '\0';
    }
    return true;
}
SALT_EXPORT const char *SDL_GetStringProperty(SDL_PropertiesID props, const char *name, const char *default_value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, false);
    return (e && e->kind == 2) ? e->str_val : default_value;
}
SALT_EXPORT bool SDL_SetNumberProperty(SDL_PropertiesID props, const char *name, int64_t value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, true);
    if (!e) return false;
    e->kind = 3; e->num_val = value;
    return true;
}
SALT_EXPORT int64_t SDL_GetNumberProperty(SDL_PropertiesID props, const char *name, int64_t default_value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, false);
    return (e && e->kind == 3) ? e->num_val : default_value;
}
SALT_EXPORT bool SDL_SetFloatProperty(SDL_PropertiesID props, const char *name, float value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, true);
    if (!e) return false;
    e->kind = 4; e->float_val = value;
    return true;
}
SALT_EXPORT float SDL_GetFloatProperty(SDL_PropertiesID props, const char *name, float default_value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, false);
    return (e && e->kind == 4) ? e->float_val : default_value;
}
SALT_EXPORT bool SDL_SetBooleanProperty(SDL_PropertiesID props, const char *name, bool value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, true);
    if (!e) return false;
    e->kind = 5; e->bool_val = value;
    return true;
}
SALT_EXPORT bool SDL_GetBooleanProperty(SDL_PropertiesID props, const char *name, bool default_value) {
    SaltPropEntry *e = find_or_alloc_prop(props, name, false);
    return (e && e->kind == 5) ? e->bool_val : default_value;
}

// ---------------------------------------------------------------------------
// Video & Displays
// ---------------------------------------------------------------------------
SALT_EXPORT const char *SDL_GetCurrentVideoDriver(void) { return "saltos"; }
SALT_EXPORT int SDL_GetNumVideoDrivers(void) { return 1; }
SALT_EXPORT const char *SDL_GetVideoDriver(int index) { return index == 0 ? "saltos" : NULL; }

SALT_EXPORT SDL_DisplayID *SDL_GetDisplays(int *count) {
    SDL_DisplayID *arr = (SDL_DisplayID *)malloc(2 * sizeof(SDL_DisplayID));
    if (arr) { arr[0] = 1; arr[1] = 0; }
    if (count) *count = 1;
    return arr;
}
SALT_EXPORT SDL_DisplayID SDL_GetPrimaryDisplay(void) { return 1; }
SALT_EXPORT const char *SDL_GetDisplayName(SDL_DisplayID displayID) {
    (void)displayID;
    return "SaltOS Display";
}
SALT_EXPORT bool SDL_GetDisplayBounds(SDL_DisplayID displayID, SDL_Rect *rect) {
    (void)displayID;
    refresh_surface_dimensions();
    if (rect) { rect->x = 0; rect->y = 0; rect->w = g_display_mode.w; rect->h = g_display_mode.h; }
    return true;
}
SALT_EXPORT bool SDL_GetDisplayUsableBounds(SDL_DisplayID displayID, SDL_Rect *rect) {
    return SDL_GetDisplayBounds(displayID, rect);
}
SALT_EXPORT const SDL_DisplayMode *SDL_GetDesktopDisplayMode(SDL_DisplayID displayID) {
    (void)displayID;
    refresh_surface_dimensions();
    return &g_display_mode;
}
SALT_EXPORT const SDL_DisplayMode *SDL_GetCurrentDisplayMode(SDL_DisplayID displayID) {
    return SDL_GetDesktopDisplayMode(displayID);
}
SALT_EXPORT SDL_DisplayMode **SDL_GetFullscreenDisplayModes(SDL_DisplayID displayID, int *count) {
    (void)displayID;
    refresh_surface_dimensions();
    SDL_DisplayMode **arr = (SDL_DisplayMode **)malloc(2 * sizeof(SDL_DisplayMode *));
    if (arr) { arr[0] = &g_display_mode; arr[1] = NULL; }
    if (count) *count = 1;
    return arr;
}
SALT_EXPORT float SDL_GetDisplayContentScale(SDL_DisplayID displayID) {
    (void)displayID;
    return 1.0f;
}

// ---------------------------------------------------------------------------
// Window Management
// ---------------------------------------------------------------------------
SALT_EXPORT SDL_Window *SDL_CreateWindow(const char *title, int w, int h, SDL_WindowFlags flags) {
    (void)title;
    resolve_saltos_core();
    if (p_salt_create_window) {
        g_main_window.core_handle = p_salt_create_window(w > 0 ? w : 1280, h > 0 ? h : 720);
    }
    refresh_surface_dimensions();
    if (g_main_window.width <= 0) g_main_window.width = w > 0 ? w : 1280;
    if (g_main_window.height <= 0) g_main_window.height = h > 0 ? h : 720;
    g_main_window.flags = flags;
    SALT_LOG("SDL_CreateWindow(%dx%d, 0x%llx) -> %dx%d", w, h, (unsigned long long)flags, g_main_window.width, g_main_window.height);
    return &g_main_window;
}

SALT_EXPORT SDL_Window *SDL_CreateWindowWithProperties(SDL_PropertiesID props) {
    int w = (int)SDL_GetNumberProperty(props, "SDL.window.create.width", 1280);
    int h = (int)SDL_GetNumberProperty(props, "SDL.window.create.height", 720);
    const char *title = SDL_GetStringProperty(props, "SDL.window.create.title", "Minecraft");
    SDL_WindowFlags flags = (SDL_WindowFlags)SDL_GetNumberProperty(props, "SDL.window.create.flags", 0);
    if (SDL_GetBooleanProperty(props, "SDL.window.create.opengl", false)) {
        flags |= 0x0000000000000002ULL; // SDL_WINDOW_OPENGL
    }
    if (SDL_GetBooleanProperty(props, "SDL.window.create.vulkan", false)) {
        flags |= 0x0000000010000000ULL; // SDL_WINDOW_VULKAN
    }
    if (SDL_GetBooleanProperty(props, "SDL.window.create.fullscreen", false)) {
        flags |= 0x0000000000000001ULL; // SDL_WINDOW_FULLSCREEN
    }
    return SDL_CreateWindow(title, w, h, flags);
}

SALT_EXPORT void SDL_DestroyWindow(SDL_Window *window) {
    if (window && p_salt_destroy_window) {
        p_salt_destroy_window(window->core_handle);
    }
}
SALT_EXPORT SDL_WindowID SDL_GetWindowID(SDL_Window *window) { return window ? window->id : 0; }
SALT_EXPORT SDL_WindowFlags SDL_GetWindowFlags(SDL_Window *window) { return window ? window->flags : 0; }
SALT_EXPORT SDL_PropertiesID SDL_GetWindowProperties(SDL_Window *window) { return window ? window->props : 0; }
SALT_EXPORT SDL_DisplayID SDL_GetDisplayForWindow(SDL_Window *window) { (void)window; return 1; }
SALT_EXPORT bool SDL_GetWindowSize(SDL_Window *window, int *w, int *h) {
    refresh_surface_dimensions();
    if (w) *w = window ? window->width : g_main_window.width;
    if (h) *h = window ? window->height : g_main_window.height;
    return true;
}
SALT_EXPORT bool SDL_GetWindowSizeInPixels(SDL_Window *window, int *w, int *h) {
    return SDL_GetWindowSize(window, w, h);
}
SALT_EXPORT float SDL_GetWindowPixelDensity(SDL_Window *window) { (void)window; return 1.0f; }
SALT_EXPORT float SDL_GetWindowDisplayScale(SDL_Window *window) { (void)window; return 1.0f; }
SALT_EXPORT bool SDL_SetWindowTitle(SDL_Window *window, const char *title) { (void)window; (void)title; return true; }
SALT_EXPORT bool SDL_SetWindowSize(SDL_Window *window, int w, int h) { (void)window; (void)w; (void)h; return true; }
SALT_EXPORT bool SDL_SetWindowPosition(SDL_Window *window, int x, int y) { (void)window; (void)x; (void)y; return true; }
SALT_EXPORT bool SDL_GetWindowPosition(SDL_Window *window, int *x, int *y) {
    (void)window;
    if (x) *x = 0;
    if (y) *y = 0;
    return true;
}
SALT_EXPORT bool SDL_SetWindowFullscreen(SDL_Window *window, bool fullscreen) { (void)window; (void)fullscreen; return true; }
SALT_EXPORT bool SDL_SetWindowFullscreenMode(SDL_Window *window, const SDL_DisplayMode *mode) { (void)window; (void)mode; return true; }
SALT_EXPORT bool SDL_SetWindowResizable(SDL_Window *window, bool resizable) { (void)window; (void)resizable; return true; }
SALT_EXPORT bool SDL_SetWindowBordered(SDL_Window *window, bool bordered) { (void)window; (void)bordered; return true; }
SALT_EXPORT bool SDL_SetWindowIcon(SDL_Window *window, void *icon) { (void)window; (void)icon; return true; }
SALT_EXPORT bool SDL_ShowWindow(SDL_Window *window) { (void)window; return true; }
SALT_EXPORT bool SDL_HideWindow(SDL_Window *window) { (void)window; return true; }
SALT_EXPORT bool SDL_RaiseWindow(SDL_Window *window) { (void)window; return true; }
SALT_EXPORT bool SDL_SyncWindow(SDL_Window *window) { (void)window; return true; }

// ---------------------------------------------------------------------------
// OpenGL / EGL Bridge -> SaltRendererPluginV1 via libsaltos_core.so
// ---------------------------------------------------------------------------
SALT_EXPORT bool SDL_GL_LoadLibrary(const char *path) { (void)path; return true; }
SALT_EXPORT void SDL_GL_UnloadLibrary(void) {}
SALT_EXPORT bool SDL_GL_SetAttribute(int attr, int value) {
    if (attr >= 0 && attr < 32) g_gl_attrs[attr] = value;
    return true;
}
SALT_EXPORT bool SDL_GL_GetAttribute(int attr, int *value) {
    if (value && attr >= 0 && attr < 32) *value = g_gl_attrs[attr];
    return true;
}
SALT_EXPORT void SDL_GL_ResetAttributes(void) { memset(g_gl_attrs, 0, sizeof(g_gl_attrs)); }

static void *g_gles_fallback_lib = NULL;
static void *g_egl_fallback_lib = NULL;
static bool g_logged_first_swap = false;

SALT_EXPORT void *SDL_GL_GetProcAddress(const char *proc);

SALT_EXPORT SDL_GLContext SDL_GL_CreateContext(SDL_Window *window) {
    resolve_saltos_core();
    uintptr_t handle = window ? window->core_handle : g_main_window.core_handle;
    int32_t rc = p_salt_make_current ? p_salt_make_current(handle) : 0;
    typedef const unsigned char *(*fn_glGetString)(uint32_t);
    fn_glGetString p_glGetString = (fn_glGetString)SDL_GL_GetProcAddress("glGetString");
    const char *gl_ver = (rc != 0 && p_glGetString) ? (const char *)p_glGetString(0x1F02u) : NULL;
    SALT_LOG("SDL_GL_CreateContext(handle=%lu) core_bound=%d make_current rc=%d glVersion=%s",
             (unsigned long)handle, p_salt_make_current ? 1 : 0, rc, gl_ver ? gl_ver : "<null>");
    if (rc == 0) {
        SDL_SetError("SaltOS: salt_glfw_make_context_current failed during SDL_GL_CreateContext");
        return NULL;
    }
    g_current_gl_context = &g_gl_context;
    g_current_gl_window = window ? window : &g_main_window;
    return &g_gl_context;
}
SALT_EXPORT bool SDL_GL_DestroyContext(SDL_GLContext context) {
    if (g_current_gl_context == context) g_current_gl_context = NULL;
    return true;
}
SALT_EXPORT bool SDL_GL_MakeCurrent(SDL_Window *window, SDL_GLContext context) {
    resolve_saltos_core();
    g_current_gl_window = window;
    g_current_gl_context = context;
    if (p_salt_make_current) {
        uintptr_t handle = (window && context) ? window->core_handle : 0;
        int32_t rc = p_salt_make_current(handle);
        if (rc == 0) {
            SALT_LOG("SDL_GL_MakeCurrent(handle=%lu) FAILED", (unsigned long)handle);
            SDL_SetError("SaltOS: salt_glfw_make_context_current failed");
            return false;
        }
        return true;
    }
    return true;
}
SALT_EXPORT SDL_GLContext SDL_GL_GetCurrentContext(void) { return g_current_gl_context; }
SALT_EXPORT SDL_Window *SDL_GL_GetCurrentWindow(void) { return g_current_gl_window; }
SALT_EXPORT bool SDL_GL_SetSwapInterval(int interval) {
    resolve_saltos_core();
    g_swap_interval = interval;
    if (p_salt_swap_interval) p_salt_swap_interval(interval);
    return true;
}
SALT_EXPORT bool SDL_GL_GetSwapInterval(int *interval) {
    if (interval) *interval = g_swap_interval;
    return true;
}
SALT_EXPORT bool SDL_GL_SwapWindow(SDL_Window *window) {
    resolve_saltos_core();
    if (!g_logged_first_swap) {
        g_logged_first_swap = true;
        SALT_LOG("SDL_GL_SwapWindow: first frame swap");
    }
    if (p_salt_swap_buffers) {
        return p_salt_swap_buffers(window ? window->core_handle : g_main_window.core_handle) != 0;
    }
    return true;
}
SALT_EXPORT void *SDL_GL_GetProcAddress(const char *proc) {
    if (!proc) return NULL;
    resolve_saltos_core();
    if (p_salt_get_proc) {
        const void *addr = p_salt_get_proc(proc);
        if (addr) return (void *)addr;
    }
    void *sym = dlsym(RTLD_DEFAULT, proc);
    if (sym) return sym;
    if (!g_gles_fallback_lib) {
        g_gles_fallback_lib = dlopen("libGLESv3.so", RTLD_LAZY | RTLD_LOCAL);
    }
    if (g_gles_fallback_lib) {
        sym = dlsym(g_gles_fallback_lib, proc);
        if (sym) return sym;
    }
    if (!g_egl_fallback_lib) {
        g_egl_fallback_lib = dlopen("libEGL.so", RTLD_LAZY | RTLD_LOCAL);
    }
    if (g_egl_fallback_lib) {
        sym = dlsym(g_egl_fallback_lib, proc);
        if (sym) return sym;
    }
    return NULL;
}
// LWJGL org.lwjgl.opengl.GL.create() lookup entrypoints when
// -Dorg.lwjgl.opengl.libname=libSDL3.so is configured on Android.
SALT_EXPORT void *glXGetProcAddress(const char *proc) {
    return SDL_GL_GetProcAddress(proc);
}
SALT_EXPORT void *glXGetProcAddressARB(const char *proc) {
    return SDL_GL_GetProcAddress(proc);
}
SALT_EXPORT bool SDL_GL_ExtensionSupported(const char *extension) {
    (void)extension;
    return false;
}

// ---------------------------------------------------------------------------
// Vulkan Bridge (routes to Android /system/lib64/libvulkan.so)
// ---------------------------------------------------------------------------
SALT_EXPORT bool SDL_Vulkan_LoadLibrary(const char *path) {
    if (!g_vulkan_lib) {
        g_vulkan_lib = dlopen(path ? path : "libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    }
    return g_vulkan_lib != NULL;
}
SALT_EXPORT void SDL_Vulkan_UnloadLibrary(void) {
    if (g_vulkan_lib) {
        dlclose(g_vulkan_lib);
        g_vulkan_lib = NULL;
    }
}
SALT_EXPORT void *SDL_Vulkan_GetVkGetInstanceProcAddr(void) {
    if (!g_vulkan_lib) SDL_Vulkan_LoadLibrary(NULL);
    return g_vulkan_lib ? dlsym(g_vulkan_lib, "vkGetInstanceProcAddr") : NULL;
}
SALT_EXPORT const char *const *SDL_Vulkan_GetInstanceExtensions(uint32_t *count) {
    static const char *const kExts[] = { "VK_KHR_surface", "VK_KHR_android_surface" };
    if (count) *count = 2;
    return kExts;
}
typedef struct SaltVkAndroidSurfaceCreateInfoKHR {
    int32_t sType;
    const void *pNext;
    uint32_t flags;
    void *window;
} SaltVkAndroidSurfaceCreateInfoKHR;

typedef void *(*PFN_salt_vkGetInstanceProcAddr)(void *instance, const char *pName);
typedef int32_t (*PFN_salt_vkCreateAndroidSurfaceKHR)(
    void *instance,
    const SaltVkAndroidSurfaceCreateInfoKHR *pCreateInfo,
    const void *pAllocator,
    uint64_t *pSurface
);
typedef void (*PFN_salt_vkDestroySurfaceKHR)(
    void *instance,
    uint64_t surface,
    const void *pAllocator
);

SALT_EXPORT bool SDL_Vulkan_CreateSurface(SDL_Window *window, void *instance, const void *allocator, void *surface) {
    (void)window;
    if (!instance || !surface) {
        SDL_SetError("SaltOS: invalid instance or surface pointer in SDL_Vulkan_CreateSurface");
        return false;
    }
    resolve_saltos_core();
    void *native_win = p_salt_acquire_vk_window ? p_salt_acquire_vk_window() : NULL;
    if (!native_win) {
        SALT_LOG("SDL_Vulkan_CreateSurface: no ANativeWindow attached");
        SDL_SetError("SaltOS: no ANativeWindow attached for Vulkan surface");
        return false;
    }
    PFN_salt_vkGetInstanceProcAddr get_proc =
        (PFN_salt_vkGetInstanceProcAddr)SDL_Vulkan_GetVkGetInstanceProcAddr();
    if (!get_proc) {
        SALT_LOG("SDL_Vulkan_CreateSurface: vkGetInstanceProcAddr unavailable");
        SDL_SetError("SaltOS: vkGetInstanceProcAddr unavailable");
        return false;
    }
    PFN_salt_vkCreateAndroidSurfaceKHR create_fn =
        (PFN_salt_vkCreateAndroidSurfaceKHR)get_proc(instance, "vkCreateAndroidSurfaceKHR");
    if (!create_fn) {
        SALT_LOG("SDL_Vulkan_CreateSurface: vkCreateAndroidSurfaceKHR not found");
        SDL_SetError("SaltOS: vkCreateAndroidSurfaceKHR not found");
        return false;
    }
    SaltVkAndroidSurfaceCreateInfoKHR info;
    info.sType = 1000008000; // VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR
    info.pNext = NULL;
    info.flags = 0;
    info.window = native_win;
    uint64_t vk_surface = 0;
    int32_t res = create_fn(instance, &info, allocator, &vk_surface);
    SALT_LOG("SDL_Vulkan_CreateSurface(win=%p) -> vkResult=%d surface=0x%llx",
             native_win, res, (unsigned long long)vk_surface);
    if (res != 0 || vk_surface == 0) {
        SDL_SetError("SaltOS: vkCreateAndroidSurfaceKHR failed");
        return false;
    }
    *(uint64_t *)surface = vk_surface;
    return true;
}

SALT_EXPORT void SDL_Vulkan_DestroySurface(void *instance, uint64_t surface, const void *allocator) {
    if (!instance || surface == 0) return;
    PFN_salt_vkGetInstanceProcAddr get_proc =
        (PFN_salt_vkGetInstanceProcAddr)SDL_Vulkan_GetVkGetInstanceProcAddr();
    if (!get_proc) return;
    PFN_salt_vkDestroySurfaceKHR destroy_fn =
        (PFN_salt_vkDestroySurfaceKHR)get_proc(instance, "vkDestroySurfaceKHR");
    if (destroy_fn) {
        destroy_fn(instance, surface, allocator);
    }
}

SALT_EXPORT bool SDL_Vulkan_GetPresentationSupport(void *instance, void *physicalDevice, uint32_t queueFamilyIndex) {
    (void)instance; (void)physicalDevice; (void)queueFamilyIndex;
    return true;
}

// ---------------------------------------------------------------------------
// Events, Input, Cursor, Clipboard & Timers
// ---------------------------------------------------------------------------
SALT_EXPORT void SDL_PumpEvents(void) {
    resolve_saltos_core();
    if (p_salt_poll_events) p_salt_poll_events();
}
SALT_EXPORT bool SDL_PollEvent(SDL_Event *event) {
    (void)event;
    SDL_PumpEvents();
    return false;
}
SALT_EXPORT int SDL_PeepEvents(SDL_Event *events, int numevents, int action, uint32_t minType, uint32_t maxType) {
    (void)events; (void)numevents; (void)action; (void)minType; (void)maxType;
    return 0;
}
SALT_EXPORT bool SDL_WaitEvent(SDL_Event *event) { return SDL_PollEvent(event); }
SALT_EXPORT bool SDL_WaitEventTimeout(SDL_Event *event, int32_t timeoutMS) {
    (void)timeoutMS;
    return SDL_PollEvent(event);
}
SALT_EXPORT bool SDL_PushEvent(SDL_Event *event) { (void)event; return true; }
SALT_EXPORT bool SDL_AddEventWatch(void *filter, void *userdata) { (void)filter; (void)userdata; return true; }
SALT_EXPORT void SDL_RemoveEventWatch(void *filter, void *userdata) { (void)filter; (void)userdata; }

SALT_EXPORT SDL_Keymod SDL_GetModState(void) { return 0; }
SALT_EXPORT const bool *SDL_GetKeyboardState(int *numkeys) {
    if (numkeys) *numkeys = 512;
    return (const bool *)g_key_state;
}
SALT_EXPORT SDL_MouseButtonFlags SDL_GetMouseState(float *x, float *y) {
    if (x) *x = 0.0f;
    if (y) *y = 0.0f;
    return 0;
}
SALT_EXPORT SDL_MouseButtonFlags SDL_GetGlobalMouseState(float *x, float *y) { return SDL_GetMouseState(x, y); }
SALT_EXPORT SDL_MouseButtonFlags SDL_GetRelativeMouseState(float *x, float *y) { return SDL_GetMouseState(x, y); }
SALT_EXPORT bool SDL_SetWindowRelativeMouseMode(SDL_Window *window, bool enabled) {
    if (window) window->relative_mouse = enabled;
    return true;
}
SALT_EXPORT bool SDL_GetWindowRelativeMouseMode(SDL_Window *window) {
    return window ? window->relative_mouse : false;
}
SALT_EXPORT void SDL_WarpMouseInWindow(SDL_Window *window, float x, float y) { (void)window; (void)x; (void)y; }
SALT_EXPORT bool SDL_ShowCursor(void) { g_cursor_visible = true; return true; }
SALT_EXPORT bool SDL_HideCursor(void) { g_cursor_visible = false; return true; }
SALT_EXPORT bool SDL_CursorVisible(void) { return g_cursor_visible; }
SALT_EXPORT void *SDL_CreateSystemCursor(int id) { (void)id; static int c = 1; return &c; }
SALT_EXPORT bool SDL_SetCursor(void *cursor) { (void)cursor; return true; }
SALT_EXPORT void SDL_DestroyCursor(void *cursor) { (void)cursor; }
SALT_EXPORT bool SDL_StartTextInput(SDL_Window *window) { if (window) window->text_input = true; return true; }
SALT_EXPORT bool SDL_StopTextInput(SDL_Window *window) { if (window) window->text_input = false; return true; }
SALT_EXPORT bool SDL_TextInputActive(SDL_Window *window) { return window ? window->text_input : false; }

SALT_EXPORT char *SDL_GetClipboardText(void) { return strdup(g_clipboard_buf); }
SALT_EXPORT bool SDL_SetClipboardText(const char *text) {
    if (text) {
        strncpy(g_clipboard_buf, text, sizeof(g_clipboard_buf) - 1);
        g_clipboard_buf[sizeof(g_clipboard_buf) - 1] = '\0';
    } else {
        g_clipboard_buf[0] = '\0';
    }
    return true;
}
SALT_EXPORT bool SDL_HasClipboardText(void) { return g_clipboard_buf[0] != '\0'; }

SALT_EXPORT uint64_t SDL_GetTicksNS(void) {
    if (g_start_ns == 0) g_start_ns = monotonic_ns();
    return monotonic_ns() - g_start_ns;
}
SALT_EXPORT uint64_t SDL_GetTicks(void) { return SDL_GetTicksNS() / 1000000ULL; }
SALT_EXPORT uint64_t SDL_GetPerformanceCounter(void) { return monotonic_ns(); }
SALT_EXPORT uint64_t SDL_GetPerformanceFrequency(void) { return 1000000000ULL; }
SALT_EXPORT void SDL_Delay(uint32_t ms) {
    struct timespec ts = { (time_t)(ms / 1000), (long)((ms % 1000) * 1000000L) };
    nanosleep(&ts, NULL);
}
SALT_EXPORT int SDL_GetPowerInfo(int *seconds, int *percent) {
    if (seconds) *seconds = -1;
    if (percent) *percent = 100;
    return 0; // SDL_POWERSTATE_UNKNOWN
}

// ---------------------------------------------------------------------------
// Additional SDL3 Window, Surface, Keyboard & Gamepad Compatibility Stubs
// ---------------------------------------------------------------------------
SALT_EXPORT const SDL_DisplayMode *SDL_GetWindowFullscreenMode(SDL_Window *window) {
    (void)window;
    refresh_surface_dimensions();
    return &g_display_mode;
}
SALT_EXPORT bool SDL_RestoreWindow(SDL_Window *window) { (void)window; return true; }
SALT_EXPORT bool SDL_MaximizeWindow(SDL_Window *window) { (void)window; return true; }
SALT_EXPORT bool SDL_MinimizeWindow(SDL_Window *window) { (void)window; return true; }
SALT_EXPORT bool SDL_SetWindowMinimumSize(SDL_Window *window, int min_w, int min_h) {
    (void)window; (void)min_w; (void)min_h; return true;
}
SALT_EXPORT bool SDL_SetWindowMaximumSize(SDL_Window *window, int max_w, int max_h) {
    (void)window; (void)max_w; (void)max_h; return true;
}
SALT_EXPORT bool SDL_GetWindowBordersSize(SDL_Window *window, int *top, int *left, int *bottom, int *right) {
    (void)window;
    if (top) *top = 0;
    if (left) *left = 0;
    if (bottom) *bottom = 0;
    if (right) *right = 0;
    return true;
}

typedef struct SDL_SurfaceStub {
    uint32_t flags;
    SDL_PixelFormat format;
    int w;
    int h;
    int pitch;
    void *pixels;
} SDL_SurfaceStub;

SALT_EXPORT void *SDL_CreateSurface(int width, int height, SDL_PixelFormat format) {
    SDL_SurfaceStub *s = (SDL_SurfaceStub *)calloc(1, sizeof(SDL_SurfaceStub));
    if (s) { s->w = width; s->h = height; s->format = format; s->pitch = width * 4; }
    return s;
}
SALT_EXPORT void *SDL_CreateSurfaceFrom(int width, int height, SDL_PixelFormat format, void *pixels, int pitch) {
    SDL_SurfaceStub *s = (SDL_SurfaceStub *)calloc(1, sizeof(SDL_SurfaceStub));
    if (s) { s->w = width; s->h = height; s->format = format; s->pixels = pixels; s->pitch = pitch; }
    return s;
}
SALT_EXPORT void SDL_DestroySurface(void *surface) { free(surface); }

SALT_EXPORT const char *SDL_GetKeyName(uint32_t key) {
    (void)key;
    return "";
}
SALT_EXPORT const char *SDL_GetScancodeName(int scancode) {
    (void)scancode;
    return "";
}
SALT_EXPORT uint32_t SDL_GetKeyFromScancode(int scancode, SDL_Keymod modstate, bool key_event) {
    (void)modstate; (void)key_event;
    return (uint32_t)scancode;
}
SALT_EXPORT int SDL_GetScancodeFromKey(uint32_t key, SDL_Keymod *modstate) {
    if (modstate) *modstate = 0;
    return (int)key;
}

SALT_EXPORT bool SDL_HasGamepad(void) { return false; }
SALT_EXPORT uint32_t *SDL_GetGamepads(int *count) {
    uint32_t *arr = (uint32_t *)calloc(1, sizeof(uint32_t));
    if (count) *count = 0;
    return arr;
}
SALT_EXPORT const char *SDL_GetGamepadName(void *gamepad) { (void)gamepad; return NULL; }

// ---------------------------------------------------------------------------
// High-Priority Runtime SDL3 Helpers (required by MC 26.4 / LWJGL 3.4.3)
// ---------------------------------------------------------------------------
static int g_dummy_cursor = 1;

SALT_EXPORT int SDL_GetLogPriority(int category) { (void)category; return 3; } // SDL_LOG_PRIORITY_INFO
SALT_EXPORT void SDL_ResetLogPriorities(void) {}
SALT_EXPORT bool SDL_SetLogPriorityPrefix(int priority, const char *prefix) { (void)priority; (void)prefix; return true; }
SALT_EXPORT bool SDL_IsMainThread(void) { return true; }
SALT_EXPORT SDL_PropertiesID SDL_GetGlobalProperties(void) { return 1; }
SALT_EXPORT SDL_PropertiesID SDL_GetDisplayProperties(SDL_DisplayID displayID) { (void)displayID; return 1; }
SALT_EXPORT SDL_Window *SDL_GetKeyboardFocus(void) { return &g_main_window; }
SALT_EXPORT SDL_Window *SDL_GetMouseFocus(void) { return &g_main_window; }
SALT_EXPORT SDL_Window *SDL_GetWindowFromID(SDL_WindowID id) { (void)id; return &g_main_window; }
SALT_EXPORT SDL_Window *SDL_GetWindowFromEvent(const SDL_Event *event) { (void)event; return &g_main_window; }
SALT_EXPORT const char *SDL_GetWindowTitle(SDL_Window *window) { (void)window; return "Minecraft"; }
SALT_EXPORT SDL_PixelFormat SDL_GetWindowPixelFormat(SDL_Window *window) { (void)window; return 0x16362004u; }
SALT_EXPORT float SDL_GetWindowOpacity(SDL_Window *window) { (void)window; return 1.0f; }
SALT_EXPORT bool SDL_GetWindowSafeArea(SDL_Window *window, SDL_Rect *rect) {
    (void)window;
    refresh_surface_dimensions();
    if (rect) { rect->x = 0; rect->y = 0; rect->w = g_main_window.width; rect->h = g_main_window.height; }
    return true;
}
SALT_EXPORT bool SDL_GetClosestFullscreenDisplayMode(SDL_DisplayID displayID, int w, int h, float refresh_rate, bool include_high_density_modes, SDL_DisplayMode *closest) {
    (void)displayID; (void)w; (void)h; (void)refresh_rate; (void)include_high_density_modes;
    refresh_surface_dimensions();
    if (closest) *closest = g_display_mode;
    return true;
}
SALT_EXPORT SDL_DisplayID SDL_GetDisplayForPoint(const void *point) { (void)point; return 1; }
SALT_EXPORT SDL_DisplayID SDL_GetDisplayForRect(const SDL_Rect *rect) { (void)rect; return 1; }
SALT_EXPORT SDL_Window **SDL_GetWindows(int *count) {
    SDL_Window **arr = (SDL_Window **)malloc(2 * sizeof(SDL_Window *));
    if (arr) { arr[0] = &g_main_window; arr[1] = NULL; }
    if (count) *count = 1;
    return arr;
}
SALT_EXPORT bool SDL_GetWindowMinimumSize(SDL_Window *window, int *w, int *h) {
    (void)window;
    if (w) *w = 1;
    if (h) *h = 1;
    return true;
}
SALT_EXPORT bool SDL_GetWindowMaximumSize(SDL_Window *window, int *w, int *h) {
    (void)window;
    if (w) *w = 8192;
    if (h) *h = 8192;
    return true;
}
SALT_EXPORT void *SDL_GetDefaultCursor(void) { return &g_dummy_cursor; }
SALT_EXPORT void *SDL_GetCursor(void) { return &g_dummy_cursor; }
SALT_EXPORT void *SDL_CreateCursor(const void *data, const void *mask, int w, int h, int hot_x, int hot_y) {
    (void)data; (void)mask; (void)w; (void)h; (void)hot_x; (void)hot_y;
    return &g_dummy_cursor;
}
SALT_EXPORT void *SDL_CreateColorCursor(void *surface, int hot_x, int hot_y) {
    (void)surface; (void)hot_x; (void)hot_y;
    return &g_dummy_cursor;
}
SALT_EXPORT void *SDL_CreateAnimatedCursor(void *frames, int frame_count, int hot_x, int hot_y) {
    (void)frames; (void)frame_count; (void)hot_x; (void)hot_y;
    return &g_dummy_cursor;
}
SALT_EXPORT void *SDL_EGL_GetProcAddress(const char *proc) { return SDL_GL_GetProcAddress(proc); }
SALT_EXPORT bool SDL_HasKeyboard(void) { return true; }
SALT_EXPORT bool SDL_HasMouse(void) { return true; }
SALT_EXPORT bool SDL_EventEnabled(uint32_t type) { (void)type; return true; }
SALT_EXPORT bool SDL_SetWindowMouseGrab(SDL_Window *window, bool grabbed) { (void)window; (void)grabbed; return true; }
SALT_EXPORT bool SDL_SetWindowKeyboardGrab(SDL_Window *window, bool grabbed) { (void)window; (void)grabbed; return true; }
SALT_EXPORT bool SDL_CaptureMouse(bool enabled) { (void)enabled; return true; }
SALT_EXPORT void SDL_DelayNS(uint64_t ns) {
    struct timespec ts = { (time_t)(ns / 1000000000ULL), (long)(ns % 1000000000ULL) };
    nanosleep(&ts, NULL);
}
SALT_EXPORT void SDL_DelayPrecise(uint64_t ns) { SDL_DelayNS(ns); }
SALT_EXPORT uint32_t *SDL_GetKeyboards(int *count) {
    uint32_t *arr = (uint32_t *)malloc(2 * sizeof(uint32_t));
    if (arr) { arr[0] = 1; arr[1] = 0; }
    if (count) *count = 1;
    return arr;
}
SALT_EXPORT uint32_t *SDL_GetMice(int *count) {
    uint32_t *arr = (uint32_t *)malloc(2 * sizeof(uint32_t));
    if (arr) { arr[0] = 1; arr[1] = 0; }
    if (count) *count = 1;
    return arr;
}

// ---------------------------------------------------------------------------
// Complete LWJGL 3.4.3 SDL3 Symbol Table Exports (auto-verified 100% coverage)
// ---------------------------------------------------------------------------
#define SALT_SDL_STUB(name) SALT_EXPORT intptr_t name(void) { return 0; }

SALT_SDL_STUB(SDL_AcquireCameraFrame)
SALT_SDL_STUB(SDL_AcquireGPUCommandBuffer)
SALT_SDL_STUB(SDL_AcquireGPUSwapchainTexture)
SALT_SDL_STUB(SDL_AddGamepadMapping)
SALT_SDL_STUB(SDL_AddGamepadMappingsFromFile)
SALT_SDL_STUB(SDL_AddGamepadMappingsFromIO)
SALT_SDL_STUB(SDL_AddHintCallback)
SALT_SDL_STUB(SDL_AddSurfaceAlternateImage)
SALT_SDL_STUB(SDL_AddTimer)
SALT_SDL_STUB(SDL_AddTimerNS)
SALT_SDL_STUB(SDL_AddVulkanRenderSemaphores)
SALT_SDL_STUB(SDL_AsyncIOFromFile)
SALT_SDL_STUB(SDL_AttachVirtualJoystick)
SALT_SDL_STUB(SDL_AudioDevicePaused)
SALT_SDL_STUB(SDL_AudioStreamDevicePaused)
SALT_SDL_STUB(SDL_BeginGPUComputePass)
SALT_SDL_STUB(SDL_BeginGPUCopyPass)
SALT_SDL_STUB(SDL_BeginGPURenderPass)
SALT_SDL_STUB(SDL_BindAudioStream)
SALT_SDL_STUB(SDL_BindAudioStreams)
SALT_SDL_STUB(SDL_BindGPUComputePipeline)
SALT_SDL_STUB(SDL_BindGPUComputeSamplers)
SALT_SDL_STUB(SDL_BindGPUComputeStorageBuffers)
SALT_SDL_STUB(SDL_BindGPUComputeStorageTextures)
SALT_SDL_STUB(SDL_BindGPUFragmentSamplers)
SALT_SDL_STUB(SDL_BindGPUFragmentStorageBuffers)
SALT_SDL_STUB(SDL_BindGPUFragmentStorageTextures)
SALT_SDL_STUB(SDL_BindGPUGraphicsPipeline)
SALT_SDL_STUB(SDL_BindGPUIndexBuffer)
SALT_SDL_STUB(SDL_BindGPUVertexBuffers)
SALT_SDL_STUB(SDL_BindGPUVertexSamplers)
SALT_SDL_STUB(SDL_BindGPUVertexStorageBuffers)
SALT_SDL_STUB(SDL_BindGPUVertexStorageTextures)
SALT_SDL_STUB(SDL_BlitGPUTexture)
SALT_SDL_STUB(SDL_BlitSurface)
SALT_SDL_STUB(SDL_BlitSurface9Grid)
SALT_SDL_STUB(SDL_BlitSurfaceScaled)
SALT_SDL_STUB(SDL_BlitSurfaceTiled)
SALT_SDL_STUB(SDL_BlitSurfaceTiledWithScale)
SALT_SDL_STUB(SDL_BlitSurfaceUnchecked)
SALT_SDL_STUB(SDL_BlitSurfaceUncheckedScaled)
SALT_SDL_STUB(SDL_CalculateGPUTextureFormatSize)
SALT_SDL_STUB(SDL_CancelGPUCommandBuffer)
SALT_SDL_STUB(SDL_ClaimWindowForGPUDevice)
SALT_SDL_STUB(SDL_CleanupTLS)
SALT_SDL_STUB(SDL_ClearAudioStream)
SALT_SDL_STUB(SDL_ClearClipboardData)
SALT_SDL_STUB(SDL_ClearComposition)
SALT_SDL_STUB(SDL_ClearProperty)
SALT_SDL_STUB(SDL_ClearSurface)
SALT_SDL_STUB(SDL_ClickTrayEntry)
SALT_SDL_STUB(SDL_CloseAsyncIO)
SALT_SDL_STUB(SDL_CloseAudioDevice)
SALT_SDL_STUB(SDL_CloseCamera)
SALT_SDL_STUB(SDL_CloseGamepad)
SALT_SDL_STUB(SDL_CloseHaptic)
SALT_SDL_STUB(SDL_CloseIO)
SALT_SDL_STUB(SDL_CloseJoystick)
SALT_SDL_STUB(SDL_CloseSensor)
SALT_SDL_STUB(SDL_CloseStorage)
SALT_SDL_STUB(SDL_ComposeCustomBlendMode)
SALT_SDL_STUB(SDL_ConvertAudioSamples)
SALT_SDL_STUB(SDL_ConvertEventToRenderCoordinates)
SALT_SDL_STUB(SDL_ConvertPixels)
SALT_SDL_STUB(SDL_ConvertPixelsAndColorspace)
SALT_SDL_STUB(SDL_ConvertSurface)
SALT_SDL_STUB(SDL_ConvertSurfaceAndColorspace)
SALT_SDL_STUB(SDL_CopyFile)
SALT_SDL_STUB(SDL_CopyGPUBufferToBuffer)
SALT_SDL_STUB(SDL_CopyGPUTextureToTexture)
SALT_SDL_STUB(SDL_CopyProperties)
SALT_SDL_STUB(SDL_CopyStorageFile)
SALT_SDL_STUB(SDL_CreateAsyncIOQueue)
SALT_SDL_STUB(SDL_CreateAudioStream)
SALT_SDL_STUB(SDL_CreateDirectory)
SALT_SDL_STUB(SDL_CreateEnvironment)
SALT_SDL_STUB(SDL_CreateGPUBuffer)
SALT_SDL_STUB(SDL_CreateGPUComputePipeline)
SALT_SDL_STUB(SDL_CreateGPUDevice)
SALT_SDL_STUB(SDL_CreateGPUDeviceWithProperties)
SALT_SDL_STUB(SDL_CreateGPUGraphicsPipeline)
SALT_SDL_STUB(SDL_CreateGPURenderState)
SALT_SDL_STUB(SDL_CreateGPURenderer)
SALT_SDL_STUB(SDL_CreateGPUSampler)
SALT_SDL_STUB(SDL_CreateGPUShader)
SALT_SDL_STUB(SDL_CreateGPUTexture)
SALT_SDL_STUB(SDL_CreateGPUTransferBuffer)
SALT_SDL_STUB(SDL_CreateHapticEffect)
SALT_SDL_STUB(SDL_CreatePalette)
SALT_SDL_STUB(SDL_CreatePopupWindow)
SALT_SDL_STUB(SDL_CreateRenderer)
SALT_SDL_STUB(SDL_CreateRendererWithProperties)
SALT_SDL_STUB(SDL_CreateSoftwareRenderer)
SALT_SDL_STUB(SDL_CreateStorageDirectory)
SALT_SDL_STUB(SDL_CreateSurfacePalette)
SALT_SDL_STUB(SDL_CreateTexture)
SALT_SDL_STUB(SDL_CreateTextureFromSurface)
SALT_SDL_STUB(SDL_CreateTextureWithProperties)
SALT_SDL_STUB(SDL_CreateTray)
SALT_SDL_STUB(SDL_CreateTrayMenu)
SALT_SDL_STUB(SDL_CreateTraySubmenu)
SALT_SDL_STUB(SDL_CreateWindowAndRenderer)
SALT_SDL_STUB(SDL_DateTimeToTime)
SALT_SDL_STUB(SDL_DestroyAsyncIOQueue)
SALT_SDL_STUB(SDL_DestroyAudioStream)
SALT_SDL_STUB(SDL_DestroyEnvironment)
SALT_SDL_STUB(SDL_DestroyGPUDevice)
SALT_SDL_STUB(SDL_DestroyGPURenderState)
SALT_SDL_STUB(SDL_DestroyHapticEffect)
SALT_SDL_STUB(SDL_DestroyPalette)
SALT_SDL_STUB(SDL_DestroyRenderer)
SALT_SDL_STUB(SDL_DestroyTexture)
SALT_SDL_STUB(SDL_DestroyTray)
SALT_SDL_STUB(SDL_DestroyWindowSurface)
SALT_SDL_STUB(SDL_DetachVirtualJoystick)
SALT_SDL_STUB(SDL_DisableScreenSaver)
SALT_SDL_STUB(SDL_DispatchGPUCompute)
SALT_SDL_STUB(SDL_DispatchGPUComputeIndirect)
SALT_SDL_STUB(SDL_DownloadFromGPUBuffer)
SALT_SDL_STUB(SDL_DownloadFromGPUTexture)
SALT_SDL_STUB(SDL_DrawGPUIndexedPrimitives)
SALT_SDL_STUB(SDL_DrawGPUIndexedPrimitivesIndirect)
SALT_SDL_STUB(SDL_DrawGPUPrimitives)
SALT_SDL_STUB(SDL_DrawGPUPrimitivesIndirect)
SALT_SDL_STUB(SDL_DuplicateSurface)
SALT_SDL_STUB(SDL_EGL_GetCurrentConfig)
SALT_SDL_STUB(SDL_EGL_GetCurrentDisplay)
SALT_SDL_STUB(SDL_EGL_GetWindowSurface)
SALT_SDL_STUB(SDL_EGL_SetAttributeCallbacks)
SALT_SDL_STUB(SDL_EnableScreenSaver)
SALT_SDL_STUB(SDL_EndGPUComputePass)
SALT_SDL_STUB(SDL_EndGPUCopyPass)
SALT_SDL_STUB(SDL_EndGPURenderPass)
SALT_SDL_STUB(SDL_EnterAppMainCallbacks)
SALT_SDL_STUB(SDL_EnumerateDirectory)
SALT_SDL_STUB(SDL_EnumerateProperties)
SALT_SDL_STUB(SDL_EnumerateStorageDirectory)
SALT_SDL_STUB(SDL_FillSurfaceRect)
SALT_SDL_STUB(SDL_FillSurfaceRects)
SALT_SDL_STUB(SDL_FilterEvents)
SALT_SDL_STUB(SDL_FlashWindow)
SALT_SDL_STUB(SDL_FlipSurface)
SALT_SDL_STUB(SDL_FlushAudioStream)
SALT_SDL_STUB(SDL_FlushEvent)
SALT_SDL_STUB(SDL_FlushEvents)
SALT_SDL_STUB(SDL_FlushIO)
SALT_SDL_STUB(SDL_FlushRenderer)
SALT_SDL_STUB(SDL_GPUSupportsProperties)
SALT_SDL_STUB(SDL_GPUSupportsShaderFormats)
SALT_SDL_STUB(SDL_GPUTextureFormatTexelBlockSize)
SALT_SDL_STUB(SDL_GPUTextureSupportsFormat)
SALT_SDL_STUB(SDL_GPUTextureSupportsSampleCount)
SALT_SDL_STUB(SDL_GUIDToString)
SALT_SDL_STUB(SDL_GamepadConnected)
SALT_SDL_STUB(SDL_GamepadEventsEnabled)
SALT_SDL_STUB(SDL_GamepadHasAxis)
SALT_SDL_STUB(SDL_GamepadHasButton)
SALT_SDL_STUB(SDL_GamepadHasSensor)
SALT_SDL_STUB(SDL_GamepadSensorEnabled)
SALT_SDL_STUB(SDL_GenerateMipmapsForGPUTexture)
SALT_SDL_STUB(SDL_GetAppMetadataProperty)
SALT_SDL_STUB(SDL_GetAsyncIOResult)
SALT_SDL_STUB(SDL_GetAsyncIOSize)
SALT_SDL_STUB(SDL_GetAudioDeviceChannelMap)
SALT_SDL_STUB(SDL_GetAudioDeviceFormat)
SALT_SDL_STUB(SDL_GetAudioDeviceGain)
SALT_SDL_STUB(SDL_GetAudioDeviceName)
SALT_SDL_STUB(SDL_GetAudioDriver)
SALT_SDL_STUB(SDL_GetAudioFormatName)
SALT_SDL_STUB(SDL_GetAudioPlaybackDevices)
SALT_SDL_STUB(SDL_GetAudioRecordingDevices)
SALT_SDL_STUB(SDL_GetAudioStreamAvailable)
SALT_SDL_STUB(SDL_GetAudioStreamData)
SALT_SDL_STUB(SDL_GetAudioStreamDevice)
SALT_SDL_STUB(SDL_GetAudioStreamFormat)
SALT_SDL_STUB(SDL_GetAudioStreamFrequencyRatio)
SALT_SDL_STUB(SDL_GetAudioStreamGain)
SALT_SDL_STUB(SDL_GetAudioStreamInputChannelMap)
SALT_SDL_STUB(SDL_GetAudioStreamOutputChannelMap)
SALT_SDL_STUB(SDL_GetAudioStreamProperties)
SALT_SDL_STUB(SDL_GetAudioStreamQueued)
SALT_SDL_STUB(SDL_GetBasePath)
SALT_SDL_STUB(SDL_GetCPUCacheLineSize)
SALT_SDL_STUB(SDL_GetCameraDriver)
SALT_SDL_STUB(SDL_GetCameraFormat)
SALT_SDL_STUB(SDL_GetCameraID)
SALT_SDL_STUB(SDL_GetCameraName)
SALT_SDL_STUB(SDL_GetCameraPermissionState)
SALT_SDL_STUB(SDL_GetCameraPosition)
SALT_SDL_STUB(SDL_GetCameraProperties)
SALT_SDL_STUB(SDL_GetCameraSupportedFormats)
SALT_SDL_STUB(SDL_GetCameras)
SALT_SDL_STUB(SDL_GetClipboardData)
SALT_SDL_STUB(SDL_GetClipboardMimeTypes)
SALT_SDL_STUB(SDL_GetCurrentAudioDriver)
SALT_SDL_STUB(SDL_GetCurrentCameraDriver)
SALT_SDL_STUB(SDL_GetCurrentDirectory)
SALT_SDL_STUB(SDL_GetCurrentDisplayOrientation)
SALT_SDL_STUB(SDL_GetCurrentRenderOutputSize)
SALT_SDL_STUB(SDL_GetCurrentTime)
SALT_SDL_STUB(SDL_GetDXGIOutputInfo)
SALT_SDL_STUB(SDL_GetDateTimeLocalePreferences)
SALT_SDL_STUB(SDL_GetDayOfWeek)
SALT_SDL_STUB(SDL_GetDayOfYear)
SALT_SDL_STUB(SDL_GetDaysInMonth)
SALT_SDL_STUB(SDL_GetDefaultTextureScaleMode)
SALT_SDL_STUB(SDL_GetDirect3D9AdapterIndex)
SALT_SDL_STUB(SDL_GetEnvironment)
SALT_SDL_STUB(SDL_GetEnvironmentVariable)
SALT_SDL_STUB(SDL_GetEnvironmentVariables)
SALT_SDL_STUB(SDL_GetEventDescription)
SALT_SDL_STUB(SDL_GetEventFilter)
SALT_SDL_STUB(SDL_GetGPUDeviceDriver)
SALT_SDL_STUB(SDL_GetGPUDeviceProperties)
SALT_SDL_STUB(SDL_GetGPUDriver)
SALT_SDL_STUB(SDL_GetGPURendererDevice)
SALT_SDL_STUB(SDL_GetGPUShaderFormats)
SALT_SDL_STUB(SDL_GetGPUSwapchainTextureFormat)
SALT_SDL_STUB(SDL_GetGPUTextureFormatFromPixelFormat)
SALT_SDL_STUB(SDL_GetGamepadAppleSFSymbolsNameForAxis)
SALT_SDL_STUB(SDL_GetGamepadAppleSFSymbolsNameForButton)
SALT_SDL_STUB(SDL_GetGamepadAxis)
SALT_SDL_STUB(SDL_GetGamepadAxisFromString)
SALT_SDL_STUB(SDL_GetGamepadBindings)
SALT_SDL_STUB(SDL_GetGamepadButton)
SALT_SDL_STUB(SDL_GetGamepadButtonFromString)
SALT_SDL_STUB(SDL_GetGamepadButtonLabel)
SALT_SDL_STUB(SDL_GetGamepadButtonLabelForType)
SALT_SDL_STUB(SDL_GetGamepadConnectionState)
SALT_SDL_STUB(SDL_GetGamepadFirmwareVersion)
SALT_SDL_STUB(SDL_GetGamepadFromID)
SALT_SDL_STUB(SDL_GetGamepadFromPlayerIndex)
SALT_SDL_STUB(SDL_GetGamepadGUIDForID)
SALT_SDL_STUB(SDL_GetGamepadID)
SALT_SDL_STUB(SDL_GetGamepadJoystick)
SALT_SDL_STUB(SDL_GetGamepadMapping)
SALT_SDL_STUB(SDL_GetGamepadMappingForGUID)
SALT_SDL_STUB(SDL_GetGamepadMappingForID)
SALT_SDL_STUB(SDL_GetGamepadMappings)
SALT_SDL_STUB(SDL_GetGamepadNameForID)
SALT_SDL_STUB(SDL_GetGamepadPath)
SALT_SDL_STUB(SDL_GetGamepadPathForID)
SALT_SDL_STUB(SDL_GetGamepadPlayerIndex)
SALT_SDL_STUB(SDL_GetGamepadPlayerIndexForID)
SALT_SDL_STUB(SDL_GetGamepadPowerInfo)
SALT_SDL_STUB(SDL_GetGamepadProduct)
SALT_SDL_STUB(SDL_GetGamepadProductForID)
SALT_SDL_STUB(SDL_GetGamepadProductVersion)
SALT_SDL_STUB(SDL_GetGamepadProductVersionForID)
SALT_SDL_STUB(SDL_GetGamepadProperties)
SALT_SDL_STUB(SDL_GetGamepadSensorData)
SALT_SDL_STUB(SDL_GetGamepadSensorDataRate)
SALT_SDL_STUB(SDL_GetGamepadSerial)
SALT_SDL_STUB(SDL_GetGamepadSteamHandle)
SALT_SDL_STUB(SDL_GetGamepadStringForAxis)
SALT_SDL_STUB(SDL_GetGamepadStringForButton)
SALT_SDL_STUB(SDL_GetGamepadStringForType)
SALT_SDL_STUB(SDL_GetGamepadTouchpadFinger)
SALT_SDL_STUB(SDL_GetGamepadType)
SALT_SDL_STUB(SDL_GetGamepadTypeForID)
SALT_SDL_STUB(SDL_GetGamepadTypeFromString)
SALT_SDL_STUB(SDL_GetGamepadVendor)
SALT_SDL_STUB(SDL_GetGamepadVendorForID)
SALT_SDL_STUB(SDL_GetGrabbedWindow)
SALT_SDL_STUB(SDL_GetHapticEffectStatus)
SALT_SDL_STUB(SDL_GetHapticFeatures)
SALT_SDL_STUB(SDL_GetHapticFromID)
SALT_SDL_STUB(SDL_GetHapticID)
SALT_SDL_STUB(SDL_GetHapticName)
SALT_SDL_STUB(SDL_GetHapticNameForID)
SALT_SDL_STUB(SDL_GetHaptics)
SALT_SDL_STUB(SDL_GetIOProperties)
SALT_SDL_STUB(SDL_GetIOSize)
SALT_SDL_STUB(SDL_GetIOStatus)
SALT_SDL_STUB(SDL_GetJoystickAxis)
SALT_SDL_STUB(SDL_GetJoystickAxisInitialState)
SALT_SDL_STUB(SDL_GetJoystickBall)
SALT_SDL_STUB(SDL_GetJoystickButton)
SALT_SDL_STUB(SDL_GetJoystickConnectionState)
SALT_SDL_STUB(SDL_GetJoystickFirmwareVersion)
SALT_SDL_STUB(SDL_GetJoystickFromID)
SALT_SDL_STUB(SDL_GetJoystickFromPlayerIndex)
SALT_SDL_STUB(SDL_GetJoystickGUID)
SALT_SDL_STUB(SDL_GetJoystickGUIDForID)
SALT_SDL_STUB(SDL_GetJoystickGUIDInfo)
SALT_SDL_STUB(SDL_GetJoystickHat)
SALT_SDL_STUB(SDL_GetJoystickID)
SALT_SDL_STUB(SDL_GetJoystickName)
SALT_SDL_STUB(SDL_GetJoystickNameForID)
SALT_SDL_STUB(SDL_GetJoystickPath)
SALT_SDL_STUB(SDL_GetJoystickPathForID)
SALT_SDL_STUB(SDL_GetJoystickPlayerIndex)
SALT_SDL_STUB(SDL_GetJoystickPlayerIndexForID)
SALT_SDL_STUB(SDL_GetJoystickPowerInfo)
SALT_SDL_STUB(SDL_GetJoystickProduct)
SALT_SDL_STUB(SDL_GetJoystickProductForID)
SALT_SDL_STUB(SDL_GetJoystickProductVersion)
SALT_SDL_STUB(SDL_GetJoystickProductVersionForID)
SALT_SDL_STUB(SDL_GetJoystickProperties)
SALT_SDL_STUB(SDL_GetJoystickSerial)
SALT_SDL_STUB(SDL_GetJoystickType)
SALT_SDL_STUB(SDL_GetJoystickTypeForID)
SALT_SDL_STUB(SDL_GetJoystickVendor)
SALT_SDL_STUB(SDL_GetJoystickVendorForID)
SALT_SDL_STUB(SDL_GetJoysticks)
SALT_SDL_STUB(SDL_GetKeyFromName)
SALT_SDL_STUB(SDL_GetKeyboardNameForID)
SALT_SDL_STUB(SDL_GetMasksForPixelFormat)
SALT_SDL_STUB(SDL_GetMaxHapticEffects)
SALT_SDL_STUB(SDL_GetMaxHapticEffectsPlaying)
SALT_SDL_STUB(SDL_GetMemoryFunctions)
SALT_SDL_STUB(SDL_GetMouseNameForID)
SALT_SDL_STUB(SDL_GetNaturalDisplayOrientation)
SALT_SDL_STUB(SDL_GetNumAllocations)
SALT_SDL_STUB(SDL_GetNumAudioDrivers)
SALT_SDL_STUB(SDL_GetNumCameraDrivers)
SALT_SDL_STUB(SDL_GetNumGPUDrivers)
SALT_SDL_STUB(SDL_GetNumGamepadTouchpadFingers)
SALT_SDL_STUB(SDL_GetNumGamepadTouchpads)
SALT_SDL_STUB(SDL_GetNumHapticAxes)
SALT_SDL_STUB(SDL_GetNumJoystickAxes)
SALT_SDL_STUB(SDL_GetNumJoystickBalls)
SALT_SDL_STUB(SDL_GetNumJoystickButtons)
SALT_SDL_STUB(SDL_GetNumJoystickHats)
SALT_SDL_STUB(SDL_GetNumLogicalCPUCores)
SALT_SDL_STUB(SDL_GetNumRenderDrivers)
SALT_SDL_STUB(SDL_GetOriginalMemoryFunctions)
SALT_SDL_STUB(SDL_GetPathInfo)
SALT_SDL_STUB(SDL_GetPenDeviceType)
SALT_SDL_STUB(SDL_GetPixelFormatDetails)
SALT_SDL_STUB(SDL_GetPixelFormatForMasks)
SALT_SDL_STUB(SDL_GetPixelFormatFromGPUTextureFormat)
SALT_SDL_STUB(SDL_GetPixelFormatName)
SALT_SDL_STUB(SDL_GetPrefPath)
SALT_SDL_STUB(SDL_GetPreferredLocales)
SALT_SDL_STUB(SDL_GetPrimarySelectionText)
SALT_SDL_STUB(SDL_GetPropertyType)
SALT_SDL_STUB(SDL_GetRGB)
SALT_SDL_STUB(SDL_GetRGBA)
SALT_SDL_STUB(SDL_GetRealGamepadType)
SALT_SDL_STUB(SDL_GetRealGamepadTypeForID)
SALT_SDL_STUB(SDL_GetRectAndLineIntersection)
SALT_SDL_STUB(SDL_GetRectAndLineIntersectionFloat)
SALT_SDL_STUB(SDL_GetRectEnclosingPoints)
SALT_SDL_STUB(SDL_GetRectEnclosingPointsFloat)
SALT_SDL_STUB(SDL_GetRectIntersection)
SALT_SDL_STUB(SDL_GetRectIntersectionFloat)
SALT_SDL_STUB(SDL_GetRectUnion)
SALT_SDL_STUB(SDL_GetRectUnionFloat)
SALT_SDL_STUB(SDL_GetRenderClipRect)
SALT_SDL_STUB(SDL_GetRenderColorScale)
SALT_SDL_STUB(SDL_GetRenderDrawBlendMode)
SALT_SDL_STUB(SDL_GetRenderDrawColor)
SALT_SDL_STUB(SDL_GetRenderDrawColorFloat)
SALT_SDL_STUB(SDL_GetRenderDriver)
SALT_SDL_STUB(SDL_GetRenderLogicalPresentation)
SALT_SDL_STUB(SDL_GetRenderLogicalPresentationRect)
SALT_SDL_STUB(SDL_GetRenderMetalCommandEncoder)
SALT_SDL_STUB(SDL_GetRenderMetalLayer)
SALT_SDL_STUB(SDL_GetRenderOutputSize)
SALT_SDL_STUB(SDL_GetRenderSafeArea)
SALT_SDL_STUB(SDL_GetRenderScale)
SALT_SDL_STUB(SDL_GetRenderTarget)
SALT_SDL_STUB(SDL_GetRenderTextureAddressMode)
SALT_SDL_STUB(SDL_GetRenderVSync)
SALT_SDL_STUB(SDL_GetRenderViewport)
SALT_SDL_STUB(SDL_GetRenderWindow)
SALT_SDL_STUB(SDL_GetRenderer)
SALT_SDL_STUB(SDL_GetRendererFromTexture)
SALT_SDL_STUB(SDL_GetRendererName)
SALT_SDL_STUB(SDL_GetRendererProperties)
SALT_SDL_STUB(SDL_GetSIMDAlignment)
SALT_SDL_STUB(SDL_GetSandbox)
SALT_SDL_STUB(SDL_GetScancodeFromName)
SALT_SDL_STUB(SDL_GetSensorData)
SALT_SDL_STUB(SDL_GetSensorFromID)
SALT_SDL_STUB(SDL_GetSensorID)
SALT_SDL_STUB(SDL_GetSensorName)
SALT_SDL_STUB(SDL_GetSensorNameForID)
SALT_SDL_STUB(SDL_GetSensorNonPortableType)
SALT_SDL_STUB(SDL_GetSensorNonPortableTypeForID)
SALT_SDL_STUB(SDL_GetSensorProperties)
SALT_SDL_STUB(SDL_GetSensorType)
SALT_SDL_STUB(SDL_GetSensorTypeForID)
SALT_SDL_STUB(SDL_GetSensors)
SALT_SDL_STUB(SDL_GetSilenceValueForFormat)
SALT_SDL_STUB(SDL_GetStorageFileSize)
SALT_SDL_STUB(SDL_GetStoragePathInfo)
SALT_SDL_STUB(SDL_GetStorageSpaceRemaining)
SALT_SDL_STUB(SDL_GetSurfaceAlphaMod)
SALT_SDL_STUB(SDL_GetSurfaceBlendMode)
SALT_SDL_STUB(SDL_GetSurfaceClipRect)
SALT_SDL_STUB(SDL_GetSurfaceColorKey)
SALT_SDL_STUB(SDL_GetSurfaceColorMod)
SALT_SDL_STUB(SDL_GetSurfaceColorspace)
SALT_SDL_STUB(SDL_GetSurfaceImages)
SALT_SDL_STUB(SDL_GetSurfacePalette)
SALT_SDL_STUB(SDL_GetSurfaceProperties)
SALT_SDL_STUB(SDL_GetSystemPageSize)
SALT_SDL_STUB(SDL_GetSystemRAM)
SALT_SDL_STUB(SDL_GetSystemTheme)
SALT_SDL_STUB(SDL_GetTLS)
SALT_SDL_STUB(SDL_GetTextInputArea)
SALT_SDL_STUB(SDL_GetTextureAlphaMod)
SALT_SDL_STUB(SDL_GetTextureAlphaModFloat)
SALT_SDL_STUB(SDL_GetTextureBlendMode)
SALT_SDL_STUB(SDL_GetTextureColorMod)
SALT_SDL_STUB(SDL_GetTextureColorModFloat)
SALT_SDL_STUB(SDL_GetTexturePalette)
SALT_SDL_STUB(SDL_GetTextureProperties)
SALT_SDL_STUB(SDL_GetTextureScaleMode)
SALT_SDL_STUB(SDL_GetTextureSize)
SALT_SDL_STUB(SDL_GetTouchDeviceName)
SALT_SDL_STUB(SDL_GetTouchDeviceType)
SALT_SDL_STUB(SDL_GetTouchDevices)
SALT_SDL_STUB(SDL_GetTouchFingers)
SALT_SDL_STUB(SDL_GetTrayEntries)
SALT_SDL_STUB(SDL_GetTrayEntryChecked)
SALT_SDL_STUB(SDL_GetTrayEntryEnabled)
SALT_SDL_STUB(SDL_GetTrayEntryLabel)
SALT_SDL_STUB(SDL_GetTrayEntryParent)
SALT_SDL_STUB(SDL_GetTrayMenu)
SALT_SDL_STUB(SDL_GetTrayMenuParentEntry)
SALT_SDL_STUB(SDL_GetTrayMenuParentTray)
SALT_SDL_STUB(SDL_GetTraySubmenu)
SALT_SDL_STUB(SDL_GetUserFolder)
SALT_SDL_STUB(SDL_GetWindowAspectRatio)
SALT_SDL_STUB(SDL_GetWindowICCProfile)
SALT_SDL_STUB(SDL_GetWindowKeyboardGrab)
SALT_SDL_STUB(SDL_GetWindowMouseGrab)
SALT_SDL_STUB(SDL_GetWindowMouseRect)
SALT_SDL_STUB(SDL_GetWindowParent)
SALT_SDL_STUB(SDL_GetWindowProgressState)
SALT_SDL_STUB(SDL_GetWindowProgressValue)
SALT_SDL_STUB(SDL_GetWindowSurface)
SALT_SDL_STUB(SDL_GetWindowSurfaceVSync)
SALT_SDL_STUB(SDL_GlobDirectory)
SALT_SDL_STUB(SDL_GlobStorageDirectory)
SALT_SDL_STUB(SDL_HapticEffectSupported)
SALT_SDL_STUB(SDL_HapticRumbleSupported)
SALT_SDL_STUB(SDL_HasARMSIMD)
SALT_SDL_STUB(SDL_HasAVX)
SALT_SDL_STUB(SDL_HasAVX2)
SALT_SDL_STUB(SDL_HasAVX512F)
SALT_SDL_STUB(SDL_HasAltiVec)
SALT_SDL_STUB(SDL_HasClipboardData)
SALT_SDL_STUB(SDL_HasEvent)
SALT_SDL_STUB(SDL_HasEvents)
SALT_SDL_STUB(SDL_HasJoystick)
SALT_SDL_STUB(SDL_HasLASX)
SALT_SDL_STUB(SDL_HasLSX)
SALT_SDL_STUB(SDL_HasMMX)
SALT_SDL_STUB(SDL_HasNEON)
SALT_SDL_STUB(SDL_HasPrimarySelectionText)
SALT_SDL_STUB(SDL_HasRectIntersection)
SALT_SDL_STUB(SDL_HasRectIntersectionFloat)
SALT_SDL_STUB(SDL_HasSSE)
SALT_SDL_STUB(SDL_HasSSE2)
SALT_SDL_STUB(SDL_HasSSE3)
SALT_SDL_STUB(SDL_HasSSE41)
SALT_SDL_STUB(SDL_HasSSE42)
SALT_SDL_STUB(SDL_HasScreenKeyboardSupport)
SALT_SDL_STUB(SDL_IOFromConstMem)
SALT_SDL_STUB(SDL_IOFromDynamicMem)
SALT_SDL_STUB(SDL_IOFromFile)
SALT_SDL_STUB(SDL_IOFromMem)
SALT_SDL_STUB(SDL_IOprintf)
SALT_SDL_STUB(SDL_IOvprintf)
SALT_SDL_STUB(SDL_InitHapticRumble)
SALT_SDL_STUB(SDL_InsertGPUDebugLabel)
SALT_SDL_STUB(SDL_InsertTrayEntryAt)
SALT_SDL_STUB(SDL_IsAudioDevicePhysical)
SALT_SDL_STUB(SDL_IsAudioDevicePlayback)
SALT_SDL_STUB(SDL_IsGamepad)
SALT_SDL_STUB(SDL_IsJoystickHaptic)
SALT_SDL_STUB(SDL_IsJoystickVirtual)
SALT_SDL_STUB(SDL_IsMouseHaptic)
SALT_SDL_STUB(SDL_IsTV)
SALT_SDL_STUB(SDL_IsTablet)
SALT_SDL_STUB(SDL_JoystickConnected)
SALT_SDL_STUB(SDL_JoystickEventsEnabled)
SALT_SDL_STUB(SDL_LoadBMP)
SALT_SDL_STUB(SDL_LoadBMP_IO)
SALT_SDL_STUB(SDL_LoadFile)
SALT_SDL_STUB(SDL_LoadFileAsync)
SALT_SDL_STUB(SDL_LoadFile_IO)
SALT_SDL_STUB(SDL_LoadFunction)
SALT_SDL_STUB(SDL_LoadObject)
SALT_SDL_STUB(SDL_LoadPNG)
SALT_SDL_STUB(SDL_LoadPNG_IO)
SALT_SDL_STUB(SDL_LoadSurface)
SALT_SDL_STUB(SDL_LoadSurface_IO)
SALT_SDL_STUB(SDL_LoadWAV)
SALT_SDL_STUB(SDL_LoadWAV_IO)
SALT_SDL_STUB(SDL_LockAudioStream)
SALT_SDL_STUB(SDL_LockJoysticks)
SALT_SDL_STUB(SDL_LockProperties)
SALT_SDL_STUB(SDL_LockSurface)
SALT_SDL_STUB(SDL_LockTexture)
SALT_SDL_STUB(SDL_LockTextureToSurface)
SALT_SDL_STUB(SDL_LogCritical)
SALT_SDL_STUB(SDL_LogDebug)
SALT_SDL_STUB(SDL_LogError)
SALT_SDL_STUB(SDL_LogInfo)
SALT_SDL_STUB(SDL_LogMessage)
SALT_SDL_STUB(SDL_LogMessageV)
SALT_SDL_STUB(SDL_LogTrace)
SALT_SDL_STUB(SDL_LogVerbose)
SALT_SDL_STUB(SDL_LogWarn)
SALT_SDL_STUB(SDL_MapGPUTransferBuffer)
SALT_SDL_STUB(SDL_MapRGB)
SALT_SDL_STUB(SDL_MapRGBA)
SALT_SDL_STUB(SDL_MapSurfaceRGB)
SALT_SDL_STUB(SDL_MapSurfaceRGBA)
SALT_SDL_STUB(SDL_Metal_CreateView)
SALT_SDL_STUB(SDL_Metal_DestroyView)
SALT_SDL_STUB(SDL_Metal_GetLayer)
SALT_SDL_STUB(SDL_MixAudio)
SALT_SDL_STUB(SDL_OpenAudioDevice)
SALT_SDL_STUB(SDL_OpenAudioDeviceStream)
SALT_SDL_STUB(SDL_OpenCamera)
SALT_SDL_STUB(SDL_OpenFileStorage)
SALT_SDL_STUB(SDL_OpenGamepad)
SALT_SDL_STUB(SDL_OpenHaptic)
SALT_SDL_STUB(SDL_OpenHapticFromJoystick)
SALT_SDL_STUB(SDL_OpenHapticFromMouse)
SALT_SDL_STUB(SDL_OpenIO)
SALT_SDL_STUB(SDL_OpenJoystick)
SALT_SDL_STUB(SDL_OpenSensor)
SALT_SDL_STUB(SDL_OpenStorage)
SALT_SDL_STUB(SDL_OpenTitleStorage)
SALT_SDL_STUB(SDL_OpenURL)
SALT_SDL_STUB(SDL_OpenUserStorage)
SALT_SDL_STUB(SDL_OutOfMemory)
SALT_SDL_STUB(SDL_PauseAudioDevice)
SALT_SDL_STUB(SDL_PauseAudioStreamDevice)
SALT_SDL_STUB(SDL_PauseHaptic)
SALT_SDL_STUB(SDL_PlayHapticRumble)
SALT_SDL_STUB(SDL_PopGPUDebugGroup)
SALT_SDL_STUB(SDL_PremultiplyAlpha)
SALT_SDL_STUB(SDL_PremultiplySurfaceAlpha)
SALT_SDL_STUB(SDL_PushGPUComputeUniformData)
SALT_SDL_STUB(SDL_PushGPUDebugGroup)
SALT_SDL_STUB(SDL_PushGPUFragmentUniformData)
SALT_SDL_STUB(SDL_PushGPUVertexUniformData)
SALT_SDL_STUB(SDL_PutAudioStreamData)
SALT_SDL_STUB(SDL_PutAudioStreamDataNoCopy)
SALT_SDL_STUB(SDL_PutAudioStreamPlanarData)
SALT_SDL_STUB(SDL_QueryGPUFence)
SALT_SDL_STUB(SDL_ReadAsyncIO)
SALT_SDL_STUB(SDL_ReadIO)
SALT_SDL_STUB(SDL_ReadS16BE)
SALT_SDL_STUB(SDL_ReadS16LE)
SALT_SDL_STUB(SDL_ReadS32BE)
SALT_SDL_STUB(SDL_ReadS32LE)
SALT_SDL_STUB(SDL_ReadS64BE)
SALT_SDL_STUB(SDL_ReadS64LE)
SALT_SDL_STUB(SDL_ReadS8)
SALT_SDL_STUB(SDL_ReadStorageFile)
SALT_SDL_STUB(SDL_ReadSurfacePixel)
SALT_SDL_STUB(SDL_ReadSurfacePixelFloat)
SALT_SDL_STUB(SDL_ReadU16BE)
SALT_SDL_STUB(SDL_ReadU16LE)
SALT_SDL_STUB(SDL_ReadU32BE)
SALT_SDL_STUB(SDL_ReadU32LE)
SALT_SDL_STUB(SDL_ReadU64BE)
SALT_SDL_STUB(SDL_ReadU64LE)
SALT_SDL_STUB(SDL_ReadU8)
SALT_SDL_STUB(SDL_RegisterApp)
SALT_SDL_STUB(SDL_RegisterEvents)
SALT_SDL_STUB(SDL_ReleaseCameraFrame)
SALT_SDL_STUB(SDL_ReleaseGPUBuffer)
SALT_SDL_STUB(SDL_ReleaseGPUComputePipeline)
SALT_SDL_STUB(SDL_ReleaseGPUFence)
SALT_SDL_STUB(SDL_ReleaseGPUGraphicsPipeline)
SALT_SDL_STUB(SDL_ReleaseGPUSampler)
SALT_SDL_STUB(SDL_ReleaseGPUShader)
SALT_SDL_STUB(SDL_ReleaseGPUTexture)
SALT_SDL_STUB(SDL_ReleaseGPUTransferBuffer)
SALT_SDL_STUB(SDL_ReleaseWindowFromGPUDevice)
SALT_SDL_STUB(SDL_ReloadGamepadMappings)
SALT_SDL_STUB(SDL_RemoveHintCallback)
SALT_SDL_STUB(SDL_RemovePath)
SALT_SDL_STUB(SDL_RemoveStoragePath)
SALT_SDL_STUB(SDL_RemoveSurfaceAlternateImages)
SALT_SDL_STUB(SDL_RemoveTimer)
SALT_SDL_STUB(SDL_RemoveTrayEntry)
SALT_SDL_STUB(SDL_RenamePath)
SALT_SDL_STUB(SDL_RenameStoragePath)
SALT_SDL_STUB(SDL_RenderClear)
SALT_SDL_STUB(SDL_RenderClipEnabled)
SALT_SDL_STUB(SDL_RenderCoordinatesFromWindow)
SALT_SDL_STUB(SDL_RenderCoordinatesToWindow)
SALT_SDL_STUB(SDL_RenderDebugText)
SALT_SDL_STUB(SDL_RenderDebugTextFormat)
SALT_SDL_STUB(SDL_RenderFillRect)
SALT_SDL_STUB(SDL_RenderFillRects)
SALT_SDL_STUB(SDL_RenderGeometry)
SALT_SDL_STUB(SDL_RenderGeometryRaw)
SALT_SDL_STUB(SDL_RenderLine)
SALT_SDL_STUB(SDL_RenderLines)
SALT_SDL_STUB(SDL_RenderPoint)
SALT_SDL_STUB(SDL_RenderPoints)
SALT_SDL_STUB(SDL_RenderPresent)
SALT_SDL_STUB(SDL_RenderReadPixels)
SALT_SDL_STUB(SDL_RenderRect)
SALT_SDL_STUB(SDL_RenderRects)
SALT_SDL_STUB(SDL_RenderTexture)
SALT_SDL_STUB(SDL_RenderTexture9Grid)
SALT_SDL_STUB(SDL_RenderTexture9GridTiled)
SALT_SDL_STUB(SDL_RenderTextureAffine)
SALT_SDL_STUB(SDL_RenderTextureRotated)
SALT_SDL_STUB(SDL_RenderTextureTiled)
SALT_SDL_STUB(SDL_RenderViewportSet)
SALT_SDL_STUB(SDL_ResetHint)
SALT_SDL_STUB(SDL_ResetHints)
SALT_SDL_STUB(SDL_ResetKeyboard)
SALT_SDL_STUB(SDL_ResumeAudioDevice)
SALT_SDL_STUB(SDL_ResumeAudioStreamDevice)
SALT_SDL_STUB(SDL_ResumeHaptic)
SALT_SDL_STUB(SDL_RotateSurface)
SALT_SDL_STUB(SDL_RumbleGamepad)
SALT_SDL_STUB(SDL_RumbleGamepadTriggers)
SALT_SDL_STUB(SDL_RumbleJoystick)
SALT_SDL_STUB(SDL_RumbleJoystickTriggers)
SALT_SDL_STUB(SDL_RunApp)
SALT_SDL_STUB(SDL_RunHapticEffect)
SALT_SDL_STUB(SDL_RunOnMainThread)
SALT_SDL_STUB(SDL_SDL_RegisterApp)
SALT_SDL_STUB(SDL_SDL_UnregisterApp)
SALT_SDL_STUB(SDL_SaveBMP)
SALT_SDL_STUB(SDL_SaveBMP_IO)
SALT_SDL_STUB(SDL_SaveFile)
SALT_SDL_STUB(SDL_SaveFile_IO)
SALT_SDL_STUB(SDL_SavePNG)
SALT_SDL_STUB(SDL_SavePNG_IO)
SALT_SDL_STUB(SDL_ScaleSurface)
SALT_SDL_STUB(SDL_ScreenKeyboardShown)
SALT_SDL_STUB(SDL_ScreenSaverEnabled)
SALT_SDL_STUB(SDL_SeekIO)
SALT_SDL_STUB(SDL_SendGamepadEffect)
SALT_SDL_STUB(SDL_SendJoystickEffect)
SALT_SDL_STUB(SDL_SendJoystickVirtualSensorData)
SALT_SDL_STUB(SDL_SetAudioDeviceGain)
SALT_SDL_STUB(SDL_SetAudioPostmixCallback)
SALT_SDL_STUB(SDL_SetAudioStreamFormat)
SALT_SDL_STUB(SDL_SetAudioStreamFrequencyRatio)
SALT_SDL_STUB(SDL_SetAudioStreamGain)
SALT_SDL_STUB(SDL_SetAudioStreamGetCallback)
SALT_SDL_STUB(SDL_SetAudioStreamInputChannelMap)
SALT_SDL_STUB(SDL_SetAudioStreamOutputChannelMap)
SALT_SDL_STUB(SDL_SetAudioStreamPutCallback)
SALT_SDL_STUB(SDL_SetClipboardData)
SALT_SDL_STUB(SDL_SetDefaultTextureScaleMode)
SALT_SDL_STUB(SDL_SetEnvironmentVariable)
SALT_SDL_STUB(SDL_SetErrorV)
SALT_SDL_STUB(SDL_SetEventEnabled)
SALT_SDL_STUB(SDL_SetEventFilter)
SALT_SDL_STUB(SDL_SetGPUAllowedFramesInFlight)
SALT_SDL_STUB(SDL_SetGPUBlendConstants)
SALT_SDL_STUB(SDL_SetGPUBufferName)
SALT_SDL_STUB(SDL_SetGPURenderState)
SALT_SDL_STUB(SDL_SetGPURenderStateFragmentUniforms)
SALT_SDL_STUB(SDL_SetGPUScissor)
SALT_SDL_STUB(SDL_SetGPUStencilReference)
SALT_SDL_STUB(SDL_SetGPUSwapchainParameters)
SALT_SDL_STUB(SDL_SetGPUTextureName)
SALT_SDL_STUB(SDL_SetGPUViewport)
SALT_SDL_STUB(SDL_SetGamepadEventsEnabled)
SALT_SDL_STUB(SDL_SetGamepadLED)
SALT_SDL_STUB(SDL_SetGamepadMapping)
SALT_SDL_STUB(SDL_SetGamepadPlayerIndex)
SALT_SDL_STUB(SDL_SetGamepadSensorEnabled)
SALT_SDL_STUB(SDL_SetHapticAutocenter)
SALT_SDL_STUB(SDL_SetHapticGain)
SALT_SDL_STUB(SDL_SetJoystickEventsEnabled)
SALT_SDL_STUB(SDL_SetJoystickLED)
SALT_SDL_STUB(SDL_SetJoystickPlayerIndex)
SALT_SDL_STUB(SDL_SetJoystickVirtualAxis)
SALT_SDL_STUB(SDL_SetJoystickVirtualBall)
SALT_SDL_STUB(SDL_SetJoystickVirtualButton)
SALT_SDL_STUB(SDL_SetJoystickVirtualHat)
SALT_SDL_STUB(SDL_SetJoystickVirtualTouchpad)
SALT_SDL_STUB(SDL_SetLinuxThreadPriority)
SALT_SDL_STUB(SDL_SetLinuxThreadPriorityAndPolicy)
SALT_SDL_STUB(SDL_SetMainReady)
SALT_SDL_STUB(SDL_SetMemoryFunctions)
SALT_SDL_STUB(SDL_SetModState)
SALT_SDL_STUB(SDL_SetPaletteColors)
SALT_SDL_STUB(SDL_SetPointerPropertyWithCleanup)
SALT_SDL_STUB(SDL_SetPrimarySelectionText)
SALT_SDL_STUB(SDL_SetRelativeMouseTransform)
SALT_SDL_STUB(SDL_SetRenderClipRect)
SALT_SDL_STUB(SDL_SetRenderColorScale)
SALT_SDL_STUB(SDL_SetRenderDrawBlendMode)
SALT_SDL_STUB(SDL_SetRenderDrawColor)
SALT_SDL_STUB(SDL_SetRenderDrawColorFloat)
SALT_SDL_STUB(SDL_SetRenderLogicalPresentation)
SALT_SDL_STUB(SDL_SetRenderScale)
SALT_SDL_STUB(SDL_SetRenderTarget)
SALT_SDL_STUB(SDL_SetRenderTextureAddressMode)
SALT_SDL_STUB(SDL_SetRenderVSync)
SALT_SDL_STUB(SDL_SetRenderViewport)
SALT_SDL_STUB(SDL_SetScancodeName)
SALT_SDL_STUB(SDL_SetSurfaceAlphaMod)
SALT_SDL_STUB(SDL_SetSurfaceBlendMode)
SALT_SDL_STUB(SDL_SetSurfaceClipRect)
SALT_SDL_STUB(SDL_SetSurfaceColorKey)
SALT_SDL_STUB(SDL_SetSurfaceColorMod)
SALT_SDL_STUB(SDL_SetSurfaceColorspace)
SALT_SDL_STUB(SDL_SetSurfacePalette)
SALT_SDL_STUB(SDL_SetSurfaceRLE)
SALT_SDL_STUB(SDL_SetTLS)
SALT_SDL_STUB(SDL_SetTextInputArea)
SALT_SDL_STUB(SDL_SetTextureAlphaMod)
SALT_SDL_STUB(SDL_SetTextureAlphaModFloat)
SALT_SDL_STUB(SDL_SetTextureBlendMode)
SALT_SDL_STUB(SDL_SetTextureColorMod)
SALT_SDL_STUB(SDL_SetTextureColorModFloat)
SALT_SDL_STUB(SDL_SetTexturePalette)
SALT_SDL_STUB(SDL_SetTextureScaleMode)
SALT_SDL_STUB(SDL_SetTrayEntryCallback)
SALT_SDL_STUB(SDL_SetTrayEntryChecked)
SALT_SDL_STUB(SDL_SetTrayEntryEnabled)
SALT_SDL_STUB(SDL_SetTrayEntryLabel)
SALT_SDL_STUB(SDL_SetTrayIcon)
SALT_SDL_STUB(SDL_SetTrayTooltip)
SALT_SDL_STUB(SDL_SetWindowAlwaysOnTop)
SALT_SDL_STUB(SDL_SetWindowAspectRatio)
SALT_SDL_STUB(SDL_SetWindowFillDocument)
SALT_SDL_STUB(SDL_SetWindowFocusable)
SALT_SDL_STUB(SDL_SetWindowHitTest)
SALT_SDL_STUB(SDL_SetWindowModal)
SALT_SDL_STUB(SDL_SetWindowMouseRect)
SALT_SDL_STUB(SDL_SetWindowOpacity)
SALT_SDL_STUB(SDL_SetWindowParent)
SALT_SDL_STUB(SDL_SetWindowProgressState)
SALT_SDL_STUB(SDL_SetWindowProgressValue)
SALT_SDL_STUB(SDL_SetWindowShape)
SALT_SDL_STUB(SDL_SetWindowSurfaceVSync)
SALT_SDL_STUB(SDL_SetWindowsMessageHook)
SALT_SDL_STUB(SDL_SetX11EventHook)
SALT_SDL_STUB(SDL_ShowFileDialogWithProperties)
SALT_SDL_STUB(SDL_ShowMessageBox)
SALT_SDL_STUB(SDL_ShowOpenFileDialog)
SALT_SDL_STUB(SDL_ShowOpenFolderDialog)
SALT_SDL_STUB(SDL_ShowSaveFileDialog)
SALT_SDL_STUB(SDL_ShowSimpleMessageBox)
SALT_SDL_STUB(SDL_ShowWindowSystemMenu)
SALT_SDL_STUB(SDL_SignalAsyncIOQueue)
SALT_SDL_STUB(SDL_StartTextInputWithProperties)
SALT_SDL_STUB(SDL_StopHapticEffect)
SALT_SDL_STUB(SDL_StopHapticEffects)
SALT_SDL_STUB(SDL_StopHapticRumble)
SALT_SDL_STUB(SDL_StorageReady)
SALT_SDL_STUB(SDL_StretchSurface)
SALT_SDL_STUB(SDL_StringToGUID)
SALT_SDL_STUB(SDL_SubmitGPUCommandBuffer)
SALT_SDL_STUB(SDL_SubmitGPUCommandBufferAndAcquireFence)
SALT_SDL_STUB(SDL_SurfaceHasAlternateImages)
SALT_SDL_STUB(SDL_SurfaceHasColorKey)
SALT_SDL_STUB(SDL_SurfaceHasRLE)
SALT_SDL_STUB(SDL_TellIO)
SALT_SDL_STUB(SDL_TimeFromWindows)
SALT_SDL_STUB(SDL_TimeToDateTime)
SALT_SDL_STUB(SDL_TimeToWindows)
SALT_SDL_STUB(SDL_UnbindAudioStream)
SALT_SDL_STUB(SDL_UnbindAudioStreams)
SALT_SDL_STUB(SDL_UnloadObject)
SALT_SDL_STUB(SDL_UnlockAudioStream)
SALT_SDL_STUB(SDL_UnlockJoysticks)
SALT_SDL_STUB(SDL_UnlockProperties)
SALT_SDL_STUB(SDL_UnlockSurface)
SALT_SDL_STUB(SDL_UnlockTexture)
SALT_SDL_STUB(SDL_UnmapGPUTransferBuffer)
SALT_SDL_STUB(SDL_UnregisterApp)
SALT_SDL_STUB(SDL_UnsetEnvironmentVariable)
SALT_SDL_STUB(SDL_UpdateGamepads)
SALT_SDL_STUB(SDL_UpdateHapticEffect)
SALT_SDL_STUB(SDL_UpdateJoysticks)
SALT_SDL_STUB(SDL_UpdateNVTexture)
SALT_SDL_STUB(SDL_UpdateSensors)
SALT_SDL_STUB(SDL_UpdateTexture)
SALT_SDL_STUB(SDL_UpdateTrays)
SALT_SDL_STUB(SDL_UpdateWindowSurface)
SALT_SDL_STUB(SDL_UpdateWindowSurfaceRects)
SALT_SDL_STUB(SDL_UpdateYUVTexture)
SALT_SDL_STUB(SDL_UploadToGPUBuffer)
SALT_SDL_STUB(SDL_UploadToGPUTexture)
SALT_SDL_STUB(SDL_WaitAndAcquireGPUSwapchainTexture)
SALT_SDL_STUB(SDL_WaitAsyncIOResult)
SALT_SDL_STUB(SDL_WaitForGPUFences)
SALT_SDL_STUB(SDL_WaitForGPUIdle)
SALT_SDL_STUB(SDL_WaitForGPUSwapchain)
SALT_SDL_STUB(SDL_WarpMouseGlobal)
SALT_SDL_STUB(SDL_WindowHasSurface)
SALT_SDL_STUB(SDL_WindowSupportsGPUPresentMode)
SALT_SDL_STUB(SDL_WindowSupportsGPUSwapchainComposition)
SALT_SDL_STUB(SDL_WriteAsyncIO)
SALT_SDL_STUB(SDL_WriteIO)
SALT_SDL_STUB(SDL_WriteS16BE)
SALT_SDL_STUB(SDL_WriteS16LE)
SALT_SDL_STUB(SDL_WriteS32BE)
SALT_SDL_STUB(SDL_WriteS32LE)
SALT_SDL_STUB(SDL_WriteS64BE)
SALT_SDL_STUB(SDL_WriteS64LE)
SALT_SDL_STUB(SDL_WriteS8)
SALT_SDL_STUB(SDL_WriteStorageFile)
SALT_SDL_STUB(SDL_WriteSurfacePixel)
SALT_SDL_STUB(SDL_WriteSurfacePixelFloat)
SALT_SDL_STUB(SDL_WriteU16BE)
SALT_SDL_STUB(SDL_WriteU16LE)
SALT_SDL_STUB(SDL_WriteU32BE)
SALT_SDL_STUB(SDL_WriteU32LE)
SALT_SDL_STUB(SDL_WriteU64BE)
SALT_SDL_STUB(SDL_WriteU64LE)
SALT_SDL_STUB(SDL_WriteU8)
SALT_SDL_STUB(SDL_aligned_alloc)
SALT_SDL_STUB(SDL_aligned_free)
SALT_SDL_STUB(SDL_bsearch)
SALT_SDL_STUB(SDL_bsearch_r)
SALT_SDL_STUB(SDL_crc16)
SALT_SDL_STUB(SDL_crc32)
SALT_SDL_STUB(SDL_getenv)
SALT_SDL_STUB(SDL_getenv_unsafe)
SALT_SDL_STUB(SDL_hid_ble_scan)
SALT_SDL_STUB(SDL_hid_close)
SALT_SDL_STUB(SDL_hid_device_change_count)
SALT_SDL_STUB(SDL_hid_enumerate)
SALT_SDL_STUB(SDL_hid_exit)
SALT_SDL_STUB(SDL_hid_free_enumeration)
SALT_SDL_STUB(SDL_hid_get_device_info)
SALT_SDL_STUB(SDL_hid_get_feature_report)
SALT_SDL_STUB(SDL_hid_get_indexed_string)
SALT_SDL_STUB(SDL_hid_get_input_report)
SALT_SDL_STUB(SDL_hid_get_manufacturer_string)
SALT_SDL_STUB(SDL_hid_get_product_string)
SALT_SDL_STUB(SDL_hid_get_properties)
SALT_SDL_STUB(SDL_hid_get_report_descriptor)
SALT_SDL_STUB(SDL_hid_get_serial_number_string)
SALT_SDL_STUB(SDL_hid_init)
SALT_SDL_STUB(SDL_hid_open)
SALT_SDL_STUB(SDL_hid_open_path)
SALT_SDL_STUB(SDL_hid_read)
SALT_SDL_STUB(SDL_hid_read_timeout)
SALT_SDL_STUB(SDL_hid_send_feature_report)
SALT_SDL_STUB(SDL_hid_set_nonblocking)
SALT_SDL_STUB(SDL_hid_write)
SALT_SDL_STUB(SDL_memcmp)
SALT_SDL_STUB(SDL_memset4)
SALT_SDL_STUB(SDL_murmur3_32)
SALT_SDL_STUB(SDL_qsort)
SALT_SDL_STUB(SDL_qsort_r)
SALT_SDL_STUB(SDL_rand)
SALT_SDL_STUB(SDL_rand_bits)
SALT_SDL_STUB(SDL_rand_bits_r)
SALT_SDL_STUB(SDL_rand_r)
SALT_SDL_STUB(SDL_randf)
SALT_SDL_STUB(SDL_randf_r)
SALT_SDL_STUB(SDL_setenv_unsafe)
SALT_SDL_STUB(SDL_srand)
SALT_SDL_STUB(SDL_unsetenv_unsafe)
