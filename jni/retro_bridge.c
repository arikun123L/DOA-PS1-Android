#include <dlfcn.h>
#include <pthread.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <zlib.h>
#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include "vk_video.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "DOA-PS1", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "DOA-PS1", __VA_ARGS__)

#define HW_CONTEXT_GLES3 4
#define HW_FRAME_VALID ((const void *)-1)

struct game_geometry { unsigned base_width, base_height, max_width, max_height; float aspect_ratio; };
struct system_timing { double fps, sample_rate; };
struct av_info_t { struct game_geometry geometry; struct system_timing timing; };
struct game_info_t { const char *path; const void *data; size_t size; const char *meta; };
struct message_t { const char *msg; unsigned frames; };
struct variable_t { const char *key; const char *value; };
struct log_cb_t { void (*log)(int level, const char *fmt, ...); };

typedef void (*proc_t)(void);
struct hw_render_t {
    int context_type;
    void (*context_reset)(void);
    uintptr_t (*get_current_framebuffer)(void);
    proc_t (*get_proc_address)(const char *sym);
    bool depth, stencil, bottom_left_origin;
    unsigned version_major, version_minor;
    bool cache_context;
    void (*context_destroy)(void);
    bool debug_context;
};

typedef bool (*env_cb_t)(unsigned, void *);
typedef void (*video_cb_t)(const void *, unsigned, unsigned, size_t);
typedef void (*audio_cb_t)(int16_t, int16_t);
typedef size_t (*audio_batch_cb_t)(const int16_t *, size_t);
typedef void (*poll_cb_t)(void);
typedef int16_t (*state_cb_t)(unsigned, unsigned, unsigned, unsigned);

static void *g_core;
static void (*fn_set_env)(env_cb_t);
static void (*fn_set_video)(video_cb_t);
static void (*fn_set_audio)(audio_cb_t);
static void (*fn_set_audio_batch)(audio_batch_cb_t);
static void (*fn_set_input_poll)(poll_cb_t);
static void (*fn_set_input_state)(state_cb_t);
static void (*fn_init)(void);
static void (*fn_deinit)(void);
static void (*fn_get_av_info)(struct av_info_t *);
static bool (*fn_load_game)(const struct game_info_t *);
static void (*fn_unload_game)(void);
static void (*fn_run)(void);
static void (*fn_reset)(void);
static size_t (*fn_serialize_size)(void);
static bool (*fn_serialize)(void *, size_t);
static bool (*fn_unserialize)(const void *, size_t);

static void (*fn_cheat_reset)(void);
static void (*fn_cheat_set)(unsigned, bool, const char *);

/* Cheat aktif: diisi thread UI, diterapkan thread emulator */
#define MAX_CHEATS 64
#define CHEAT_LEN 1024
static char g_cheats[MAX_CHEATS][CHEAT_LEN];
static int g_cheat_count;
static bool g_cheat_dirty;
static pthread_mutex_t g_cheat_lock = PTHREAD_MUTEX_INITIALIZER;

static void (*fn_set_port)(unsigned, unsigned);

/* Netplay lockstep: yang dikirim hanya tombol, host = P1, tamu = P2 */
#define NET_MAX_DELAY 20 /* jeda input dalam frame */
#define NET_MAGIC 0x444F4133u
static int g_net_delay = 6;
static unsigned g_net_stalls;
static long g_net_worst;
static int g_net_fd = -1;
static bool g_net_host;
static volatile int g_net_status; /* 0 mati, 1 menyambung, 2 aktif, -1 putus */
static int32_t g_net_input[2], g_net_queue[NET_MAX_DELAY];
static unsigned g_net_frame;
static pthread_mutex_t g_net_lock = PTHREAD_MUTEX_INITIALIZER;

static void *(*fn_mem_data)(unsigned);
static size_t (*fn_mem_size)(unsigned);

/* Memory card (SAVE_RAM libretro): frontend yang wajib menyimpannya ke file */
#define MEM_SAVE_RAM 0
static uint8_t *g_sram_copy; /* isi terakhir yang sudah tersimpan */
static size_t g_sram_size;
static bool g_sram_locked;   /* tamu mabar memakai card host, jangan ditimpa */

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_cond = PTHREAD_COND_INITIALIZER;
static pthread_t g_thread;
static volatile bool g_running, g_paused, g_reset_req;
static volatile int32_t g_buttons;
static volatile int g_save_req;
static volatile int g_frames;
static int g_load_result; /* 0 menunggu, 1 sukses, -1 gagal */
static char g_ram_path[1024];
static volatile bool g_ram_req;

static ANativeWindow *g_window;
static unsigned g_surface_gen, g_applied_gen;

static char g_core_path[1024], g_game_path[1024], g_state_path[1024];
static char g_sys_dir[512], g_save_dir[512];
static int g_pix_fmt; /* default libretro: 0RGB1555 */

static EGLDisplay g_dpy = EGL_NO_DISPLAY;
static EGLConfig g_cfg;
static EGLContext g_ctx = EGL_NO_CONTEXT;
static EGLSurface g_pbuf = EGL_NO_SURFACE, g_surf = EGL_NO_SURFACE;

static struct hw_render_t g_hw;
static bool g_use_hw;
static bool g_vk; /* core Beetle PSX HW memakai Vulkan */

static const char *state_name(void) {
    if (strstr(g_core_path, "swanstation")) return "doa_swan";
    return g_vk ? "doa_beetle" : "doa_quick";
}
static GLuint g_fbo, g_fbo_tex, g_fbo_depth, g_sw_fbo, g_sw_tex;
static unsigned g_fbo_w, g_fbo_h, g_sw_w, g_sw_h;
static uint32_t *g_sw_buf;

static JavaVM *g_jvm;
static jobject g_cb_obj;
static jmethodID g_mid_audio, g_mid_init_audio;
static jshortArray g_audio_buf;
static int g_audio_cap;
static JNIEnv *g_emu_env;

/* ---------- Core options ---------- */
struct core_opt { char key[64], val[64], ret[64]; };
static struct core_opt g_opts[64] = {
    {"swanstation_GPU_Renderer", "OpenGL", ""},
    {"swanstation_GPU_ResolutionScale", "2", ""},
    {"swanstation_GPU_TextureFilter", "Nearest", ""},
    {"swanstation_GPU_WidescreenHack", "false", ""},
    {"swanstation_GPU_PGXPEnable", "false", ""},
};
static int g_opt_count = 5;
static bool g_opt_dirty;
static bool g_linear = true;
static pthread_mutex_t g_opt_lock = PTHREAD_MUTEX_INITIALIZER;

static void set_option(const char *key, const char *val) {
    pthread_mutex_lock(&g_opt_lock);
    if (strcmp(key, "doa_filter") == 0) {
        g_linear = strcmp(val, "linear") == 0;
    } else {
        int i = 0;
        while (i < g_opt_count && strcmp(g_opts[i].key, key) != 0) i++;
        if (i < 64) {
            if (i == g_opt_count) g_opt_count++;
            snprintf(g_opts[i].key, sizeof(g_opts[i].key), "%s", key);
            snprintf(g_opts[i].val, sizeof(g_opts[i].val), "%s", val);
            g_opt_dirty = true;
        }
    }
    pthread_mutex_unlock(&g_opt_lock);
}

static bool get_option(struct variable_t *var) {
    bool found = false;
    var->value = NULL;
    pthread_mutex_lock(&g_opt_lock);
    for (int i = 0; i < g_opt_count; i++) {
        if (var->key && strcmp(g_opts[i].key, var->key) == 0) {
            memcpy(g_opts[i].ret, g_opts[i].val, sizeof(g_opts[i].ret));
            var->value = g_opts[i].ret;
            found = true;
            break;
        }
    }
    pthread_mutex_unlock(&g_opt_lock);
    return found;
}

/* ---------- Video (EGL / GLES3) ---------- */
static uintptr_t hw_get_framebuffer(void) { return g_fbo; }

static proc_t hw_get_proc(const char *sym) {
    proc_t p = (proc_t)eglGetProcAddress(sym);
    if (!p) *(void **)(&p) = dlsym(RTLD_DEFAULT, sym);
    return p;
}

static bool egl_init(void) {
    const EGLint cfg_attr[] = {
        EGL_RENDERABLE_TYPE, 0x0040, /* ES3 */
        EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_NONE };
    const EGLint ctx_attr[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    const EGLint pb_attr[] = { EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE };
    EGLint n = 0;
    g_dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (!eglInitialize(g_dpy, NULL, NULL)) return false;
    if (!eglChooseConfig(g_dpy, cfg_attr, &g_cfg, 1, &n) || n < 1) return false;
    g_ctx = eglCreateContext(g_dpy, g_cfg, EGL_NO_CONTEXT, ctx_attr);
    g_pbuf = eglCreatePbufferSurface(g_dpy, g_cfg, pb_attr);
    if (g_ctx == EGL_NO_CONTEXT || g_pbuf == EGL_NO_SURFACE) return false;
    return eglMakeCurrent(g_dpy, g_pbuf, g_pbuf, g_ctx);
}

static void update_surface(void) {
    pthread_mutex_lock(&g_lock);
    if (g_applied_gen != g_surface_gen) {
        if (g_vk) {
            vk_set_window(g_window);
            g_applied_gen = g_surface_gen;
            pthread_cond_broadcast(&g_cond);
            pthread_mutex_unlock(&g_lock);
            return;
        }
        eglMakeCurrent(g_dpy, g_pbuf, g_pbuf, g_ctx);
        if (g_surf != EGL_NO_SURFACE) eglDestroySurface(g_dpy, g_surf);
        g_surf = EGL_NO_SURFACE;
        if (g_window) {
            EGLint vid = 0;
            eglGetConfigAttrib(g_dpy, g_cfg, EGL_NATIVE_VISUAL_ID, &vid);
            ANativeWindow_setBuffersGeometry(g_window, 0, 0, vid);
            g_surf = eglCreateWindowSurface(g_dpy, g_cfg, g_window, NULL);
            if (g_surf != EGL_NO_SURFACE) {
                eglMakeCurrent(g_dpy, g_surf, g_surf, g_ctx);
                eglSwapInterval(g_dpy, 0); /* tempo diatur audio */
            }
        }
        g_applied_gen = g_surface_gen;
        pthread_cond_broadcast(&g_cond);
    }
    pthread_mutex_unlock(&g_lock);
}

static void resize_fbo(unsigned w, unsigned h) {
    if (w == 0 || h == 0 || (w <= g_fbo_w && h <= g_fbo_h)) return;
    if (w > g_fbo_w) g_fbo_w = w;
    if (h > g_fbo_h) g_fbo_h = h;
    if (!g_fbo) glGenFramebuffers(1, &g_fbo);
    if (g_fbo_tex) glDeleteTextures(1, &g_fbo_tex);
    if (g_fbo_depth) glDeleteRenderbuffers(1, &g_fbo_depth);
    glGenTextures(1, &g_fbo_tex);
    glBindTexture(GL_TEXTURE_2D, g_fbo_tex);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, g_fbo_w, g_fbo_h);
    glGenRenderbuffers(1, &g_fbo_depth);
    glBindRenderbuffer(GL_RENDERBUFFER, g_fbo_depth);
    glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, g_fbo_w, g_fbo_h);
    glBindFramebuffer(GL_FRAMEBUFFER, g_fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, g_fbo_tex, 0);
    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, g_fbo_depth);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) LOGE("FBO tidak lengkap");
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

static void present(GLuint src, unsigned w, unsigned h, bool flip) {
    EGLint sw = 0, sh = 0;
    eglQuerySurface(g_dpy, g_surf, EGL_WIDTH, &sw);
    eglQuerySurface(g_dpy, g_surf, EGL_HEIGHT, &sh);
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, src);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
    glBlitFramebuffer(0, 0, w, h, 0, flip ? sh : 0, sw, flip ? 0 : sh,
                      GL_COLOR_BUFFER_BIT, g_linear ? GL_LINEAR : GL_NEAREST);
    eglSwapBuffers(g_dpy, g_surf);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

static uint32_t to_rgba(uint32_t p) {
    uint32_t r, g, b;
    if (g_pix_fmt == 1) { /* XRGB8888 */
        r = (p >> 16) & 255; g = (p >> 8) & 255; b = p & 255;
    } else if (g_pix_fmt == 2) { /* RGB565 */
        r = (p >> 11) & 31; g = (p >> 5) & 63; b = p & 31;
        r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
    } else {
        r = (p >> 10) & 31; g = (p >> 5) & 31; b = p & 31;
        r = (r << 3) | (r >> 2); g = (g << 3) | (g >> 2); b = (b << 3) | (b >> 2);
    }
    return 0xFF000000u | (b << 16) | (g << 8) | r;
}

static void cb_video(const void *data, unsigned w, unsigned h, size_t pitch) {
    if (g_vk) {
        vk_frame(data == HW_FRAME_VALID, w, h);
        return;
    }
    if (!data || !w || !h || g_surf == EGL_NO_SURFACE) return;
    if (data == HW_FRAME_VALID) {
        present(g_fbo, w, h, !g_hw.bottom_left_origin);
        return;
    }
    if (w != g_sw_w || h != g_sw_h) {
        uint32_t *nb = (uint32_t *)realloc(g_sw_buf, (size_t)w * h * 4);
        if (!nb) return;
        g_sw_buf = nb;
        if (g_sw_tex) glDeleteTextures(1, &g_sw_tex);
        glGenTextures(1, &g_sw_tex);
        glBindTexture(GL_TEXTURE_2D, g_sw_tex);
        glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, w, h);
        if (!g_sw_fbo) glGenFramebuffers(1, &g_sw_fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, g_sw_fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, g_sw_tex, 0);
        g_sw_w = w;
        g_sw_h = h;
    }
    for (unsigned y = 0; y < h; y++) {
        const uint8_t *row = (const uint8_t *)data + (size_t)y * pitch;
        for (unsigned x = 0; x < w; x++) {
            uint32_t p = g_pix_fmt == 1 ? ((const uint32_t *)row)[x] : ((const uint16_t *)row)[x];
            g_sw_buf[(size_t)y * w + x] = to_rgba(p);
        }
    }
    glBindTexture(GL_TEXTURE_2D, g_sw_tex);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, g_sw_buf);
    present(g_sw_fbo, w, h, true);
}

/* ---------- Environment, audio, input ---------- */
static void env_log(int level, const char *fmt, ...) {
    (void)level;
    va_list ap;
    va_start(ap, fmt);
    __android_log_vprint(ANDROID_LOG_INFO, "CORE", fmt, ap);
    va_end(ap);
}

static void send_audio_rate(double rate) {
    if (rate > 8000.0 && g_emu_env && g_cb_obj && g_mid_init_audio)
        (*g_emu_env)->CallVoidMethod(g_emu_env, g_cb_obj, g_mid_init_audio, (jint)rate);
}

static bool cb_env(unsigned cmd, void *data) {
    if (g_vk && vk_env(cmd, data)) return true;
    switch (cmd) {
        case 3: *(bool *)data = true; return true;                  /* CAN_DUPE */
        case 6:                                                     /* SET_MESSAGE */
            if (data && ((struct message_t *)data)->msg) LOGI("%s", ((struct message_t *)data)->msg);
            return true;
        case 9: *(const char **)data = g_sys_dir; return true;      /* SYSTEM_DIR */
        case 10: {                                                  /* PIXEL_FORMAT */
            int fmt = *(const int *)data;
            if (fmt < 0 || fmt > 2) return false;
            g_pix_fmt = fmt;
            return true;
        }
        case 11: case 18: return true;
        case 16: {                                                  /* SET_VARIABLES */
            /* Catat nama opsi widescreen yang benar-benar dipakai core */
            const struct variable_t *v = (const struct variable_t *)data;
            for (; v && v->key; v++) {
                if (strstr(v->key, "widescreen") || strstr(v->key, "aspect"))
                    LOGE("opsi: %s = %s", v->key, v->value ? v->value : "");
            }
            return true;
        }
        case 14: {                                                  /* SET_HW_RENDER */
            struct hw_render_t *hw = (struct hw_render_t *)data;
            if (hw->context_type != HW_CONTEXT_GLES3 &&
                !(hw->context_type == 5 && hw->version_major == 3)) return false;
            hw->get_current_framebuffer = hw_get_framebuffer;
            hw->get_proc_address = hw_get_proc;
            g_hw = *hw;
            g_use_hw = true;
            return true;
        }
        case 15: return get_option((struct variable_t *)data);      /* GET_VARIABLE */
        case 17:                                                    /* VARIABLE_UPDATE */
            pthread_mutex_lock(&g_opt_lock);
            *(bool *)data = g_opt_dirty;
            g_opt_dirty = false;
            pthread_mutex_unlock(&g_opt_lock);
            return true;
        case 27: ((struct log_cb_t *)data)->log = env_log; return true;
        case 31: *(const char **)data = g_save_dir; return true;    /* SAVE_DIR */
        case 32: {                                                  /* SET_SYSTEM_AV_INFO */
            const struct av_info_t *av = (const struct av_info_t *)data;
            if (g_use_hw) resize_fbo(av->geometry.max_width, av->geometry.max_height);
            send_audio_rate(av->timing.sample_rate);
            return true;
        }
        case 37: return true;                                       /* SET_GEOMETRY */
        case 39: *(unsigned *)data = 0; return true;                /* LANGUAGE */
        case 52: *(unsigned *)data = 0; return true;                /* OPTIONS_VERSION */
        case 56: *(unsigned *)data = HW_CONTEXT_GLES3; return true; /* PREFERRED_HW */
        default: return false;
    }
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
    if (device != 1 || port > 1) return 0;
    int32_t buttons;
    if (g_net_status == 2) buttons = g_net_input[port];
    else if (port == 0) buttons = g_buttons;
    else return 0;
    if (id == 256) return (int16_t)(buttons & 0xFFFF);
    return id < 16 ? (buttons >> id) & 1 : 0;
}

/* ---------- Save state ---------- */
static void do_save_state(void) {
    size_t sz = fn_serialize_size();
    void *buf = sz ? malloc(sz) : NULL;
    if (buf && fn_serialize(buf, sz)) {
        FILE *f = fopen(g_state_path, "wb");
        if (f) { fwrite(buf, 1, sz, f); fclose(f); }
    }
    free(buf);
}

static void do_load_state(void) {
    FILE *f = fopen(g_state_path, "rb");
    if (!f) return;
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    fseek(f, 0, SEEK_SET);
    void *buf = sz > 0 ? malloc((size_t)sz) : NULL;
    if (buf && fread(buf, 1, (size_t)sz, f) == (size_t)sz) fn_unserialize(buf, (size_t)sz);
    free(buf);
    fclose(f);
}

/* ---------- Cheat ---------- */
static void apply_cheats(void) {
    pthread_mutex_lock(&g_cheat_lock);
    if (g_cheat_dirty) {
        fn_cheat_reset();
        for (int i = 0; i < g_cheat_count; i++) fn_cheat_set((unsigned)i, true, g_cheats[i]);
        g_cheat_dirty = false;
    }
    pthread_mutex_unlock(&g_cheat_lock);
}

/* ---------- Memory card ---------- */
static void sram_path(char *out, size_t n) {
    snprintf(out, n, "%s/%s", g_save_dir, g_vk ? "memcard_beetle.srm" : "memcard.srm");
}

static void sram_load(void) {
    g_sram_locked = false;
    g_sram_size = fn_mem_size(MEM_SAVE_RAM);
    uint8_t *ram = fn_mem_data(MEM_SAVE_RAM);
    if (!ram || !g_sram_size) {
        g_sram_size = 0;
        LOGI("memcard: core tidak memberi SAVE_RAM");
        return;
    }
    char path[1100];
    sram_path(path, sizeof(path));
    FILE *f = fopen(path, "rb");
    if (f) {
        uint8_t *buf = malloc(g_sram_size);
        if (buf && fread(buf, 1, g_sram_size, f) == g_sram_size) memcpy(ram, buf, g_sram_size);
        free(buf);
        fclose(f);
        LOGI("memcard: dimuat dari %s", path);
    }
    g_sram_copy = malloc(g_sram_size);
    if (g_sram_copy) memcpy(g_sram_copy, ram, g_sram_size);
}

/* Tulis hanya kalau berubah; lewat file sementara supaya tidak rusak */
static void sram_flush(void) {
    if (!g_sram_size || !g_sram_copy || g_sram_locked) return;
    uint8_t *ram = fn_mem_data(MEM_SAVE_RAM);
    if (!ram || memcmp(ram, g_sram_copy, g_sram_size) == 0) return;
    char path[1100], tmp[1110];
    sram_path(path, sizeof(path));
    snprintf(tmp, sizeof(tmp), "%s.tmp", path);
    FILE *f = fopen(tmp, "wb");
    if (!f) return;
    bool ok = fwrite(ram, 1, g_sram_size, f) == g_sram_size;
    ok = fclose(f) == 0 && ok;
    if (ok && rename(tmp, path) == 0) {
        memcpy(g_sram_copy, ram, g_sram_size);
        LOGI("memcard: tersimpan");
    }
}

/* ---------- Netplay ---------- */
static bool net_io(void *buf, size_t len, bool sending) {
    char *p = buf;
    while (len) {
        ssize_t n = sending ? send(g_net_fd, p, len, MSG_NOSIGNAL) : recv(g_net_fd, p, len, 0);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        p += n;
        len -= (size_t)n;
    }
    return true;
}

static void net_end(int status) {
    pthread_mutex_lock(&g_net_lock);
    if (g_net_fd >= 0) close(g_net_fd);
    g_net_fd = -1;
    g_net_status = status;
    pthread_mutex_unlock(&g_net_lock);
}

static long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000L + t.tv_nsec / 1000000;
}

/* Host mengirim save state (dikompres) supaya kedua HP mulai dari titik yang sama */
static bool net_sync_state(void) {
    uint32_t size = (uint32_t)fn_serialize_size();
    uint32_t head[3] = { NET_MAGIC, size, 0 };
    uint8_t *raw = malloc(size);
    uLongf packed_len = compressBound(size);
    uint8_t *packed = malloc(packed_len);
    uint8_t ack = 0;
    bool ok = raw && packed;
    long start = now_ms();
    if (ok && g_net_host) {
        ok = fn_serialize(raw, size) && compress2(packed, &packed_len, raw, size, 1) == Z_OK;
        head[2] = (uint32_t)packed_len;
        LOGI("net: kirim state %u byte (asli %u)", head[2], size);
        ok = ok && net_io(head, sizeof(head), true) && net_io(packed, head[2], true)
                && net_io(&ack, 1, false) && ack == 1
                /* Host ikut memuat state yang sama agar kondisinya identik */
                && fn_unserialize(raw, size);
    } else if (ok) {
        uint32_t got[3];
        ok = net_io(got, sizeof(got), false) && got[0] == NET_MAGIC && got[1] == size
                && got[2] <= packed_len && net_io(packed, got[2], false);
        uLongf raw_len = size;
        ok = ok && uncompress(raw, &raw_len, packed, got[2]) == Z_OK && raw_len == size
                && fn_unserialize(raw, size);
        ack = ok ? 1 : 0;
        ok = net_io(&ack, 1, true) && ok;
    }
    LOGI("net: sinkron %s dalam %ld ms", ok ? "sukses" : "GAGAL", now_ms() - start);
    free(raw);
    free(packed);
    return ok;
}

/* Ukur ping; kalau host memilih otomatis (0), delay dihitung dari ping */
static bool net_handshake(void) {
    if (!net_sync_state()) return false;
    uint8_t byte = 0;
    int32_t delay = g_net_delay;
    if (g_net_host) {
        long best = 100000;
        for (int i = 0; i < 5; i++) {
            long t = now_ms();
            if (!net_io(&byte, 1, true) || !net_io(&byte, 1, false)) return false;
            if (now_ms() - t < best) best = now_ms() - t;
        }
        if (delay == 0) delay = (int32_t)(best / 2 / 16) + 3;
        if (delay > NET_MAX_DELAY) delay = NET_MAX_DELAY;
        LOGI("net: ping %ld ms, delay %d frame", best, (int)delay);
        if (!net_io(&delay, sizeof(delay), true)) return false;
    } else {
        for (int i = 0; i < 5; i++) {
            if (!net_io(&byte, 1, false) || !net_io(&byte, 1, true)) return false;
        }
        if (!net_io(&delay, sizeof(delay), false) || delay < 1 || delay > NET_MAX_DELAY) return false;
    }
    g_net_delay = delay;
    return true;
}

static bool net_exchange(void) {
    int32_t local = g_buttons, remote = 0;
    unsigned slot = g_net_frame % (unsigned)g_net_delay;
    int32_t mine = g_net_queue[slot];
    g_net_queue[slot] = local;
    if (!net_io(&local, sizeof(local), true)) return false;
    /* Beberapa frame pertama (sebanyak delay) kosong di kedua sisi */
    if (g_net_frame >= (unsigned)g_net_delay) {
        struct timespec a, b;
        clock_gettime(CLOCK_MONOTONIC, &a);
        if (!net_io(&remote, sizeof(remote), false)) return false;
        clock_gettime(CLOCK_MONOTONIC, &b);
        long ms = (b.tv_sec - a.tv_sec) * 1000 + (b.tv_nsec - a.tv_nsec) / 1000000;
        if (ms > 16) g_net_stalls++;
        if (ms > g_net_worst) g_net_worst = ms;
    }
    if (g_net_frame && g_net_frame % 600 == 0) {
        LOGI("net: delay=%d macet=%u/600 terlama=%ld ms", g_net_delay, g_net_stalls, g_net_worst);
        g_net_stalls = 0;
        g_net_worst = 0;
    }
    g_net_input[g_net_host ? 0 : 1] = mine;
    g_net_input[g_net_host ? 1 : 0] = remote;
    g_net_frame++;
    return true;
}

static void net_step(void) {
    if (g_net_status == 1) {
        if (!g_net_host) {
            sram_flush();
            g_sram_locked = true;
        }
        if (!net_handshake()) { net_end(-1); return; }
        memset(g_net_queue, 0, sizeof(g_net_queue));
        g_net_frame = 0;
        g_net_stalls = 0;
        g_net_worst = 0;
        fn_set_port(1, 1); /* stik kedua */
        g_net_status = 2;
    }
    if (g_net_status == 2 && !net_exchange()) net_end(-1);
}

/* ---------- Thread emulasi ---------- */
/* Salin RAM PS1 (2 MB) ke file. Ditulis ke .tmp dulu supaya Java tidak membaca setengah jadi. */
static void do_dump_ram(void) {
    const void *ram = fn_mem_data(2); /* RETRO_MEMORY_SYSTEM_RAM */
    size_t size = fn_mem_size(2);
    if (!ram || !size) { LOGE("RAM tidak tersedia"); return; }
    char tmp[1040];
    snprintf(tmp, sizeof(tmp), "%s.tmp", g_ram_path);
    FILE *f = fopen(tmp, "wb");
    if (!f) return;
    bool ok = fwrite(ram, 1, size, f) == size;
    if (fclose(f) == 0 && ok) rename(tmp, g_ram_path);
}

#define LOAD_SYM(dst, name) do { *(void **)(&dst) = dlsym(g_core, name); \
    if (!(dst)) { LOGE("Missing %s", name); return false; } } while (0)

static bool load_core(void) {
    g_core = dlopen(g_core_path, RTLD_LAZY);
    if (!g_core) { LOGE("dlopen: %s", dlerror()); return false; }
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
    LOAD_SYM(fn_cheat_reset, "retro_cheat_reset");
    LOAD_SYM(fn_cheat_set, "retro_cheat_set");
    LOAD_SYM(fn_set_port, "retro_set_controller_port_device");
    LOAD_SYM(fn_mem_data, "retro_get_memory_data");
    LOAD_SYM(fn_mem_size, "retro_get_memory_size");
    fn_set_env(cb_env);
    fn_set_video(cb_video);
    fn_set_audio(cb_audio);
    fn_set_audio_batch(cb_audio_batch);
    fn_set_input_poll(cb_input_poll);
    fn_set_input_state(cb_input_state);
    fn_init();
    struct game_info_t info = { g_game_path, NULL, 0, NULL };
    bool loaded = fn_load_game(&info);
    if (loaded && g_vk && !vk_requested()) {
        fn_unload_game();
        loaded = false;
    }
    if (!loaded) {
        LOGE("retro_load_game gagal: %s", g_game_path);
        fn_deinit();
        return false;
    }
    return true;
}

static void set_load_result(int r) {
    pthread_mutex_lock(&g_lock);
    g_load_result = r;
    pthread_cond_broadcast(&g_cond);
    pthread_mutex_unlock(&g_lock);
}

static void *emu_loop(void *arg) {
    (void)arg;
    (*g_jvm)->AttachCurrentThread(g_jvm, &g_emu_env, NULL);
    if (g_vk) vk_prepare();
    bool ok = (g_vk || egl_init()) && load_core();
    if (ok && g_vk) {
        pthread_mutex_lock(&g_lock);
        ok = vk_init(g_window);
        pthread_mutex_unlock(&g_lock);
        if (ok) {
            vk_context_reset();
        } else {
            fn_unload_game();
            fn_deinit();
        }
    }
    if (ok) {
        struct av_info_t av;
        memset(&av, 0, sizeof(av));
        fn_get_av_info(&av);
        send_audio_rate(av.timing.sample_rate);
        if (g_use_hw) {
            resize_fbo(av.geometry.max_width, av.geometry.max_height);
            if (g_hw.context_reset) g_hw.context_reset();
        }
        sram_load();
        set_load_result(1);
        while (g_running) {
            update_surface();
            if (g_paused) { sram_flush(); usleep(16000); continue; }
            if (g_reset_req) { g_reset_req = false; fn_reset(); }
            if (g_save_req == 1) { g_save_req = 0; do_save_state(); }
            if (g_save_req == 2) { g_save_req = 0; do_load_state(); }
            if (g_ram_req) { g_ram_req = false; do_dump_ram(); }
            apply_cheats();
            net_step();
            fn_run();
            g_frames++;
            static unsigned ticks;
            if (++ticks % 120 == 0) sram_flush();
        }
        sram_flush();
        free(g_sram_copy);
        g_sram_copy = NULL;
        g_sram_size = 0;
        net_end(0);
        if (g_vk) vk_context_destroy();
        else if (g_use_hw && g_hw.context_destroy) g_hw.context_destroy();
        fn_unload_game();
        fn_deinit();
    }
    if (g_vk) vk_deinit(); /* sebelum dlclose */
    if (g_core) { dlclose(g_core); g_core = NULL; }
    if (g_dpy != EGL_NO_DISPLAY) {
        eglMakeCurrent(g_dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (g_surf != EGL_NO_SURFACE) eglDestroySurface(g_dpy, g_surf);
        if (g_pbuf != EGL_NO_SURFACE) eglDestroySurface(g_dpy, g_pbuf);
        if (g_ctx != EGL_NO_CONTEXT) eglDestroyContext(g_dpy, g_ctx);
        eglTerminate(g_dpy);
    }
    /* Objek GL ikut hilang bersama context */
    g_dpy = EGL_NO_DISPLAY;
    g_ctx = EGL_NO_CONTEXT;
    g_surf = g_pbuf = EGL_NO_SURFACE;
    g_fbo = g_fbo_tex = g_fbo_depth = g_sw_fbo = g_sw_tex = 0;
    g_fbo_w = g_fbo_h = g_sw_w = g_sw_h = 0;
    free(g_sw_buf);
    g_sw_buf = NULL;
    g_use_hw = false;
    g_pix_fmt = 0;
    if (g_audio_buf) (*g_emu_env)->DeleteGlobalRef(g_emu_env, g_audio_buf);
    g_audio_buf = NULL;
    g_audio_cap = 0;
    if (!ok) set_load_result(-1);
    (*g_jvm)->DetachCurrentThread(g_jvm);
    g_emu_env = NULL;
    return NULL;
}

/* ---------- JNI ---------- */
static void copy_jstr(JNIEnv *env, jstring s, char *dst, size_t n) {
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    snprintf(dst, n, "%s", c);
    (*env)->ReleaseStringUTFChars(env, s, c);
}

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
    copy_jstr(env, corePath, g_core_path, sizeof(g_core_path));
    copy_jstr(env, gamePath, g_game_path, sizeof(g_game_path));
    copy_jstr(env, sysDir, g_sys_dir, sizeof(g_sys_dir));
    copy_jstr(env, saveDir, g_save_dir, sizeof(g_save_dir));
    g_vk = strstr(g_core_path, "mednafen_psx_hw") != NULL;
    /* State tiap core tidak kompatibel, jadi dipisah */
    snprintf(g_state_path, sizeof(g_state_path), "%s/%s.state", g_save_dir, state_name());

    pthread_mutex_lock(&g_cheat_lock);
    g_cheat_dirty = true; /* core baru: kirim ulang cheat */
    pthread_mutex_unlock(&g_cheat_lock);

    pthread_mutex_lock(&g_lock);
    g_load_result = 0;
    g_applied_gen = g_surface_gen - 1;
    g_running = true;
    g_paused = false;
    pthread_mutex_unlock(&g_lock);
    if (pthread_create(&g_thread, NULL, emu_loop, NULL) != 0) {
        g_running = false;
        return JNI_FALSE;
    }
    pthread_mutex_lock(&g_lock);
    while (g_load_result == 0) pthread_cond_wait(&g_cond, &g_lock);
    int result = g_load_result;
    pthread_mutex_unlock(&g_lock);
    if (result < 0) {
        pthread_join(g_thread, NULL);
        g_running = false;
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setSurface(JNIEnv *env, jobject thiz, jobject surface) {
    (void)thiz;
    pthread_mutex_lock(&g_lock);
    if (g_window) ANativeWindow_release(g_window);
    g_window = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
    g_surface_gen++;
    struct timespec until;
    clock_gettime(CLOCK_REALTIME, &until);
    until.tv_sec += 1;
    while (g_running && g_applied_gen != g_surface_gen) {
        if (pthread_cond_timedwait(&g_cond, &g_lock, &until) != 0) break;
    }
    pthread_mutex_unlock(&g_lock);
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setOption(JNIEnv *env, jobject thiz, jstring key, jstring value) {
    (void)thiz;
    char k[64], v[64];
    copy_jstr(env, key, k, sizeof(k));
    copy_jstr(env, value, v, sizeof(v));
    set_option(k, v);
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setCheats(JNIEnv *env, jobject thiz, jobjectArray codes) {
    (void)thiz;
    pthread_mutex_lock(&g_cheat_lock);
    int n = (*env)->GetArrayLength(env, codes);
    if (n > MAX_CHEATS) n = MAX_CHEATS;
    for (int i = 0; i < n; i++) {
        jstring s = (jstring)(*env)->GetObjectArrayElement(env, codes, i);
        copy_jstr(env, s, g_cheats[i], CHEAT_LEN);
        (*env)->DeleteLocalRef(env, s);
    }
    g_cheat_count = n;
    g_cheat_dirty = true;
    pthread_mutex_unlock(&g_cheat_lock);
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_startNetplay(JNIEnv *env, jobject thiz, jint fd, jboolean host, jint delay) {
    (void)env; (void)thiz;
    fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) & ~O_NONBLOCK);
    struct timeval tv = { 60, 0 };
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv, sizeof(tv));
    pthread_mutex_lock(&g_net_lock);
    g_net_fd = fd;
    g_net_host = host;
    g_net_delay = delay < 0 ? 0 : delay > NET_MAX_DELAY ? NET_MAX_DELAY : delay;
    g_net_status = 1;
    pthread_mutex_unlock(&g_net_lock);
}

JNIEXPORT jint JNICALL
Java_com_doa_ps1_RetroBridge_netStatus(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    int status = g_net_status;
    if (status < 0) g_net_status = 0; /* laporkan sekali saja */
    return status;
}

JNIEXPORT jboolean JNICALL
Java_com_doa_ps1_RetroBridge_netActive(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    return g_net_status > 0;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setButtons(JNIEnv *env, jobject thiz, jint mask) {
    (void)env; (void)thiz;
    g_buttons = mask;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_setPaused(JNIEnv *env, jobject thiz, jboolean paused) {
    (void)env; (void)thiz;
    g_paused = paused;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_reset(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    g_reset_req = true;
}

static void set_slot_path(int slot) {
    const char *name = state_name();
    if (slot <= 1)
        snprintf(g_state_path, sizeof(g_state_path), "%s/%s.state", g_save_dir, name);
    else
        snprintf(g_state_path, sizeof(g_state_path), "%s/%s_%d.state", g_save_dir, name, slot);
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_saveState(JNIEnv *env, jobject thiz, jint slot) {
    (void)env; (void)thiz;
    set_slot_path(slot);
    g_save_req = 1;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_loadState(JNIEnv *env, jobject thiz, jint slot) {
    (void)env; (void)thiz;
    set_slot_path(slot);
    g_save_req = 2;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_dumpRam(JNIEnv *env, jobject thiz, jstring path) {
    (void)thiz;
    copy_jstr(env, path, g_ram_path, sizeof(g_ram_path));
    g_ram_req = true;
}

JNIEXPORT jint JNICALL
Java_com_doa_ps1_RetroBridge_takeFrameCount(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    int n = g_frames;
    g_frames = 0;
    return n;
}

JNIEXPORT void JNICALL
Java_com_doa_ps1_RetroBridge_stop(JNIEnv *env, jobject thiz) {
    (void)thiz;
    if (!g_running) return;
    g_running = false;
    /* Bangunkan thread emulator yang sedang menunggu jaringan */
    pthread_mutex_lock(&g_net_lock);
    if (g_net_fd >= 0) shutdown(g_net_fd, SHUT_RDWR);
    pthread_mutex_unlock(&g_net_lock);
    pthread_join(g_thread, NULL);
    if (g_cb_obj) { (*env)->DeleteGlobalRef(env, g_cb_obj); g_cb_obj = NULL; }
}
