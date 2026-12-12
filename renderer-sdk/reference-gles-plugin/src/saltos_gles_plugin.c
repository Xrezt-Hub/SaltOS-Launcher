/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and confidential. Unauthorized copying, distribution, or
 * modification of this file, via any medium, is strictly prohibited.
 *
 * Clean-room SaltOS Reference OpenGL ES 3.2 Renderer Extension Plugin.
 */

#include "salt_renderer_plugin_v1.h"

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl32.h>
#include <android/native_window.h>
#include <dlfcn.h>
#include <stddef.h>
#include <stdlib.h>
#include <string.h>

#define SALT_LOG_INFO  2
#define SALT_LOG_WARN  3
#define SALT_LOG_ERROR 4

struct SaltRendererContext {
    EGLDisplay display;
    EGLConfig config;
    EGLContext egl_ctx;
    EGLSurface surface;
    ANativeWindow *window;
    uint32_t width;
    uint32_t height;
    int32_t swap_interval;
    void *gles_dl;
    void (*log_fn)(int32_t level, const char *message);
};

static void plugin_log(const struct SaltRendererContext *ctx, int32_t level, const char *msg) {
    if (ctx != NULL && ctx->log_fn != NULL && msg != NULL) {
        ctx->log_fn(level, msg);
    }
}

static int32_t gles_query_info(SaltRendererInfoV1 *out_info) {
    if (out_info == NULL || out_info->struct_size < sizeof(SaltRendererInfoV1)) {
        return -1;
    }
    out_info->abi_version = SALT_RENDERER_ABI_VERSION;
    out_info->name = "SaltOS Reference GLES 3.2";
    out_info->vendor = "Xrezt-Hub";
    out_info->plugin_version = "1.0.0";
    out_info->max_gl_major = 0;
    out_info->max_gl_minor = 0;
    out_info->max_gles_major = 3;
    out_info->max_gles_minor = 2;
    out_info->capabilities =
        SALT_RENDERER_CAP_GLES_2_0 |
        SALT_RENDERER_CAP_GLES_3_0 |
        SALT_RENDERER_CAP_GLES_3_2 |
        SALT_RENDERER_CAP_EGL_SURFACE_HOOK |
        SALT_RENDERER_CAP_SWAP_INTERVAL_CONTROL;
    return 0;
}

static int32_t gles_create_context(
    const SaltHostCallbacksV1 *host,
    SaltRendererContext **out_ctx
) {
    if (out_ctx == NULL) {
        return -1;
    }
    *out_ctx = NULL;

    struct SaltRendererContext *ctx =
        (struct SaltRendererContext *)calloc(1, sizeof(struct SaltRendererContext));
    if (ctx == NULL) {
        return -2;
    }

    ctx->display = EGL_NO_DISPLAY;
    ctx->egl_ctx = EGL_NO_CONTEXT;
    ctx->surface = EGL_NO_SURFACE;
    ctx->swap_interval = 1;
    if (host != NULL && host->struct_size >= sizeof(SaltHostCallbacksV1)) {
        ctx->log_fn = host->log_fn;
    }

    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY) {
        free(ctx);
        return -3;
    }

    EGLint major = 0;
    EGLint minor = 0;
    if (!eglInitialize(display, &major, &minor)) {
        free(ctx);
        return -4;
    }
    ctx->display = display;

    const EGLint config_attribs[] = {
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24,
        EGL_STENCIL_SIZE, 8,
        EGL_NONE
    };

    EGLConfig config = NULL;
    EGLint num_configs = 0;
    if (!eglChooseConfig(display, config_attribs, &config, 1, &num_configs) || num_configs < 1) {
        eglTerminate(display);
        free(ctx);
        return -5;
    }
    ctx->config = config;

    const EGLint ctx_attribs_32[] = {
        EGL_CONTEXT_MAJOR_VERSION, 3,
        EGL_CONTEXT_MINOR_VERSION, 2,
        EGL_NONE
    };
    const EGLint ctx_attribs_30[] = {
        EGL_CONTEXT_MAJOR_VERSION, 3,
        EGL_CONTEXT_MINOR_VERSION, 0,
        EGL_NONE
    };

    EGLContext egl_ctx = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx_attribs_32);
    if (egl_ctx == EGL_NO_CONTEXT) {
        egl_ctx = eglCreateContext(display, config, EGL_NO_CONTEXT, ctx_attribs_30);
    }
    if (egl_ctx == EGL_NO_CONTEXT) {
        eglTerminate(display);
        free(ctx);
        return -6;
    }
    ctx->egl_ctx = egl_ctx;

    ctx->gles_dl = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
    if (ctx->gles_dl == NULL) {
        ctx->gles_dl = dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL);
    }

    plugin_log(ctx, SALT_LOG_INFO, "SaltOS Reference GLES 3.2 context initialized.");
    *out_ctx = ctx;
    return 0;
}

static void gles_destroy_context(SaltRendererContext *ctx) {
    if (ctx == NULL) {
        return;
    }
    if (ctx->display != EGL_NO_DISPLAY) {
        eglMakeCurrent(ctx->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (ctx->surface != EGL_NO_SURFACE) {
            eglDestroySurface(ctx->display, ctx->surface);
            ctx->surface = EGL_NO_SURFACE;
        }
        if (ctx->egl_ctx != EGL_NO_CONTEXT) {
            eglDestroyContext(ctx->display, ctx->egl_ctx);
            ctx->egl_ctx = EGL_NO_CONTEXT;
        }
        eglTerminate(ctx->display);
        ctx->display = EGL_NO_DISPLAY;
    }
    if (ctx->window != NULL) {
        ANativeWindow_release(ctx->window);
        ctx->window = NULL;
    }
    if (ctx->gles_dl != NULL) {
        dlclose(ctx->gles_dl);
        ctx->gles_dl = NULL;
    }
    free(ctx);
}

static int32_t gles_detach_surface(SaltRendererContext *ctx) {
    if (ctx == NULL) {
        return -1;
    }
    if (ctx->display != EGL_NO_DISPLAY) {
        eglMakeCurrent(ctx->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (ctx->surface != EGL_NO_SURFACE) {
            eglDestroySurface(ctx->display, ctx->surface);
            ctx->surface = EGL_NO_SURFACE;
        }
    }
    if (ctx->window != NULL) {
        ANativeWindow_release(ctx->window);
        ctx->window = NULL;
    }
    return 0;
}

static int32_t gles_attach_surface(
    SaltRendererContext *ctx,
    void *native_window,
    uint32_t width,
    uint32_t height
) {
    if (ctx == NULL || native_window == NULL || ctx->display == EGL_NO_DISPLAY) {
        return -1;
    }

    gles_detach_surface(ctx);

    ANativeWindow *win = (ANativeWindow *)native_window;
    ANativeWindow_acquire(win);

    EGLint format = 0;
    if (eglGetConfigAttrib(ctx->display, ctx->config, EGL_NATIVE_VISUAL_ID, &format)) {
        ANativeWindow_setBuffersGeometry(win, (int32_t)width, (int32_t)height, format);
    }

    EGLSurface surface = eglCreateWindowSurface(ctx->display, ctx->config, win, NULL);
    if (surface == EGL_NO_SURFACE) {
        ANativeWindow_release(win);
        plugin_log(ctx, SALT_LOG_ERROR, "eglCreateWindowSurface failed.");
        return -2;
    }

    ctx->window = win;
    ctx->surface = surface;
    ctx->width = width;
    ctx->height = height;

    if (!eglMakeCurrent(ctx->display, ctx->surface, ctx->surface, ctx->egl_ctx)) {
        plugin_log(ctx, SALT_LOG_WARN, "eglMakeCurrent on attach_surface returned false.");
    } else {
        eglSwapInterval(ctx->display, ctx->swap_interval);
        // Release context from the Android UI thread so the JVM render thread
        // can bind it via gles_make_current() without EGL_BAD_ACCESS.
        eglMakeCurrent(ctx->display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }
    return 0;
}

static int32_t gles_resize_surface(SaltRendererContext *ctx, uint32_t width, uint32_t height) {
    if (ctx == NULL) {
        return -1;
    }
    ctx->width = width;
    ctx->height = height;
    if (ctx->window != NULL) {
        ANativeWindow_setBuffersGeometry(ctx->window, (int32_t)width, (int32_t)height, 0);
    }
    return 0;
}

static int32_t gles_make_current(SaltRendererContext *ctx) {
    if (ctx == NULL || ctx->display == EGL_NO_DISPLAY || ctx->surface == EGL_NO_SURFACE) {
        return -1;
    }
    return eglMakeCurrent(ctx->display, ctx->surface, ctx->surface, ctx->egl_ctx) ? 0 : -2;
}

static int32_t gles_swap_buffers(SaltRendererContext *ctx) {
    if (ctx == NULL || ctx->display == EGL_NO_DISPLAY || ctx->surface == EGL_NO_SURFACE) {
        return -1;
    }
    return eglSwapBuffers(ctx->display, ctx->surface) ? 0 : -2;
}

static int32_t gles_set_swap_interval(SaltRendererContext *ctx, int32_t interval) {
    if (ctx == NULL || ctx->display == EGL_NO_DISPLAY) {
        return -1;
    }
    ctx->swap_interval = interval;
    return eglSwapInterval(ctx->display, interval) ? 0 : -2;
}

static const void *gles_get_proc_address(SaltRendererContext *ctx, const char *proc_name) {
    if (proc_name == NULL || proc_name[0] == '\0') {
        return NULL;
    }
    const void *addr = (const void *)eglGetProcAddress(proc_name);
    if (addr == NULL && ctx != NULL && ctx->gles_dl != NULL) {
        addr = dlsym(ctx->gles_dl, proc_name);
    }
    return addr;
}

SALT_PLUGIN_EXPORT int32_t salt_renderer_plugin_init_v1(SaltRendererVTableV1 *out_vtable) {
    if (out_vtable == NULL) {
        return -1;
    }
    if (out_vtable->abi_version != SALT_RENDERER_ABI_VERSION) {
        return -2;
    }
    if (out_vtable->struct_size < sizeof(SaltRendererVTableV1)) {
        return -3;
    }

    out_vtable->query_info = gles_query_info;
    out_vtable->create_context = gles_create_context;
    out_vtable->destroy_context = gles_destroy_context;
    out_vtable->attach_surface = gles_attach_surface;
    out_vtable->resize_surface = gles_resize_surface;
    out_vtable->detach_surface = gles_detach_surface;
    out_vtable->make_current = gles_make_current;
    out_vtable->swap_buffers = gles_swap_buffers;
    out_vtable->set_swap_interval = gles_set_swap_interval;
    out_vtable->get_proc_address = gles_get_proc_address;
    return 0;
}
