#include <jni.h>
#include <string.h>

extern int startTunnel(char *, char *, char *, char *);
extern void stopTunnel(int);
extern void cancelTunnelLogin(void);

static JavaVM *vm;
static jclass tunnel_class;
static jmethodID interfaces_method;
static jmethodID login_method;

void androidLoginURL(const char *url) {
    JNIEnv *env;
    if (!vm || !login_method) return;
    jint status = (*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6);
    int attached = status == JNI_EDETACHED;
    if (attached && (*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return;
    if (!attached && status != JNI_OK) return;
    jstring value = (*env)->NewStringUTF(env, url);
    if (value) {
        (*env)->CallStaticVoidMethod(env, tunnel_class, login_method, value);
        (*env)->DeleteLocalRef(env, value);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attached) (*vm)->DetachCurrentThread(vm);
}

JNIEXPORT void JNICALL Java_local_hermes_chat_TailnetTunnel_cancelNative(JNIEnv *env, jclass type) {
    cancelTunnelLogin();
}

char *androidInterfaces(void) {
    JNIEnv *env;
    if (!vm || !interfaces_method) return NULL;
    jint status = (*vm)->GetEnv(vm, (void **) &env, JNI_VERSION_1_6);
    int attached = status == JNI_EDETACHED;
    if (attached && (*vm)->AttachCurrentThread(vm, &env, NULL) != JNI_OK) return NULL;
    if (!attached && status != JNI_OK) return NULL;
    jstring snapshot = (*env)->CallStaticObjectMethod(env, tunnel_class, interfaces_method);
    char *copy = NULL;
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    } else if (snapshot) {
        const char *chars = (*env)->GetStringUTFChars(env, snapshot, NULL);
        if (chars) {
            copy = strdup(chars);
            (*env)->ReleaseStringUTFChars(env, snapshot, chars);
        }
        (*env)->DeleteLocalRef(env, snapshot);
    }
    if (attached) (*vm)->DetachCurrentThread(vm);
    return copy;
}

JNIEXPORT jint JNICALL Java_local_hermes_chat_TailnetTunnel_startNative(
    JNIEnv *env, jclass type, jstring directory, jstring key, jstring host, jstring secret) {
    if (!tunnel_class) {
        if ((*env)->GetJavaVM(env, &vm) != JNI_OK) return -1;
        interfaces_method = (*env)->GetStaticMethodID(env, type, "networkInterfaces", "()Ljava/lang/String;");
        if (!interfaces_method) return -1;
        login_method = (*env)->GetStaticMethodID(env, type, "onLoginURL", "(Ljava/lang/String;)V");
        if (!login_method) return -1;
        tunnel_class = (*env)->NewGlobalRef(env, type);
        if (!tunnel_class) return -1;
    }
    const char *dir = (*env)->GetStringUTFChars(env, directory, NULL);
    const char *auth = (*env)->GetStringUTFChars(env, key, NULL);
    const char *target = (*env)->GetStringUTFChars(env, host, NULL);
    const char *token = (*env)->GetStringUTFChars(env, secret, NULL);
    int result = -1;
    if (dir && auth && target && token) {
        result = startTunnel((char *) dir, (char *) auth, (char *) target, (char *) token);
    }
    if (dir) (*env)->ReleaseStringUTFChars(env, directory, dir);
    if (auth) (*env)->ReleaseStringUTFChars(env, key, auth);
    if (target) (*env)->ReleaseStringUTFChars(env, host, target);
    if (token) (*env)->ReleaseStringUTFChars(env, secret, token);
    return result;
}

JNIEXPORT void JNICALL Java_local_hermes_chat_TailnetTunnel_stopNative(JNIEnv *env, jclass type, jint port) {
    stopTunnel(port);
}
