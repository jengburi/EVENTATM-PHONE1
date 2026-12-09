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
Java_com_lightview_app_GlassesCamera_nativeStart(JNIEnv *env, jobject thiz, jint fd) {
    char msg[1024];
    char formats[600] = "";
    cleanup(env);

    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);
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

    // Pick a format: MJPEG up to 1280 wide preferred, else YUYV up to 640 wide.
    const uvc_format_desc_t *fmt;
    int bestW = 0, bestH = 0, bestFps = 30, bestCode = 0;
    for (fmt = uvc_get_format_descs(g_devh); fmt; fmt = fmt->next) {
        int code = 0;
        const char *name = "other";
        if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_MJPEG) {
            code = 1;
            name = "MJPEG";
        } else if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_UNCOMPRESSED
                   && memcmp(fmt->fourccFormat, "YUY2", 4) == 0) {
            code = 2;
            name = "YUYV";
        } else if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_UNCOMPRESSED) {
            name = "raw";
        }
        const uvc_frame_desc_t *fr;
        for (fr = fmt->frame_descs; fr; fr = fr->next) {
            int fps = fr->dwDefaultFrameInterval ? (int) (10000000 / fr->dwDefaultFrameInterval) : 30;
            size_t len = strlen(formats);
            if (len < sizeof formats - 40)
                snprintf(formats + len, sizeof formats - len, "%s %dx%d@%d, ", name, fr->wWidth, fr->wHeight, fps);
            if (code == 0) continue;
            int limit = code == 1 ? 1280 : 640;
            if (fr->wWidth > limit) continue;
            int better = 0;
            if (bestCode == 0) better = 1;
            else if (code == 1 && bestCode == 2) better = 1;
            else if (code == bestCode && fr->wWidth * fr->wHeight > bestW * bestH) better = 1;
            if (better) {
                bestW = fr->wWidth;
                bestH = fr->wHeight;
                bestFps = fps;
                bestCode = code;
            }
        }
    }
    if (bestCode == 0) {
        snprintf(msg, sizeof msg, "ERR 지원 형식 없음: %s", formats);
        cleanup(env);
        return (*env)->NewStringUTF(env, msg);
    }

    uvc_stream_ctrl_t ctrl;
    r = uvc_get_stream_ctrl_format_size(g_devh, &ctrl,
                                        bestCode == 1 ? UVC_FRAME_FORMAT_MJPEG : UVC_FRAME_FORMAT_YUYV,
                                        bestW, bestH, bestFps);
    if (r < 0) {
        snprintf(msg, sizeof msg, "ERR 형식 설정 %s | %s", uvc_strerror(r), formats);
        cleanup(env);
        return (*env)->NewStringUTF(env, msg);
    }

    g_obj = (*env)->NewGlobalRef(env, thiz);
    jclass cls = (*env)->GetObjectClass(env, thiz);
    g_onFrame = (*env)->GetMethodID(env, cls, "onFrame", "([BIII)V");
    g_format_code = bestCode;

    r = uvc_start_streaming(g_devh, &ctrl, frame_cb, NULL, 0);
    if (r < 0) {
        snprintf(msg, sizeof msg, "ERR 스트리밍 시작 %s | %s", uvc_strerror(r), formats);
        cleanup(env);
        return (*env)->NewStringUTF(env, msg);
    }
    g_streaming = 1;
    snprintf(msg, sizeof msg, "OK %s %dx%d@%d | %s", bestCode == 1 ? "MJPEG" : "YUYV",
             bestW, bestH, bestFps, formats);
    LOGI("%s", msg);
    return (*env)->NewStringUTF(env, msg);
}

JNIEXPORT void JNICALL
Java_com_lightview_app_GlassesCamera_nativeStop(JNIEnv *env, jobject thiz) {
    cleanup(env);
}
