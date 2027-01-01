#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/log.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "DOA-PS1", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "DOA-PS1", __VA_ARGS__)

#define RETRO_ENVIRONMENT_GET_CAN_DUPE 3
#define RETRO_ENVIRONMENT_SET_MESSAGE 6
#define RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY 9
#define RETRO_ENVIRONMENT_SET_PIXEL_FORMAT 10
#define RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS 11
#define RETRO_ENVIRONMENT_GET_VARIABLE 15
#define RETRO_ENVIRONMENT_SET_VARIABLES 16
#define RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE 17
#define RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME 18
#define RETRO_ENVIRONMENT_GET_LOG_INTERFACE 27
#define RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY 31
#define RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO 32
#define RETRO_ENVIRONMENT_SET_GEOMETRY 37
#define RETRO_ENVIRONMENT_GET_LANGUAGE 39
#define RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION 52

#define RETRO_PIXEL_FORMAT_0RGB1555 0
#define RETRO_PIXEL_FORMAT_XRGB8888 1
#define RETRO_PIXEL_FORMAT_RGB565   2

#define RETRO_DEVICE_JOYPAD 1
#define RETRO_DEVICE_ID_JOYPAD_MASK 256

struct retro_game_geometry {
    unsigned base_width;
    unsigned base_height;
    unsigned max_width;
    unsigned max_height;
    float aspect_ratio;
};

struct retro_system_timing {
    double fps;
    double sample_rate;
};

struct retro_system_av_info {
    struct retro_game_geometry geometry;
    struct retro_system_timing timing;
};

struct retro_game_info {
    const char *path;
    const void *data;
    size_t size;
    const char *meta;
};

struct retro_message {
    const char *msg;
    unsigned frames;
};

typedef bool (*retro_environment_t)(unsigned cmd, void *data);
typedef void (*retro_video_refresh_t)(const void *data, unsigned width, unsigned height, size_t pitch);
typedef void (*retro_audio_sample_t)(int16_t left, int16_t right);
typedef size_t (*retro_audio_sample_batch_t)(const int16_t *data, size_t frames);
typedef void (*retro_input_poll_t)(void);
typedef int16_t (*retro_input_state_t)(unsigned port, unsigned device, unsigned index, unsigned id);

static void *g_core = NULL;
static void (*fn_set_env)(retro_environment_t);
static void (*fn_set_video)(retro_video_refresh_t);
static void (*fn_set_audio)(retro_audio_sample_t);
static void (*fn_set_audio_batch)(retro_audio_sample_batch_t);
static void (*fn_set_input_poll)(retro_input_poll_t);
static void (*fn_set_input_state)(retro_input_state_t);
static void (*fn_init)(void);
static void (*fn_deinit)(void);
static void (*fn_get_av_info)(struct retro_system_av_info *);
static bool (*fn_load_game)(const struct retro_game_info *);
static void (*fn_unload_game)(void);
static void (*fn_run)(void);
static void (*fn_reset)(void);
static size_t (*fn_serialize_size)(void);
static bool (*fn_serialize)(void *data, size_t size);
static bool (*fn_unserialize)(const void *data, size_t size);

static pthread_mutex_t g_win_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_t g_thread;
static volatile bool g_running = false;
static volatile bool g_paused = false;
static volatile bool g_reset_req = false;
static volatile int32_t g_buttons = 0;

static ANativeWindow *g_window = NULL;
static char g_sys_dir[512];
static char g_save_dir[512];
static char g_game_path[1024];
static char g_state_path[1024];
static volatile int g_save_req = 0;

static int g_pix_fmt = RETRO_PIXEL_FORMAT_RGB565;
static double g_fps = 60.0;
static double g_sample_rate = 44100.0;
static unsigned g_win_w = 0, g_win_h = 0;

static JavaVM *g_jvm = NULL;
static jobject g_cb_obj = NULL;
static jmethodID g_mid_audio = NULL;
static jmethodID g_mid_init_audio = NULL;
static jshortArray g_audio_buf = NULL;
static int g_audio_cap = 0;
static JNIEnv *g_emu_env = NULL;

static void env_log(int level, const char *fmt, ...) {
    (void)level;
    va_list ap;
    va_start(ap, fmt);
    __android_log_vprint(ANDROID_LOG_INFO, "PCSX", fmt, ap);
    va_end(ap);
}

struct retro_log_callback { void (*log)(int level, const char *fmt, ...); };

static bool cb_env(unsigned cmd, void *data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
            *(bool *)data = true;
            return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            int fmt = *(const int *)data;
            if (fmt == RETRO_PIXEL_FORMAT_RGB565 ||
                fmt == RETRO_PIXEL_FORMAT_XRGB8888 ||
                fmt == RETRO_PIXEL_FORMAT_0RGB1555) {
                g_pix_fmt = fmt;
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
            *(const char **)data = g_sys_dir;
            return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            *(const char **)data = g_save_dir;
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
            *(bool *)data = false;
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE:
            return false;
        case RETRO_ENVIRONMENT_SET_VARIABLES:
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
            return true;
        case RETRO_ENVIRONMENT_SET_MESSAGE:
            if (data && ((const struct retro_message *)data)->msg) {
                LOGI("CORE: %s", ((const struct retro_message *)data)->msg);
            }
            return true;
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
            ((struct retro_log_callback *)data)->log = env_log;
            return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
            const struct retro_system_av_info *av = (const struct retro_system_av_info *)data;
            if (av->timing.fps > 10.0) g_fps = av->timing.fps;
            if (av->timing.sample_rate > 8000.0) {
                g_sample_rate = av->timing.sample_rate;
                if (g_emu_env && g_cb_obj && g_mid_init_audio) {
                    (*g_emu_env)->CallVoidMethod(g_emu_env, g_cb_obj, g_mid_init_audio, (jint)g_sample_rate);
                }
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_GEOMETRY:
            return true;
        case RETRO_ENVIRONMENT_GET_LANGUAGE:
            *(unsigned *)data = 0;
            return true;
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
            *(unsigned *)data = 0;
            return true;
        default:
            return false;
    }
}

static inline uint32_t rgb565_to_rgba(uint16_t p) {
    uint32_t r = ((p >> 11) & 0x1F); r = (r << 3) | (r >> 2);
    uint32_t g = ((p >> 5) & 0x3F);  g = (g << 2) | (g >> 4);
    uint32_t b = (p & 0x1F);         b = (b << 3) | (b >> 2);
    return 0xFF000000u | (b << 16) | (g << 8) | r;
}

static inline uint32_t xrgb8888_to_rgba(uint32_t p) {
    uint32_t r = (p >> 16) & 0xFFu;
    uint32_t g = (p >> 8) & 0xFFu;
    uint32_t b = p & 0xFFu;
    return 0xFF000000u | (b << 16) | (g << 8) | r;
}

static inline uint32_t rgb1555_to_rgba(uint16_t p) {
    uint32_t r = ((p >> 10) & 0x1F); r = (r << 3) | (r >> 2);
    uint32_t g = ((p >> 5) & 0x1F);  g = (g << 3) | (g >> 2);
    uint32_t b = (p & 0x1F);         b = (b << 3) | (b >> 2);
    return 0xFF000000u | (b << 16) | (g << 8) | r;
}

static void cb_video(const void *data, unsigned w, unsigned h, size_t pitch) {
    if (!data || w == 0 || h == 0) return;
    pthread_mutex_lock(&g_win_lock);
    if (!g_window) {
        pthread_mutex_unlock(&g_win_lock);
        return;
    }
    if (g_win_w != w || g_win_h != h) {
        ANativeWindow_setBuffersGeometry(g_window, (int32_t)w, (int32_t)h, WINDOW_FORMAT_RGBA_8888);
        g_win_w = w;
        g_win_h = h;
    }
    ANativeWindow_Buffer buf;
    if (ANativeWindow_lock(g_window, &buf, NULL) == 0) {
        uint32_t *dst = (uint32_t *)buf.bits;
        int dst_stride = buf.stride;
        unsigned copy_w = (w < (unsigned)buf.width) ? w : (unsigned)buf.width;
        unsigned copy_h = (h < (unsigned)buf.height) ? h : (unsigned)buf.height;
        const uint8_t *src = (const uint8_t *)data;
        for (unsigned y = 0; y < copy_h; y++) {
            uint32_t *drow = dst + (size_t)y * dst_stride;
            if (g_pix_fmt == RETRO_PIXEL_FORMAT_RGB565) {
                const uint16_t *srow = (const uint16_t *)(src + (size_t)y * pitch);
                for (unsigned x = 0; x < copy_w; x++) drow[x] = rgb565_to_rgba(srow[x]);
            } else if (g_pix_fmt == RETRO_PIXEL_FORMAT_XRGB8888) {
                const uint32_t *srow = (const uint32_t *)(src + (size_t)y * pitch);
                for (unsigned x = 0; x < copy_w; x++) drow[x] = xrgb8888_to_rgba(srow[x]);
            } else {
                const uint16_t *srow = (const uint16_t *)(src + (size_t)y * pitch);
                for (unsigned x = 0; x < copy_w; x++) drow[x] = rgb1555_to_rgba(srow[x]);
            }
        }
        ANativeWindow_unlockAndPost(g_window);
    }
    pthread_mutex_unlock(&g_win_lock);
}

static size_t cb_audio_batch(const int16_t *data, size_t frames) {
    if (!g_emu_env || !g_cb_obj || !g_mid_audio || frames == 0) return frames;
    int samples = (int)(frames * 2);
    if (samples > g_audio_cap) {
        if (g_audio_buf) (*g_emu_env)->DeleteGlobalRef(g_emu_env, g_audio_buf);
        jshortArray local = (*g_emu_env)->NewShortArray(g_emu_env, samples);
        g_audio_buf = (jshortArray)(*g_emu_env)->NewGlobalRef(g_emu_env, local);
        (*g_emu_env)->DeleteLocalRef(g_emu_env, local);
        g_audio_cap = samples;
    }
    (*g_emu_env)->SetShortArrayRegion(g_emu_env, g_audio_buf, 0, samples, data);
    (*g_emu_env)->CallVoidMethod(g_emu_env, g_cb_obj, g_mid_audio, g_audio_buf, (jint)samples);
    return frames;
}

static void cb_audio(int16_t l, int16_t r) {
    int16_t pair[2] = { l, r };
    cb_audio_batch(pair, 1);
}

static void cb_input_poll(void) {}

static int16_t cb_input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
    (void)index;
    if (port != 0 || device != RETRO_DEVICE_JOYPAD) return 0;
    int32_t mask = g_buttons;
    if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return (int16_t)(mask & 0xFFFF);
    if (id >= 16) return 0;
    return (mask & (1 << id)) ? 1 : 0;
}

static void do_save_state(void) {
    if (!fn_serialize_size || !fn_serialize) return;
    size_t sz = fn_serialize_size();
    if (sz == 0) return;
    void *buf = malloc(sz);
    if (!buf) return;
    if (fn_serialize(buf, sz)) {
        FILE *f = fopen(g_state_path, "wb");
        if (f) { fwrite(buf, 1, sz, f); fclose(f); LOGI("State saved (%zu bytes)", sz); }
    }
    free(buf);
}

static void do_load_state(void) {
    if (!fn_unserialize) return;
    FILE *f = fopen(g_state_path, "rb");
    if (!f) return;
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (sz > 0) {
        void *buf = malloc((size_t)sz);
        if (buf && fread(buf, 1, (size_t)sz, f) == (size_t)sz) {
            fn_unserialize(buf, (size_t)sz);
            LOGI("State loaded (%ld bytes)", sz);
        }
        free(buf);
    }
    fclose(f);
}

static void *emu_loop(void *arg) {
    (void)arg;
    (*g_jvm)->AttachCurrentThread(g_jvm, &g_emu_env, NULL);
    struct retro_system_av_info av;
    memset(&av, 0, sizeof(av));
    fn_get_av_info(&av);
    if (av.timing.fps > 10.0) g_fps = av.timing.fps;
    if (av.timing.sample_rate > 8000.0) g_sample_rate = av.timing.sample_rate;
    if (g_cb_obj && g_mid_init_audio) {
        (*g_emu_env)->CallVoidMethod(g_emu_env, g_cb_obj, g_mid_init_audio, (jint)g_sample_rate);
    }
    while (g_running) {
        if (g_paused) { usleep(16000); continue; }
        if (g_reset_req) { g_reset_req = false; fn_reset(); }
        if (g_save_req == 1) { g_save_req = 0; do_save_state(); }
        if (g_save_req == 2) { g_save_req = 0; do_load_state(); }
        fn_run();
    }
    if (g_audio_buf) {
        (*g_emu_env)->DeleteGlobalRef(g_emu_env, g_audio_buf);
        g_audio_buf = NULL;
        g_audio_cap = 0;
    }
    (*g_jvm)->DetachCurrentThread(g_jvm);
    g_emu_env = NULL;
    return NULL;
}

#define LOAD_SYM(dst, name) do { *(void **)(&dst) = dlsym(g_core, name); if (!(dst)) { LOGE("Missing %s", name); dlclose(g_core); g_core = NULL; return JNI_FALSE; } } while (0)

JNIEXPORT jboolean JNICALL
Java_com_doa_ps1_RetroBridge_start(JNIEnv *env, jobject thiz,
    jstring corePath, jstring gamePath, jstring sysDir, jstring saveDir) {
    if (g_running) return JNI_TRUE;
    (*env)->GetJavaVM(env, &g_jvm);
    if (g_cb_obj) (*env)->DeleteGlobalRef(env, g_cb_obj);
    g_cb_obj = (*env)->NewGlobalRef(env, thiz);
    jclass cls = (*env)->GetObjectClass(env, thiz);
    g_mid_init_audio = (*env)->GetMethodID(env, cls, "initAudio", "(I)V");
    g_mid_audio = (*env)->GetMethodID(env, cls, "writeAudio", "([SI)V");

    char c_core_buf[1024];
    const char *c_core = (*env)->GetStringUTFChars(env, corePath, NULL);
    const char *c_game = (*env)->GetStringUTFChars(env, gamePath, NULL);
    const char *c_sys  = (*env)->GetStringUTFChars(env, sysDir, NULL);
    const char *c_save = (*env)->GetStringUTFChars(env, saveDir, NULL);
    snprintf(c_core_buf, sizeof(c_core_buf), "%s", c_core);
    snprintf(g_sys_dir, sizeof(g_sys_dir), "%s", c_sys);
    snprintf(g_save_dir, sizeof(g_save_dir), "%s", c_save);
    snprintf(g_game_path, sizeof(g_game_path), "%s", c_game);
    snprintf(g_state_path, sizeof(g_state_path), "%s/doa_quick.state", c_save);
    (*env)->ReleaseStringUTFChars(env, corePath, c_core);
    (*env)->ReleaseStringUTFChars(env, gamePath, c_game);
    (*env)->ReleaseStringUTFChars(env, sysDir, c_sys);
    (*env)->ReleaseStringUTFChars(env, saveDir, c_save);

    g_core = dlopen(c_core_buf, RTLD_LAZY);
    if (!g_core) {
        LOGE("dlopen failed: %s", dlerror());
        return JNI_FALSE;
    }

    LOAD_SYM(fn_set_env, "retro_set_environment");
    LOAD_SYM(fn_set_video, "retro_set_video_refresh");
    LOAD_SYM(fn_set_audio, "retro_set_audio_sample");
    LOAD_SYM(fn_set_audio_batch, "retro_set_audio_sample_batch");
    LOAD_SYM(fn_set_input_poll, "retro_set_input_poll");
    LOAD_SYM(fn_set_input_state, "retro_set_input_state");
    LOAD_SYM(fn_init, "retro_init");
    LOAD_SYM(fn_deinit, "retro_deinit");
    LOAD_SYM(fn_get_av_info, "retro_get_system_av_info");
    LOAD_SYM(fn_load_game, "retro_load_game");
    LOAD_SYM(fn_unload_game, "retro_unload_game");
    LOAD_SYM(fn_run, "retro_run");
    LOAD_SYM(fn_reset, "retro_reset");
    LOAD_SYM(fn_serialize_size, "retro_serialize_size");
    LOAD_SYM(fn_serialize, "retro_serialize");
    LOAD_SYM(fn_unserialize, "retro_unserialize");

    fn_set_env(cb_env);
    fn_set_video(cb_video);
    fn_set_audio(cb_audio);
    fn_set_audio_batch(cb_audio_batch);
    fn_set_input_poll(cb_input_poll);
    fn_set_input_state(cb_input_state);
    fn_init();

    struct retro_game_info info;
    memset(&info, 0, sizeof(info));
    info.path = g_game_path;
    bool ok = fn_load_game(&info);

    if (!ok) {
        LOGE("retro_load_game failed for %s", g_game_path);
        fn_deinit();
        dlclose(g_core);
        g_core = NULL;
        return JNI_FALSE;
    }

    g_running = true;
    g_paused = false;
    pthread_create(&g_thread, NULL, emu_loop, NULL);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setSurface(JNIEnv *env, jobject thiz, jobject surface) {
    (void)thiz;
    pthread_mutex_lock(&g_win_lock);
    if (g_window) { ANativeWindow_release(g_window); g_window = NULL; }
    if (surface) { g_window = ANativeWindow_fromSurface(env, surface); }
    g_win_w = 0; g_win_h = 0;
    pthread_mutex_unlock(&g_win_lock);
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setButtons(JNIEnv *env, jobject thiz, jint mask) {
    (void)env; (void)thiz;
    g_buttons = (int32_t)mask;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setPaused(JNIEnv *env, jobject thiz, jboolean paused) {
    (void)env; (void)thiz;
    g_paused = paused ? true : false;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_reset(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    g_reset_req = true;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_saveState(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    g_save_req = 1;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_loadState(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    g_save_req = 2;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_stop(JNIEnv *env, jobject thiz) {
    (void)thiz;
    if (!g_running) return;
    g_running = false;
    pthread_join(g_thread, NULL);
    if (fn_unload_game) fn_unload_game();
    if (fn_deinit) fn_deinit();
    if (g_core) { dlclose(g_core); g_core = NULL; }
    if (g_cb_obj) { (*env)->DeleteGlobalRef(env, g_cb_obj); g_cb_obj = NULL; }
}
