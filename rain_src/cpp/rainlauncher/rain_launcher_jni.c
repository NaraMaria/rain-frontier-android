#include <android/log.h>
#include <jni.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "RainLauncherJNI", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "RainLauncherJNI", __VA_ARGS__)

/* Exported by nodejs-mobile libnode.so (v18.20.4) */
extern int _ZN4node5StartEiPPc(int argc, char *argv[]);

/* Exported by m4_exe_extract.c (Public Domain LZMA SDK) */
extern int m4_extract_launcher_exe(const char *exe_path, const char *launcher_dir,
                                   int *out_pak_cnt, int *out_has_asar,
                                   char *err_buf, size_t err_cap);

typedef struct {
    char script_path[640];
} node_args_t;

static pthread_mutex_t g_start_lock = PTHREAD_MUTEX_INITIALIZER;
static int g_started = 0;
static node_args_t g_args;

static void *node_thread(void *arg) {
    node_args_t *a = (node_args_t *)arg;
    char argv_buf[656];
    memcpy(argv_buf, "node", 5);
    size_t slen = strlen(a->script_path) + 1u;
    if (slen > sizeof(argv_buf) - 5u) slen = sizeof(argv_buf) - 5u;
    memcpy(argv_buf + 5, a->script_path, slen);
    argv_buf[sizeof(argv_buf) - 1u] = '\0';
    char *argv[] = { argv_buf, argv_buf + 5, NULL };
    LOGI("starting nodejs-mobile script=%s", argv[1]);
    int rc = _ZN4node5StartEiPPc(2, argv);
    LOGE("nodejs-mobile exited rc=%d", rc);
    return NULL;
}

JNIEXPORT jint JNICALL
Java_com_winlator_rain_RainLauncherActivity_nativeStartLauncher(
    JNIEnv *env, jobject thiz, jstring j_files_dir, jstring j_native_dir,
    jstring j_game_dir, jint port, jboolean j_low_ram)
{
    (void)thiz;
    pthread_mutex_lock(&g_start_lock);
    if (g_started) {
        pthread_mutex_unlock(&g_start_lock);
        return 0;
    }

    const char *fd = j_files_dir ? (*env)->GetStringUTFChars(env, j_files_dir, NULL) : NULL;
    const char *nd = j_native_dir ? (*env)->GetStringUTFChars(env, j_native_dir, NULL) : NULL;
    const char *gd = j_game_dir ? (*env)->GetStringUTFChars(env, j_game_dir, NULL) : NULL;

    char files_dir[512], native_dir[512], game_dir[512];
    snprintf(files_dir, sizeof(files_dir), "%s", fd ? fd : "");
    snprintf(native_dir, sizeof(native_dir), "%s", nd ? nd : "");
    snprintf(game_dir, sizeof(game_dir), "%s", gd ? gd : "");

    if (fd) (*env)->ReleaseStringUTFChars(env, j_files_dir, fd);
    if (nd) (*env)->ReleaseStringUTFChars(env, j_native_dir, nd);
    if (gd) (*env)->ReleaseStringUTFChars(env, j_game_dir, gd);

    char renderer_dir[640], addon_path[640], zmq_pkg_dir[640], port_str[16];
    snprintf(g_args.script_path, sizeof(g_args.script_path), "%s/launcher/webview_bridge.js", files_dir);
    snprintf(renderer_dir, sizeof(renderer_dir), "%s/launcher/renderer", files_dir);
    if (game_dir[0]) {
        char root_dir[512];
        snprintf(root_dir, sizeof(root_dir), "%s", game_dir);
        size_t gl = strlen(root_dir);
        while (gl > 1 && root_dir[gl - 1] == '/') root_dir[--gl] = '\0';
        if (gl > 7 && strcasecmp(root_dir + gl - 7, "/Client") == 0) root_dir[gl - 7] = '\0';
        char ext_dir[640], ext_idx[700];
        snprintf(ext_dir, sizeof(ext_dir), "%s/Launcher/android_renderer", root_dir);
        snprintf(ext_idx, sizeof(ext_idx), "%s/index.html", ext_dir);
        if (access(ext_idx, R_OK) == 0) {
            snprintf(renderer_dir, sizeof(renderer_dir), "%s", ext_dir);
            LOGI("using external launcher renderer: %s", renderer_dir);
        }
    }
    snprintf(addon_path, sizeof(addon_path), "%s/libzmq_addon.so", native_dir);
    snprintf(zmq_pkg_dir, sizeof(zmq_pkg_dir), "%s/launcher/zmq_pkg", files_dir);
    snprintf(port_str, sizeof(port_str), "%d", (int)port);

    setenv("UV_THREADPOOL_SIZE", j_low_ram ? "4" : "8", 1);
    setenv("HOME", files_dir, 1);
    setenv("PORT", port_str, 1);
    setenv("MHF_RENDERER_DIR", renderer_dir, 1);
    setenv("MHF_ZMQ_ADDON", addon_path, 1);
    setenv("MHF_ZMQ_MODULE", zmq_pkg_dir, 1);
    if (game_dir[0]) setenv("MHF_FOLDER", game_dir, 1);

    LOGI("starting nodejs-mobile port=%s lowRam=%d gameDir=%s", port_str, j_low_ram ? 1 : 0, game_dir);

    pthread_t th;
    if (pthread_create(&th, NULL, node_thread, &g_args) != 0) {
        pthread_mutex_unlock(&g_start_lock);
        return -1;
    }
    pthread_detach(th);
    g_started = 1;
    pthread_mutex_unlock(&g_start_lock);
    return 0;
}

JNIEXPORT jstring JNICALL
Java_com_winlator_rain_RainLauncherActivity_nativeExtractLauncherExe(
    JNIEnv *env, jobject thiz, jstring j_exe_path, jstring j_launcher_dir)
{
    (void)thiz;
    const char *exe_p = j_exe_path ? (*env)->GetStringUTFChars(env, j_exe_path, NULL) : NULL;
    const char *out_d = j_launcher_dir ? (*env)->GetStringUTFChars(env, j_launcher_dir, NULL) : NULL;
    char msg[320];
    if (!exe_p || !exe_p[0] || !out_d || !out_d[0]) {
        if (exe_p) (*env)->ReleaseStringUTFChars(env, j_exe_path, exe_p);
        if (out_d) (*env)->ReleaseStringUTFChars(env, j_launcher_dir, out_d);
        return (*env)->NewStringUTF(env, "ERR:Invalid file path");
    }
    int pak_cnt = 0, has_asar = 0;
    char err[256];
    err[0] = '\0';
    int rc = m4_extract_launcher_exe(exe_p, out_d, &pak_cnt, &has_asar, err, sizeof(err));
    LOGI("nativeExtractLauncherExe rc=%d pak=%d asar=%d err=%s", rc, pak_cnt, has_asar, err);
    (*env)->ReleaseStringUTFChars(env, j_exe_path, exe_p);
    (*env)->ReleaseStringUTFChars(env, j_launcher_dir, out_d);
    if (rc != 0) {
        snprintf(msg, sizeof(msg), "ERR:%s", err[0] ? err : "Extraction failed");
    } else {
        snprintf(msg, sizeof(msg), "OK:pak=%d,asar=%d", pak_cnt, has_asar);
    }
    return (*env)->NewStringUTF(env, msg);
}
