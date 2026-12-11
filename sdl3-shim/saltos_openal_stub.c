// Copyright (c) 2026 Xrezt-Hub. All rights reserved.
// Proprietary and confidential. Unauthorized copying, distribution, or
// modification of this file, via any medium, is strictly prohibited.

// Clean-room permissive OpenAL 1.1 silent stub for SaltOS Launcher.
// Allows Minecraft's NativeLibrariesBootstrap & SoundEngine to initialize
// with zero LGPL/GPL native dependencies inside the APK.

#include <dlfcn.h>
#include <stdint.h>
#include <stddef.h>

#define SALT_EXPORT __attribute__((visibility("default")))

typedef int ALint;
typedef unsigned int ALuint;
typedef int ALenum;
typedef int ALsizei;
typedef float ALfloat;
typedef char ALboolean;
typedef char ALchar;
typedef void ALvoid;

typedef void ALCdevice;
typedef void ALCcontext;
typedef int ALCint;
typedef int ALCenum;
typedef int ALCsizei;
typedef char ALCboolean;
typedef char ALCchar;
typedef void ALCvoid;

static int g_dummy_device = 1;
static int g_dummy_context = 1;
static ALuint g_next_id = 1;

// ALC
SALT_EXPORT ALCdevice *alcOpenDevice(const ALCchar *devicename) { (void)devicename; return &g_dummy_device; }
SALT_EXPORT ALCboolean alcCloseDevice(ALCdevice *device) { (void)device; return 1; }
SALT_EXPORT ALCcontext *alcCreateContext(ALCdevice *device, const ALCint *attrlist) { (void)device; (void)attrlist; return &g_dummy_context; }
SALT_EXPORT ALCboolean alcMakeContextCurrent(ALCcontext *context) { (void)context; return 1; }
SALT_EXPORT void alcProcessContext(ALCcontext *context) { (void)context; }
SALT_EXPORT void alcSuspendContext(ALCcontext *context) { (void)context; }
SALT_EXPORT void alcDestroyContext(ALCcontext *context) { (void)context; }
SALT_EXPORT ALCcontext *alcGetCurrentContext(void) { return &g_dummy_context; }
SALT_EXPORT ALCdevice *alcGetContextsDevice(ALCcontext *context) { (void)context; return &g_dummy_device; }
SALT_EXPORT ALCenum alcGetError(ALCdevice *device) { (void)device; return 0; }
SALT_EXPORT ALCboolean alcIsExtensionPresent(ALCdevice *device, const ALCchar *extname) { (void)device; (void)extname; return 0; }
SALT_EXPORT void *alcGetProcAddress(ALCdevice *device, const ALCchar *funcname) {
    (void)device;
    return funcname ? dlsym(RTLD_DEFAULT, funcname) : NULL;
}
SALT_EXPORT ALCenum alcGetEnumValue(ALCdevice *device, const ALCchar *enumname) { (void)device; (void)enumname; return 0; }
SALT_EXPORT const ALCchar *alcGetString(ALCdevice *device, ALCenum param) {
    (void)device;
    if (param == 0x1005 || param == 0x1013) return "SaltOS Audio\0";
    return "";
}
SALT_EXPORT void alcGetIntegerv(ALCdevice *device, ALCenum param, ALCsizei size, ALCint *values) {
    (void)device;
    if (!values || size <= 0) return;
    if (param == 0x1000) values[0] = 1;      // ALC_MAJOR_VERSION
    else if (param == 0x1001) values[0] = 1; // ALC_MINOR_VERSION
    else if (param == 0x1010) values[0] = 256; // ALC_MONO_SOURCES
    else if (param == 0x1011) values[0] = 32;  // ALC_STEREO_SOURCES
    else values[0] = 0;
}

// AL
SALT_EXPORT ALenum alGetError(void) { return 0; }
SALT_EXPORT const ALchar *alGetString(ALenum param) {
    switch (param) {
        case 0xB001: return "Xrezt-Hub";
        case 0xB002: return "1.1 SaltOS";
        case 0xB003: return "SaltOS Silent Audio";
        default: return "";
    }
}
SALT_EXPORT ALint alGetInteger(ALenum param) { (void)param; return 0; }
SALT_EXPORT void alGetIntegerv(ALenum param, ALint *values) { (void)param; if (values) *values = 0; }
SALT_EXPORT ALboolean alIsExtensionPresent(const ALchar *extname) { (void)extname; return 0; }
SALT_EXPORT void *alGetProcAddress(const ALchar *fname) { return fname ? dlsym(RTLD_DEFAULT, fname) : NULL; }
SALT_EXPORT ALenum alGetEnumValue(const ALchar *ename) { (void)ename; return 0; }
SALT_EXPORT void alEnable(ALenum capability) { (void)capability; }
SALT_EXPORT void alDisable(ALenum capability) { (void)capability; }
SALT_EXPORT void alDistanceModel(ALenum distanceModel) { (void)distanceModel; }
SALT_EXPORT void alDopplerFactor(ALfloat value) { (void)value; }
SALT_EXPORT void alSpeedOfSound(ALfloat value) { (void)value; }

SALT_EXPORT void alListenerf(ALenum param, ALfloat value) { (void)param; (void)value; }
SALT_EXPORT void alListener3f(ALenum param, ALfloat v1, ALfloat v2, ALfloat v3) { (void)param; (void)v1; (void)v2; (void)v3; }
SALT_EXPORT void alListenerfv(ALenum param, const ALfloat *values) { (void)param; (void)values; }

SALT_EXPORT void alGenBuffers(ALsizei n, ALuint *buffers) {
    for (ALsizei i = 0; i < n; ++i) buffers[i] = g_next_id++;
}
SALT_EXPORT void alDeleteBuffers(ALsizei n, const ALuint *buffers) { (void)n; (void)buffers; }
SALT_EXPORT void alBufferData(ALuint buffer, ALenum format, const ALvoid *data, ALsizei size, ALsizei freq) {
    (void)buffer; (void)format; (void)data; (void)size; (void)freq;
}

SALT_EXPORT void alGenSources(ALsizei n, ALuint *sources) {
    for (ALsizei i = 0; i < n; ++i) sources[i] = g_next_id++;
}
SALT_EXPORT void alDeleteSources(ALsizei n, const ALuint *sources) { (void)n; (void)sources; }
SALT_EXPORT void alSourcei(ALuint source, ALenum param, ALint value) { (void)source; (void)param; (void)value; }
SALT_EXPORT void alSourcef(ALuint source, ALenum param, ALfloat value) { (void)source; (void)param; (void)value; }
SALT_EXPORT void alSource3f(ALuint source, ALenum param, ALfloat v1, ALfloat v2, ALfloat v3) { (void)source; (void)param; (void)v1; (void)v2; (void)v3; }
SALT_EXPORT void alSourcefv(ALuint source, ALenum param, const ALfloat *values) { (void)source; (void)param; (void)values; }
SALT_EXPORT void alGetSourcei(ALuint source, ALenum param, ALint *value) {
    (void)source;
    if (!value) return;
    if (param == 0x1010) *value = 0x1014; // AL_SOURCE_STATE -> AL_STOPPED
    else *value = 0;
}
SALT_EXPORT void alSourcePlay(ALuint source) { (void)source; }
SALT_EXPORT void alSourceStop(ALuint source) { (void)source; }
SALT_EXPORT void alSourcePause(ALuint source) { (void)source; }
SALT_EXPORT void alSourceQueueBuffers(ALuint source, ALsizei nb, const ALuint *buffers) { (void)source; (void)nb; (void)buffers; }
SALT_EXPORT void alSourceUnqueueBuffers(ALuint source, ALsizei nb, ALuint *buffers) { (void)source; (void)nb; (void)buffers; }
