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
static bool g_core_resolved = false;

static void resolve_saltos_core(void) {
    if (g_core_resolved) return;
    g_core_resolved = true;
    p_salt_init = (fn_salt_glfw_init)dlsym(RTLD_DEFAULT, "salt_glfw_init");
    p_salt_terminate = (fn_salt_glfw_terminate)dlsym(RTLD_DEFAULT, "salt_glfw_terminate");
    p_salt_create_window = (fn_salt_glfw_create_window)dlsym(RTLD_DEFAULT, "salt_glfw_create_window");
    p_salt_destroy_window = (fn_salt_glfw_destroy_window)dlsym(RTLD_DEFAULT, "salt_glfw_destroy_window");
    p_salt_make_current = (fn_salt_glfw_make_context_current)dlsym(RTLD_DEFAULT, "salt_glfw_make_context_current");
    p_salt_swap_buffers = (fn_salt_glfw_swap_buffers)dlsym(RTLD_DEFAULT, "salt_glfw_swap_buffers");
    p_salt_swap_interval = (fn_salt_glfw_swap_interval)dlsym(RTLD_DEFAULT, "salt_glfw_swap_interval");
    p_salt_get_fb_size = (fn_salt_glfw_get_framebuffer_size)dlsym(RTLD_DEFAULT, "salt_glfw_get_framebuffer_size");
    p_salt_get_proc = (fn_salt_glfw_get_proc_address)dlsym(RTLD_DEFAULT, "salt_glfw_get_proc_address");
    p_salt_poll_events = (fn_salt_glfw_poll_events)dlsym(RTLD_DEFAULT, "salt_glfw_poll_events");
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

SALT_EXPORT SDL_GLContext SDL_GL_CreateContext(SDL_Window *window) {
    resolve_saltos_core();
    uintptr_t handle = window ? window->core_handle : g_main_window.core_handle;
    int32_t rc = 1;
    if (p_salt_make_current) {
        rc = p_salt_make_current(handle);
    }
    SALT_LOG("SDL_GL_CreateContext(handle=%lu) make_current rc=%d", (unsigned long)handle, rc);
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
SALT_EXPORT bool SDL_Vulkan_CreateSurface(SDL_Window *window, void *instance, const void *allocator, void *surface) {
    (void)window; (void)instance; (void)allocator; (void)surface;
    return false;
}
SALT_EXPORT void SDL_Vulkan_DestroySurface(void *instance, uint64_t surface, const void *allocator) {
    (void)instance; (void)surface; (void)allocator;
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
