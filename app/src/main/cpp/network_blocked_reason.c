#include <jni.h>
#include <dlfcn.h>
#include <android/multinetwork.h>


// See https://developer.android.com/ndk/reference/group/networking
JNIEXPORT jint JNICALL
Java_com_ubergeek42_WeechatAndroid_utils_NetworkBlockedReason_getNetworkBlockedReason(
        JNIEnv *env, jclass clazz, jint fd) {
    return android_getnetworkblockedreason(fd);
}
