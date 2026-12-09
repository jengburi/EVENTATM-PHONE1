// JNI bridge: streams UVC cameras of the XREAL Light with libuvc/libusb, using the file
// descriptor Android's UsbManager gives us (no root needed). Two slots so the colour camera
// (0817:0909, isochronous) and the grey tracking cameras (OV580 05a9:0680) can run together.
#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <android/log.h>
#include <libusb.h>
#include <libuvc/libuvc.h>

#define TAG "lightcam"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define SLOTS 2

// Frame format codes passed to Java
#define FMT_MJPEG 1
#define FMT_YUYV 2
#define FMT_GRAY8 3
#define FMT_RAW 4

typedef struct {
    uvc_context_t *ctx;
    uvc_device_handle_t *devh;
    int streaming;
    jobject obj;
    jmethodID onFrame;
    int format;
} slot_t;

static JavaVM *g_vm;
static slot_t g_slots[SLOTS];
static pthread_key_t g_key;
static char g_usblog[400];

static void usb_log_cb(libusb_context *ctx, enum libusb_log_level level, const char *str) {
    size_t len = strlen(g_usblog), add = strlen(str);
    if (len + add >= sizeof g_usblog) g_usblog[0] = 0;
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

static int format_code(enum uvc_frame_format f) {
    switch (f) {
        case UVC_FRAME_FORMAT_MJPEG: return FMT_MJPEG;
        case UVC_FRAME_FORMAT_YUYV: return FMT_YUYV;
        case UVC_FRAME_FORMAT_GRAY8: return FMT_GRAY8;
        default: return FMT_RAW;
    }
}

static void frame_cb(uvc_frame_t *frame, void *user) {
    slot_t *s = &g_slots[(int) (intptr_t) user];
    if (!s->obj || !frame || !frame->data || frame->data_bytes == 0) return;
    JNIEnv *env = get_env();
    if (!env) return;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize) frame->data_bytes);
    if (!arr) return;
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize) frame->data_bytes, (const jbyte *) frame->data);
    int fmt = format_code(frame->frame_format);
    if (fmt == FMT_RAW) fmt = s->format;
    (*env)->CallVoidMethod(env, s->obj, s->onFrame, arr, (jint) frame->width, (jint) frame->height, (jint) fmt);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, arr);
}

static void cleanup(JNIEnv *env, slot_t *s) {
    if (s->streaming && s->devh) uvc_stop_streaming(s->devh);
    s->streaming = 0;
    if (s->devh) uvc_close(s->devh);
    s->devh = NULL;
    if (s->ctx) uvc_exit(s->ctx);
    s->ctx = NULL;
    if (s->obj) (*env)->DeleteGlobalRef(env, s->obj);
    s->obj = NULL;
}

static const char *subtype_name(const uvc_format_desc_t *fmt, char *buf) {
    if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_MJPEG) return "MJPEG";
    if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_UNCOMPRESSED) {
        int i;
        for (i = 0; i < 4; i++) {
            char c = (char) fmt->fourccFormat[i];
            buf[i] = (c >= 32 && c < 127) ? c : '?';
        }
        buf[4] = 0;
        return buf;
    }
    return "other";
}

/**
 * slot: 0 = colour camera, 1 = grey cameras.
 * quality (colour only): 0 low, 1 medium, 2 high. Returns "OK ..." or "ERR ...".
 */
JNIEXPORT jstring JNICALL
Java_com_lightview_app_GlassesCamera_nativeStart(JNIEnv *env, jobject thiz, jint slot, jint fd, jint quality) {
    char msg[1600];
    char formats[700] = "";
    char attempts[700] = "";
    char fcc[5];
    if (slot < 0 || slot >= SLOTS) return (*env)->NewStringUTF(env, "ERR slot");
    slot_t *s = &g_slots[slot];
    cleanup(env, s);

    g_usblog[0] = 0;
    libusb_set_option(NULL, LIBUSB_OPTION_NO_DEVICE_DISCOVERY);
    libusb_set_log_cb(NULL, usb_log_cb, LIBUSB_LOG_CB_GLOBAL);
    libusb_set_option(NULL, LIBUSB_OPTION_LOG_LEVEL, LIBUSB_LOG_LEVEL_WARNING);
    uvc_error_t r = uvc_init(&s->ctx, NULL);
    if (r < 0) {
        snprintf(msg, sizeof msg, "ERR uvc_init %s", uvc_strerror(r));
        s->ctx = NULL;
        return (*env)->NewStringUTF(env, msg);
    }
    r = uvc_wrap(fd, s->ctx, &s->devh);
    if (r < 0) {
        snprintf(msg, sizeof msg, "ERR uvc_wrap %s (%d)\nUSB: %s", uvc_strerror(r), r, g_usblog);
        s->devh = NULL;
        cleanup(env, s);
        return (*env)->NewStringUTF(env, msg);
    }

    // List what the camera offers; remember the largest frame of any format (for the grey cameras)
    const uvc_format_desc_t *fmt;
    int anyW = 0, anyH = 0, anyFps = 30, anyCode = FMT_RAW;
    for (fmt = uvc_get_format_descs(s->devh); fmt; fmt = fmt->next) {
        const char *name = subtype_name(fmt, fcc);
        const uvc_frame_desc_t *fr;
        for (fr = fmt->frame_descs; fr; fr = fr->next) {
            int fps = fr->dwDefaultFrameInterval ? (int) (10000000 / fr->dwDefaultFrameInterval) : 30;
            size_t len = strlen(formats);
            if (len < sizeof formats - 40)
                snprintf(formats + len, sizeof formats - len, "%s %dx%d@%d, ", name, fr->wWidth, fr->wHeight, fps);
            if (fr->wWidth * fr->wHeight > anyW * anyH) {
                anyW = fr->wWidth;
                anyH = fr->wHeight;
                anyFps = fps;
                if (fmt->bDescriptorSubtype == UVC_VS_FORMAT_MJPEG) anyCode = FMT_MJPEG;
                else if (memcmp(fmt->fourccFormat, "YUY2", 4) == 0) anyCode = FMT_YUYV;
                else if (memcmp(fmt->fourccFormat, "Y800", 4) == 0 || memcmp(fmt->fourccFormat, "GREY", 4) == 0
                         || memcmp(fmt->fourccFormat, "Y8  ", 4) == 0) anyCode = FMT_GRAY8;
                else anyCode = FMT_RAW;
            }
        }
    }

    s->obj = (*env)->NewGlobalRef(env, thiz);
    jclass cls = (*env)->GetObjectClass(env, thiz);
    s->onFrame = (*env)->GetMethodID(env, cls, "onFrame", "([BIII)V");

    // Candidates: colour camera tries from best to lightest; grey cameras use their own format.
    struct { int code, w, h, fps, cap; enum uvc_frame_format ff; } tries[12];
    int n = 0, i;
    if (slot == 0) {
        int t[][6] = {{1, 1280, 720, 30, 0, 2}, {1, 1280, 720, 30, 512, 2}, {1, 960, 540, 30, 512, 2},
                      {1, 640, 480, 30, 512, 1}, {1, 640, 360, 30, 512, 1},
                      {2, 640, 480, 30, 0, 0}, {2, 320, 240, 30, 0, 0}, {2, 320, 180, 30, 0, 0}};
        for (i = 0; i < 8; i++) {
            if (t[i][5] > quality) continue;
            tries[n].code = t[i][0];
            tries[n].w = t[i][1];
            tries[n].h = t[i][2];
            tries[n].fps = t[i][3];
            tries[n].cap = t[i][4];
            tries[n].ff = t[i][0] == 1 ? UVC_FRAME_FORMAT_MJPEG : UVC_FRAME_FORMAT_YUYV;
            n++;
        }
    } else if (anyW > 0) {
        tries[n].code = anyCode;
        tries[n].w = anyW;
        tries[n].h = anyH;
        tries[n].fps = anyFps;
        tries[n].cap = 0;
        tries[n].ff = UVC_FRAME_FORMAT_ANY;
        n++;
    }

    int ok = 0;
    for (i = 0; i < n; i++) {
        uvc_stream_ctrl_t ctrl;
        r = uvc_get_stream_ctrl_format_size(s->devh, &ctrl, tries[i].ff, tries[i].w, tries[i].h, tries[i].fps);
        size_t len = strlen(attempts);
        if (r < 0) {
            if (slot == 1)
                snprintf(attempts + len, sizeof attempts - len, "%dx%d:형식설정 %s ", tries[i].w, tries[i].h, uvc_strerror(r));
            continue;
        }
        if (tries[i].cap > 0 && ctrl.dwMaxPayloadTransferSize > (uint32_t) tries[i].cap)
            ctrl.dwMaxPayloadTransferSize = tries[i].cap;
        s->format = tries[i].code;
        r = uvc_start_streaming(s->devh, &ctrl, frame_cb, (void *) (intptr_t) slot, 0);
        len = strlen(attempts);
        snprintf(attempts + len, sizeof attempts - len, "%dx%d%s:%s ",
                 tries[i].w, tries[i].h, tries[i].cap ? "/512" : "", r < 0 ? uvc_strerror(r) : "OK");
        if (r >= 0) {
            ok = 1;
            s->streaming = 1;
            snprintf(msg, sizeof msg, "OK %dx%d@%d\n형식: %s\n시도: %s", tries[i].w, tries[i].h, tries[i].fps,
                     formats, attempts);
            break;
        }
    }
    if (!ok) {
        snprintf(msg, sizeof msg, "ERR 스트리밍 시작 실패\n형식: %s\n시도: %s\nUSB: %s", formats, attempts, g_usblog);
        cleanup(env, s);
    }
    LOGI("%s", msg);
    return (*env)->NewStringUTF(env, msg);
}

JNIEXPORT void JNICALL
Java_com_lightview_app_GlassesCamera_nativeStop(JNIEnv *env, jobject thiz, jint slot) {
    if (slot >= 0 && slot < SLOTS) cleanup(env, &g_slots[slot]);
}
