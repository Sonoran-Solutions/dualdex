#include <jni.h>
#include <stdlib.h>

#include "js_calc_engine.h"

JNIEXPORT jboolean JNICALL
Java_com_dualdex_core_calc_QuickJsCalcBridge_nativeInit(JNIEnv* env, jobject thiz, jstring bundle_js) {
    (void)thiz;
    if (!bundle_js) return JNI_FALSE;

    const char* js = (*env)->GetStringUTFChars(env, bundle_js, NULL);
    if (!js) return JNI_FALSE;  // OutOfMemoryError is pending
    bool ok = js_calc_init(js);
    (*env)->ReleaseStringUTFChars(env, bundle_js, js);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_dualdex_core_calc_QuickJsCalcBridge_nativeCalculate(JNIEnv* env, jobject thiz, jstring request_json) {
    (void)thiz;
    if (!request_json) return NULL;

    const char* request = (*env)->GetStringUTFChars(env, request_json, NULL);
    if (!request) return NULL;
    char* response = js_calc_calculate(request);
    (*env)->ReleaseStringUTFChars(env, request_json, request);
    if (!response) return NULL;

    jstring out = (*env)->NewStringUTF(env, response);
    free(response);
    return out;
}

JNIEXPORT void JNICALL
Java_com_dualdex_core_calc_QuickJsCalcBridge_nativeCleanup(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    js_calc_cleanup();
}
