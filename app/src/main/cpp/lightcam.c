// JNI bridge: streams the XREAL Light colour camera (UVC, isochronous) with libuvc/libusb
// using the file descriptor Android's UsbManager gives us (no root needed).
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <android/log.h>
#include <libusb.h>
#include <libuvc/libuvc.h>

#define TAG "lightcam"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

static JavaVM *g_vm;
static jobject g_obj;
static jmethodID g_onFrame;
static uvc_context_t *g_ctx;
static uvc_device_handle_t *g_devh;
static int g_streaming;
static int g_format_code; // 1 = MJPEG, 2 = YUYV
static pthread_key_t g_key;
static char g_usblog[400];

/* Keep the last libusb warnings/errors so they can be shown in the app. */
static void usb_log_cb(libusb_context *ctx, enum libusb_log_level level, const char *str) {
    size_t len = strlen(g_usblog), add = strlen(str);
    if (len + add >= sizeof g_usblog) {
        len = 0;
        g_usblog[0] = 0;
    }
    if (add < sizeof g_usblog) strcat(g_usblog, str);
}

static void detach_thread(void *unused) {
    (*g_vm)->DetachCurrentThread(g_vm);
}

JNIEXPORT jint JNI_OnLoad(JavaVM *vm, void *reserved) {
    g_vm = vm;
    pthread_key_create(&g_key, detach_thread);
    return JNI_VERSION_1_6;
}

static JNIEnv *get_env(void) {
    JNIEnv *env = NULL;
    if ((*g_vm)->GetEnv(g_vm, (void **) &env, JNI_VERSION_1_6) == JNI_OK) return env;
    if ((*g_vm)->AttachCurrentThread(g_vm, &env, NULL) != 0) return NULL;
    pthread_setspecific(g_key, env); // detach automatically when the thread ends
    return env;
}

static void frame_cb(uvc_frame_t *frame, void *user) {
    if (!g_obj || !frame || !frame->data || frame->data_bytes == 0) return;
    JNIEnv *env = get_env();
    if (!env) return;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize) frame->data_bytes);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize) frame->data_bytes, (const jbyte *) frame->data);
    (*env)->CallVoidMethod(env, g_obj, g_onFrame, arr, (jint) frame->width, (jint) frame->height,
                           (jint) g_format_code);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, arr);
}

static void cleanup(JNIEnv *env) {
    if (g_streaming && g_devh) uvc_stop_streaming(g_devh);
    g_streaming = 0;
    if (g_devh) uvc_close(g_devh);
    g_devh = NULL;
    if (g_ctx) uvc_exit(g_ctx);
    g_ctx = NULL;
    if (g_obj) (*env)->DeleteGlobalRef(env, g_obj);
    g_obj = NULL;
}

JNIEXPORT jstring JNICALL
Java_com_lightview_app_GlassesCamera_nativeStart(JNIEnv *env, jobject thiz, jint fd, jint quality) {
    char msg[1600];
    char formats[600] = "";
    cleanup(env);

    g_usblog[0] = 0;
    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);
    libusb_set_log_cb(NULL, usb_log_cb, LIBUSB_LOG_CB_GLOBAL);
    libusb_set_option(NULL, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_WARNING);
    uvc_error_t r = uvc_init(&g_ctx, NULL);
    if (r < 0) {
        snprintf(msg, sizeof msg, "ERR uvc_init %s", uvc_strerror(r));
        g_ctx = NULL;
        return (*env)->NewStringUTF(env, msg);
    }
    r = uvc_wrap(fd, g_ctx, &g_devh);
    if (r < 0) {
        snprintf(msg, sizeof msg, "ERR uvc_wrap %s (%d)", uvc_strerror(r), r);
        g_devh = NULL;
        cleanup(env);
        return (*env)->NewStringUTF(env, msg);
    }

    // List what the camera offers
    const uvc_format_desc_t *fmt;
    for (fmt = uvc_get_format_descs(g_devh); fmt; fmt = fmt->next) {
        const char *name = fmt->bDescriptorSubtype == UVC_VS_FORMAT_MJPEG ? "MJPEG"
                : (fmt->bDescriptorSubtype == UVC_VS_FORMAT_UNCOMPRESSED ? "YUYV" : "other");
        const uvc_frame_desc_t *fr;
        for (fr = fmt->frame_descs; fr; fr = fr->next) {
            int fps = fr->dwDefaultFrameInterval ? (int) (10000000 / fr->dwDefaultFrameInterval) : 30;
            size_t len = strlen(formats);
            if (len < sizeof formats - 40)
                snprintf(formats + len, sizeof formats - len, "%s %dx%d@%d, ", name, fr->wWidth, fr->wHeight, fps);
        }
    }

    g_obj = (*env)->NewGlobalRef(env, thiz);
    jclass cls = (*env)->GetObjectClass(env, thiz);
    g_onFrame = (*env)->GetMethodID(env, cls, "onFrame", "([BIII)V");

    // Try from best to lightest until the USB link accepts the stream
    // cap = max bytes per USB packet we ask for (0 = what the camera wants). On this phone
    // packets of 1024 bytes fail, so MJPEG is tried with 512-byte packets (about 4 MB/s).
    // quality 0 = low (clean, uncompressed 320x240), 1 = medium, 2 = high (may break up)
    struct { int code, w, h, fps, cap, minq; } tries[] = {
            {1, 1280, 720, 30, 0, 2}, {1, 1280, 720, 30, 512, 2}, {1, 960, 540, 30, 512, 2},
            {1, 640, 480, 30, 512, 1}, {1, 640, 360, 30, 512, 1},
            {2, 640, 480, 30, 0, 0}, {2, 320, 240, 30, 0, 0}, {2, 320, 180, 30, 0, 0}};
    char attempts[700] = "";
    int ok = 0, i;
    int bestCode = 0, bestW = 0, bestH = 0, bestFps = 0;
    for (i = 0; i < (int) (sizeof tries / sizeof tries[0]); i++) {
        if (tries[i].minq > quality) continue;
        uvc_stream_ctrl_t ctrl;
        enum uvc_frame_format ff = tries[i].code == 1 ? UVC_FRAME_FORMAT_MJPEG : UVC_FRAME_FORMAT_YUYV;
        r = uvc_get_stream_ctrl_format_size(g_devh, &ctrl, ff, tries[i].w, tries[i].h, tries[i].fps);
        if (r < 0) continue; // size not offered
        if (tries[i].cap > 0 && ctrl.dwMaxPayloadTransferSize > (uint32_t) tries[i].cap)
            ctrl.dwMaxPayloadTransferSize = tries[i].cap;
        g_format_code = tries[i].code;
        r = uvc_start_streaming(g_devh, &ctrl, frame_cb, NULL, 0);
        size_t len = strlen(attempts);
        snprintf(attempts + len, sizeof attempts - len, "%s%dx%d%s:%s ",
                 tries[i].code == 1 ? "MJPEG " : "YUYV ", tries[i].w, tries[i].h,
                 tries[i].cap ? "/512" : "", r < 0 ? uvc_strerror(r) : "OK");
        if (r >= 0) {
            ok = 1;
            bestCode = tries[i].code;
            bestW = tries[i].w;
            bestH = tries[i].h;
            bestFps = tries[i].fps;
            break;
        }
    }
    if (!ok) {
        snprintf(msg, sizeof msg, "ERR 스트리밍 시작 실패\n시도: %s\nUSB: %s", attempts, g_usblog);
        cleanup(env);
        return (*env)->NewStringUTF(env, msg);
    }
    g_streaming = 1;
    snprintf(msg, sizeof msg, "OK %s %dx%d@%d\n시도: %s", bestCode == 1 ? "MJPEG" : "YUYV",
             bestW, bestH, bestFps, attempts);
    LOGI("%s", msg);
    return (*env)->NewStringUTF(env, msg);
}

JNIEXPORT void JNICALL
Java_com_lightview_app_GlassesCamera_nativeStop(JNIEnv *env, jobject thiz) {
    cleanup(env);
}
