// Очередь отложенных загрузок слоёв (`com.vibetoon.nativebridge.RenderNative`).
//
// GPU-части здесь нет: пиксели складываются в потокобезопасную очередь ядра, а
// Direct3D 11-хост забирает их при следующей загрузке слоя. Так сохраняется
// прежний контракт «глобальная очередь -> хост потребляет при отрисовке», но без
// глобального GL-контекста и без промежуточных копий через GPU.
#include <jni.h>

#include <cstdint>
#include <exception>
#include <string>

#include "render/core/PendingUploads.h"

namespace {
void fail(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message.c_str());
}

bool directPixels(JNIEnv* env, jobject buffer, jint width, jint height, jint stride, const uint8_t** pixels,
                  std::string& error) {
    *pixels = nullptr;
    const int64_t row = width > 0 ? int64_t(width) * 4 : 0;
    const int64_t need = height > 0 && stride > 0 ? int64_t(height - 1) * int64_t(stride) + row : 0;
    const jlong capacity = buffer ? env->GetDirectBufferCapacity(buffer) : -1;
    const auto* address = buffer ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    if (!address || width <= 0 || height <= 0 || stride <= 0 || row > int64_t(stride) || capacity < 0 ||
        need > int64_t(capacity)) {
        error = "invalid direct RGBA buffer, dimensions or stride";
        return false;
    }
    *pixels = address;
    return true;
}
}  // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_nativebridge_RenderNative_uploadBitmap(
    JNIEnv* env, jobject, jint layer, jobject buffer, jint width, jint height, jint stride) {
    const uint8_t* pixels = nullptr;
    std::string error;
    if (!directPixels(env, buffer, width, height, stride, &pixels, error)) {
        fail(env, error);
        return JNI_FALSE;
    }
    try {
        return vt::pending::upload(layer, pixels, width, height, stride) != 0 ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_nativebridge_RenderNative_uploadBitmapIfCurrent(
    JNIEnv* env, jobject, jint layer, jobject buffer, jint width, jint height, jint stride, jlong ticket) {
    const uint8_t* pixels = nullptr;
    std::string error;
    if (!directPixels(env, buffer, width, height, stride, &pixels, error)) {
        fail(env, error);
        return JNI_FALSE;
    }
    try {
        return vt::pending::uploadIfCurrent(layer, pixels, width, height, stride, static_cast<uint64_t>(ticket))
                   ? JNI_TRUE
                   : JNI_FALSE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

// Теневая копия слоя для undo идёт в ту же очередь: у D3D11 нет отдельного «shadow» пути.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_nativebridge_RenderNative_uploadShadowBitmap(
    JNIEnv* env, jobject, jint layer, jobject buffer, jint width, jint height, jint stride) {
    const uint8_t* pixels = nullptr;
    std::string error;
    if (!directPixels(env, buffer, width, height, stride, &pixels, error)) {
        fail(env, error);
        return JNI_FALSE;
    }
    try {
        return vt::pending::upload(layer, pixels, width, height, stride) != 0 ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_nativebridge_RenderNative_uploadPendingFor(JNIEnv* env,
                                                                                                  jobject,
                                                                                                  jint layer) {
    try {
        return vt::pending::hasPending(layer) ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_nativebridge_RenderNative_textureUploadTicket(JNIEnv* env,
                                                                                                  jobject,
                                                                                                  jint layer) {
    try {
        return static_cast<jlong>(vt::pending::ticket(layer));
    } catch (const std::exception& e) {
        fail(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_nativebridge_RenderNative_pendingUploadBytes(JNIEnv* env,
                                                                                                  jobject) {
    try {
        return static_cast<jlong>(vt::pending::totalBytes());
    } catch (const std::exception& e) {
        fail(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_nativebridge_RenderNative_clearPendingUploads(JNIEnv* env,
                                                                                                  jobject) {
    try {
        vt::pending::clear();
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}
