#include <stdbool.h>
#include <android/native_window.h>

/* Frontend Vulkan minimal untuk Beetle PSX HW (satu frame in-flight) */
void vk_prepare(void);                       /* reset sebelum core dimuat */
bool vk_env(unsigned cmd, void *data);       /* true = perintah sudah ditangani */
bool vk_requested(void);                     /* core meminta konteks Vulkan */
bool vk_init(ANativeWindow *win);
void vk_set_window(ANativeWindow *win);
void vk_context_reset(void);
void vk_context_destroy(void);
void vk_frame(bool has_image, unsigned w, unsigned h);
void vk_deinit(void);
