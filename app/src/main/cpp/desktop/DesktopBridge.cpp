#include <jni.h>
#include <cstdint>
#include <exception>
#include <memory>
#include <string>
#include <vector>
#include "desktop/DesktopGlHost.h"

namespace {
void fail(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message.c_str());
}
DesktopGlHost* from(jlong handle) { return reinterpret_cast<DesktopGlHost*>(static_cast<intptr_t>(handle)); }
}
extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_desktop_NativeSmoke_ping(JNIEnv*, jobject) { return 2026; }
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_createHost(JNIEnv* env, jobject, jint w, jint h) {
    try {
        auto host = std::make_unique<DesktopGlHost>(); std::string error;
        if (!host->initialize(w, h, error)) { fail(env, error); return 0; }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(host.release()));
    } catch (const std::exception& e) { fail(env, e.what()); return 0; }
}
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_createTriangleHost(JNIEnv* env, jobject, jint w, jint h) {
    try {
        auto host = std::make_unique<DesktopGlHost>(); std::string error;
        if (!host->initialize(w, h, error, true)) { fail(env, error); return 0; }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(host.release()));
    } catch (const std::exception& e) { fail(env, e.what()); return 0; }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_resizeHost(JNIEnv* env, jobject, jlong handle, jint w, jint h) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    std::string error; if (!host->resize(w, h, error)) fail(env, error);
}
static jintArray render(JNIEnv* env, jlong handle, bool triangle, float angle) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return nullptr; }
    try {
        std::vector<unsigned char> rgba; bool needsMore = false; std::string error;
        if (!(triangle ? host->renderTriangle(rgba, angle, error) : host->render(rgba, needsMore, error))) { fail(env, error); return nullptr; }
        const int w = host->width(), h = host->height();
        std::vector<jint> argb(static_cast<size_t>(w) * h + 1);
        argb.back() = needsMore ? 1 : 0;
        for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
            const size_t src = (static_cast<size_t>(h - 1 - y) * w + x) * 4;
            // The preview is opaque; preserve GL's channel order and flip bottom-up rows.
            const uint32_t color = (static_cast<uint32_t>(rgba[src + 3]) << 24) |
                (static_cast<uint32_t>(rgba[src]) << 16) | (static_cast<uint32_t>(rgba[src + 1]) << 8) | rgba[src + 2];
            argb[static_cast<size_t>(y) * w + x] = static_cast<jint>(color);
        }
        jintArray out = env->NewIntArray(static_cast<jsize>(argb.size()));
        if (out) env->SetIntArrayRegion(out, 0, static_cast<jsize>(argb.size()), argb.data());
        return out;
    } catch (const std::exception& e) { fail(env, e.what()); return nullptr; }
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderHost(JNIEnv* env, jobject, jlong handle) {
    return render(env, handle, false, 0.f);
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderTriangleHost(JNIEnv* env, jobject, jlong handle, jfloat angle) {
    return render(env, handle, true, angle);
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_showLayer(JNIEnv* env, jobject, jlong handle, jint id, jint width, jint height, jobject buffer, jint stride) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    const uint64_t row = width > 0 ? uint64_t(width) * 4 : 0;
    const uint64_t need = height > 0 && stride > 0 ? uint64_t(height - 1) * uint64_t(stride) + row : 0;
    const jlong capacity = buffer ? env->GetDirectBufferCapacity(buffer) : -1;
    const auto* pixels = buffer ? static_cast<const unsigned char*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    if (!pixels || width <= 0 || height <= 0 || stride <= 0 || row > uint64_t(stride) || capacity < 0 || need > uint64_t(capacity)) { fail(env, "invalid direct RGBA buffer, dimensions or stride"); return; }
    try { std::string error; if (!host->showLayer(id, width, height, pixels, static_cast<size_t>(stride), error)) fail(env, error); }
    catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_uploadLayer(JNIEnv* env, jobject, jlong handle, jint id, jint width, jint height, jobject buffer, jint stride) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    const uint64_t row = width > 0 ? uint64_t(width) * 4 : 0;
    const uint64_t need = height > 0 && stride > 0 ? uint64_t(height - 1) * uint64_t(stride) + row : 0;
    const jlong capacity = buffer ? env->GetDirectBufferCapacity(buffer) : -1;
    const auto* pixels = buffer ? static_cast<const unsigned char*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    if (!pixels || width <= 0 || height <= 0 || stride <= 0 || row > uint64_t(stride) || capacity < 0 || need > uint64_t(capacity)) { fail(env, "invalid direct RGBA buffer, dimensions or stride"); return; }
    try { std::string error; if (!host->uploadLayer(id, width, height, pixels, static_cast<size_t>(stride), error)) fail(env, error); }
    catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_configureScene(
    JNIEnv* env, jobject, jlong handle, jint canvasWidth, jint canvasHeight,
    jintArray opsArray, jfloatArray paramsArray, jint itemCount,
    jint activeLayerId, jint activeWidth, jint activeHeight) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    if (itemCount < 0 || itemCount > 1024) { fail(env, "invalid scene item count"); return; }
    std::vector<jint> ops;
    std::vector<jfloat> params;
    if (itemCount > 0) {
        if (!opsArray || !paramsArray ||
            env->GetArrayLength(opsArray) < itemCount * 4 ||
            env->GetArrayLength(paramsArray) < itemCount * 8) {
            fail(env, "scene arrays shorter than itemCount"); return;
        }
        ops.resize(static_cast<size_t>(itemCount) * 4);
        params.resize(static_cast<size_t>(itemCount) * 8);
        env->GetIntArrayRegion(opsArray, 0, itemCount * 4, ops.data());
        if (env->ExceptionCheck()) return;
        env->GetFloatArrayRegion(paramsArray, 0, itemCount * 8, params.data());
        if (env->ExceptionCheck()) return;
    }
    try {
        std::string error;
        if (!host->configureScene(canvasWidth, canvasHeight,
                itemCount > 0 ? reinterpret_cast<const int*>(ops.data()) : nullptr,
                itemCount > 0 ? params.data() : nullptr,
                itemCount, activeLayerId, activeWidth, activeHeight, error)) {
            fail(env, error);
        }
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_dropLayers(JNIEnv* env, jobject, jlong handle, jintArray idsArray) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    if (!idsArray) { fail(env, "null layer ID array"); return; }
    const jsize count = env->GetArrayLength(idsArray);
    if (count < 0 || count > 4096) { fail(env, "invalid layer ID count"); return; }
    std::vector<jint> ids(static_cast<size_t>(count));
    if (count > 0) {
        env->GetIntArrayRegion(idsArray, 0, count, ids.data());
        if (env->ExceptionCheck()) return;
    }
    try {
        std::string error;
        if (!host->dropLayers(count > 0 ? reinterpret_cast<const int*>(ids.data()) : nullptr, count, error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_clearLayers(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    try { std::string error; if (!host->clearAllLayers(error)) fail(env, error); }
    catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_readLayerPixels(JNIEnv* env, jobject, jlong handle, jint layerId) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return nullptr; }
    try {
        std::vector<uint8_t> pixels; int w = 0, h = 0; std::string error;
        if (!host->readLayerPixels(layerId, pixels, w, h, error)) { fail(env, error); return nullptr; }
        jbyteArray out = env->NewByteArray(static_cast<jsize>(pixels.size()));
        if (out && !pixels.empty()) env->SetByteArrayRegion(out, 0, static_cast<jsize>(pixels.size()), reinterpret_cast<const jbyte*>(pixels.data()));
        return out;
    } catch (const std::exception& e) { fail(env, e.what()); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setPaintStyle(
    JNIEnv* env, jobject, jlong handle, jfloat r, jfloat g, jfloat b, jfloat opacity, jboolean alphaLock) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    try {
        std::string error;
        if (!host->setPaintStyle(r, g, b, opacity, alphaLock == JNI_TRUE, error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setCameraView(
    JNIEnv* env, jobject, jlong handle, jfloat zoom, jfloat panX, jfloat panY, jfloat rotDeg, jboolean flipX, jboolean flipY) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    try {
        std::string error;
        if (!host->setCameraView(zoom, panX, panY, rotDeg, flipX == JNI_TRUE, flipY == JNI_TRUE, error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setCanvasBackground(
    JNIEnv* env, jobject, jlong handle, jfloat r, jfloat g, jfloat b, jfloat a) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    try {
        std::string error;
        if (!host->setCanvasBackground(r, g, b, a, error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_desktop_NativeSmoke_sampleScreenPixel(
    JNIEnv* env, jobject, jlong handle, jint x, jint y) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return 0; }
    try {
        std::string error;
        const int color = host->sampleScreenPixel(x, y, error);
        if (!error.empty()) fail(env, error);
        return color;
    } catch (const std::exception& e) { fail(env, e.what()); return 0; }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_closeHost(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle); if (!host) return;
    if (!host->onOwnerThread()) { fail(env, "GL host must close on its owning thread"); return; }
    delete host;
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_penEvent(
    JNIEnv* env, jobject, jlong handle, jint phase, jint pointerId, jint pointerType, jint tool,
    jfloat x, jfloat y, jfloat pressure, jfloat tiltX, jfloat tiltY, jfloat radius) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    try {
        std::string error;
        if (!host->penEvent(phase, pointerId, pointerType, tool, x, y, pressure, tiltX, tiltY, radius, error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_copyShaderVerified(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return JNI_FALSE; }
    std::string error;
    const bool verified = host->copyShaderVerified(error);
    if (!error.empty()) fail(env, error);
    return verified ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_desktop_NativeSmoke_replaceLayerChecked(
    JNIEnv* env, jobject, jlong handle, jint id, jint width, jint height, jobject buffer) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return -99; }
    const auto* pixels = buffer ? static_cast<const unsigned char*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    const jlong capacity = buffer ? env->GetDirectBufferCapacity(buffer) : -1;
    if (!pixels || width <= 0 || height <= 0 || width > 4096 || height > 4096 ||
        int64_t(width) * height * 4 > capacity) { fail(env, "invalid replacement buffer"); return -99; }
    try {
        std::string error; const int result = host->replaceLayerChecked(id, width, height, pixels, error);
        if (!error.empty()) fail(env, error);
        return result;
    } catch (const std::exception& e) { fail(env, e.what()); return -99; }
}

// Smoke injection marks the host as lost; subsequent calls use the production loss path.
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_injectContextLossForSmoke(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle); if (!host) { fail(env, "null host"); return; }
    std::string error; if (!host->injectContextLossForSmoke(error)) fail(env, error);
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_textureGeneration(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle); if (!host || !host->onOwnerThread()) { fail(env, "invalid host or owner thread"); return 0; }
    return static_cast<jlong>(host->textureGeneration());
}
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_layerGeneration(JNIEnv* env, jobject, jlong handle, jint layerId) {
    auto* host = from(handle); if (!host || !host->onOwnerThread()) { fail(env, "invalid host or owner thread"); return 0; }
    return static_cast<jlong>(host->layerGeneration(layerId));
}
extern "C" JNIEXPORT jbyteArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_takeStrokePatch(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle); if (!host || !host->onOwnerThread()) { fail(env, "invalid host or owner thread"); return nullptr; }
    try {
        auto data = host->takeStrokePatch();
        if (data.empty()) return nullptr;
        jbyteArray result = env->NewByteArray(static_cast<jsize>(data.size()));
        if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(data.size()), reinterpret_cast<const jbyte*>(data.data()));
        return result;
    } catch (const std::exception& e) { fail(env, e.what()); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_restoreStrokePatch(JNIEnv* env, jobject, jlong handle, jlong generation, jint x, jint y, jint w, jint h, jbyteArray bytes) {
    auto* host = from(handle); if (!host || !bytes) { fail(env, "invalid stroke patch"); return; }
    const jsize size = env->GetArrayLength(bytes);
    if (size <= 0 || size > 8 * 1024 * 1024) { fail(env, "invalid stroke patch size"); return; }
    try {
        std::vector<unsigned char> pixels(static_cast<size_t>(size));
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(pixels.data()));
        if (env->ExceptionCheck()) return;
        std::string error;
        if (!host->restoreStrokePatch(generation, x, y, w, h, pixels.data(), pixels.size(), error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_restoreLayerStrokePatch(JNIEnv* env, jobject, jlong handle, jint layerId, jlong generation, jint x, jint y, jint w, jint h, jbyteArray bytes) {
    auto* host = from(handle); if (!host || !bytes) { fail(env, "invalid stroke patch"); return; }
    const jsize size = env->GetArrayLength(bytes);
    if (size <= 0 || size > 8 * 1024 * 1024) { fail(env, "invalid stroke patch size"); return; }
    try {
        std::vector<unsigned char> pixels(static_cast<size_t>(size));
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(pixels.data()));
        if (env->ExceptionCheck()) return;
        std::string error;
        if (!host->restoreLayerStrokePatch(layerId, generation, x, y, w, h, pixels.data(), pixels.size(), error)) fail(env, error);
    } catch (const std::exception& e) { fail(env, e.what()); }
}
