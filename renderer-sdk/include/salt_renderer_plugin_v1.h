/*
 * Copyright (c) 2026 Xrezt-Hub. All rights reserved.
 * Proprietary and confidential. Unauthorized copying, distribution, or
 * modification of this file, via any medium, is strictly prohibited.
 *
 * SaltOS Launcher External Renderer Extension Plugin C-ABI (Version 1)
 */

#ifndef SALT_RENDERER_PLUGIN_V1_H
#define SALT_RENDERER_PLUGIN_V1_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define SALT_RENDERER_ABI_VERSION 1u
#define SALT_RENDERER_ENTRYPOINT_SYMBOL "salt_renderer_plugin_init_v1"

/* Capability bitflags matching core-native/src/plugin_abi.rs */
#define SALT_RENDERER_CAP_NONE                  ((uint64_t)0)
#define SALT_RENDERER_CAP_GLES_2_0              ((uint64_t)1u << 0)
#define SALT_RENDERER_CAP_GLES_3_0              ((uint64_t)1u << 1)
#define SALT_RENDERER_CAP_GLES_3_2              ((uint64_t)1u << 2)
#define SALT_RENDERER_CAP_DESKTOP_GL_COMPAT     ((uint64_t)1u << 3)
#define SALT_RENDERER_CAP_DESKTOP_GL_CORE_3_3   ((uint64_t)1u << 4)
#define SALT_RENDERER_CAP_DESKTOP_GL_CORE_4_5   ((uint64_t)1u << 5)
#define SALT_RENDERER_CAP_VULKAN_1_1            ((uint64_t)1u << 6)
#define SALT_RENDERER_CAP_VULKAN_1_3            ((uint64_t)1u << 7)
#define SALT_RENDERER_CAP_EGL_SURFACE_HOOK      ((uint64_t)1u << 8)
#define SALT_RENDERER_CAP_SWAP_INTERVAL_CONTROL ((uint64_t)1u << 9)
#define SALT_RENDERER_CAP_DEBUG_KHR_CALLBACK    ((uint64_t)1u << 10)

typedef struct SaltRendererContext SaltRendererContext;

typedef struct SaltRendererInfoV1 {
    uint32_t abi_version;
    uint32_t struct_size;
    const char *name;
    const char *vendor;
    const char *plugin_version;
    uint16_t max_gl_major;
    uint16_t max_gl_minor;
    uint16_t max_gles_major;
    uint16_t max_gles_minor;
    uint64_t capabilities;
} SaltRendererInfoV1;

typedef struct SaltHostCallbacksV1 {
    uint32_t abi_version;
    uint32_t struct_size;
    void (*log_fn)(int32_t level, const char *message);
} SaltHostCallbacksV1;

typedef struct SaltRendererVTableV1 {
    uint32_t abi_version;
    uint32_t struct_size;
    int32_t (*query_info)(SaltRendererInfoV1 *out_info);
    int32_t (*create_context)(const SaltHostCallbacksV1 *host, SaltRendererContext **out_ctx);
    void (*destroy_context)(SaltRendererContext *ctx);
    int32_t (*attach_surface)(SaltRendererContext *ctx, void *native_window, uint32_t width, uint32_t height);
    int32_t (*resize_surface)(SaltRendererContext *ctx, uint32_t width, uint32_t height);
    int32_t (*detach_surface)(SaltRendererContext *ctx);
    int32_t (*make_current)(SaltRendererContext *ctx);
    int32_t (*swap_buffers)(SaltRendererContext *ctx);
    int32_t (*set_swap_interval)(SaltRendererContext *ctx, int32_t interval);
    const void *(*get_proc_address)(SaltRendererContext *ctx, const char *proc_name);
} SaltRendererVTableV1;

typedef int32_t (*SaltRendererPluginInitV1Fn)(SaltRendererVTableV1 *out_vtable);

#if defined(__GNUC__) || defined(__clang__)
#define SALT_PLUGIN_EXPORT __attribute__((visibility("default")))
#else
#define SALT_PLUGIN_EXPORT
#endif

SALT_PLUGIN_EXPORT int32_t salt_renderer_plugin_init_v1(SaltRendererVTableV1 *out_vtable);

#ifdef __cplusplus
}
#endif

#endif /* SALT_RENDERER_PLUGIN_V1_H */
