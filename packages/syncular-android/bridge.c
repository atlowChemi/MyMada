#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <limits.h>
#include "ffi.h"

static void fail(JNIEnv *env, const char *type, const char *message) {
    jclass klass = (*env)->FindClass(env, type);
    if (klass) (*env)->ThrowNew(env, klass, message);
}

/* Standard UTF-8 bytes, never JNI modified UTF-8 (which corrupts emoji). */
static char *input(JNIEnv *env, jbyteArray value) {
    if (!value) {
        fail(env, "java/lang/NullPointerException", "Missing JSON");
        return NULL;
    }
    jsize size = (*env)->GetArrayLength(env, value);
    char *buffer = calloc((size_t)size + 1, 1);
    if (!buffer) {
        fail(env, "java/lang/OutOfMemoryError", "Native JSON allocation failed");
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, value, 0, size, (jbyte *)buffer);
    if ((*env)->ExceptionCheck(env)) {
        free(buffer);
        return NULL;
    }
    if (memchr(buffer, 0, size)) {
        free(buffer);
        fail(env, "java/lang/IllegalArgumentException", "JSON contains an unescaped NUL");
        return NULL;
    }
    return buffer;
}

static jbyteArray output(JNIEnv *env, char *value) {
    if (!value) return NULL;
    size_t size = strlen(value);
    jbyteArray result = NULL;
    if (size > INT_MAX) {
        fail(env, "java/lang/OutOfMemoryError", "Native JSON exceeds JVM array limit");
    } else {
        result = (*env)->NewByteArray(env, (jsize)size);
        if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)size, (jbyte *)value);
    }
    syncular_free_string(value);
    return result;
}

#define JNI(name) Java_dev_mymada_syncular_Native_##name
JNIEXPORT jlong JNICALL JNI(open)(JNIEnv *env, jobject self, jbyteArray json) {
    char *text = input(env, json);
    if (!text) return 0;
    void *handle = syncular_client_new(text);
    free(text);
    return (jlong)(intptr_t)handle;
}
JNIEXPORT jbyteArray JNICALL JNI(command)(JNIEnv *env, jobject self, jlong handle, jbyteArray json) {
    char *text = input(env, json);
    if (!text) return NULL;
    char *result = syncular_client_command((void *)(intptr_t)handle, text);
    free(text);
    return output(env, result);
}
JNIEXPORT jbyteArray JNICALL JNI(pollHeaders)(JNIEnv *env, jobject self, jlong handle) {
    return output(env, syncular_client_poll_headers((void *)(intptr_t)handle, 100));
}
JNIEXPORT jbyteArray JNICALL JNI(pollEvent)(JNIEnv *env, jobject self, jlong handle, jlong timeout) {
    return output(env, syncular_client_poll_event((void *)(intptr_t)handle, timeout));
}
JNIEXPORT jbyteArray JNICALL JNI(answerHeaders)(JNIEnv *env, jobject self, jlong handle, jlong id, jbyteArray json) {
    char *text = input(env, json);
    if (!text) return NULL;
    char *result = syncular_client_provide_headers((void *)(intptr_t)handle, (uint64_t)id, text);
    free(text);
    return output(env, result);
}
JNIEXPORT void JNICALL JNI(beginClose)(JNIEnv *env, jobject self, jlong handle) {
    syncular_client_begin_close((void *)(intptr_t)handle);
}
JNIEXPORT void JNICALL JNI(close)(JNIEnv *env, jobject self, jlong handle) {
    syncular_client_close((void *)(intptr_t)handle);
}
