// Desktop-only PSD JNI. Existing Android PsdBridge remains untouched.
#include <jni.h>
#include <windows.h>
#include <cmath>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include "psd/PsdLayerReader.h"
#include "psd/PsdSession.h"

namespace {
struct Document { std::unique_ptr<vt::PsdSession> session; vt::ReadResult meta; };
std::mutex mutex;
std::unordered_map<jlong, std::shared_ptr<Document>> docs;
jlong nextId = 1;
void error(JNIEnv* e, const char* cls, const char* message) { jclass c = e->FindClass(cls); if (c) { e->ThrowNew(c, message); e->DeleteLocalRef(c); } }
std::shared_ptr<Document> get(JNIEnv* e, jlong id) {
    std::lock_guard<std::mutex> guard(mutex);
    auto it = docs.find(id);
    if (it == docs.end()) { error(e, "java/lang/IllegalStateException", "PSD handle is closed or invalid"); return {}; }
    return it->second; // retains session when close races with a decode
}
std::string pathUtf8(JNIEnv* e, jstring path) {
    if (!path) { error(e, "java/lang/IllegalArgumentException", "path is null"); return {}; }
    const jsize size = e->GetStringLength(path);
    const jchar* chars = e->GetStringChars(path, nullptr);
    if (!chars) return {};
    const wchar_t* input = reinterpret_cast<const wchar_t*>(chars);
    bool nul = false; for (jsize i=0; i<size; ++i) if (!chars[i]) nul = true;
    int n = !nul && size ? WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, input, size, nullptr, 0, nullptr, nullptr) : 0;
    std::string result(static_cast<size_t>(n), '\0');
    if (n) WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, input, size, result.data(), n, nullptr, nullptr);
    e->ReleaseStringChars(path, chars);
    if (!n) error(e, "java/lang/IllegalArgumentException", "Invalid UTF-16 path");
    return result;
}
}
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeOpen(JNIEnv* e, jobject, jstring path) {
    try {
        auto utf8 = pathUtf8(e, path); if (e->ExceptionCheck()) return 0;
        auto doc = std::make_shared<Document>();
        doc->meta = vt::readPsdLayers(utf8);
        if (!doc->meta.ok) { error(e, "java/io/IOException", doc->meta.error.c_str()); return 0; }
        std::string why; doc->session = vt::PsdSession::open(utf8, why);
        if (!doc->session) { error(e, "java/io/IOException", why.c_str()); return 0; }
        std::lock_guard<std::mutex> guard(mutex);
        if (nextId == INT64_MAX) { error(e, "java/lang/IllegalStateException", "PSD handle limit"); return 0; }
        jlong id = nextId++; docs.emplace(id, std::move(doc)); return id;
    } catch (const std::exception& ex) { error(e, "java/io/IOException", ex.what()); return 0; }
}
extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeGetLayerCount(JNIEnv* e, jobject, jlong id) {
    auto d = get(e,id); return d ? static_cast<jint>(d->meta.layers.size()) : 0;
}
// Additional metadata does not change the existing LayerInfo constructor/JNI ABI.
// This SDK does not expose every PSD effect; flags are observations, not a completeness certificate.
extern "C" JNIEXPORT jintArray JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeGetDocumentInfo(JNIEnv* e, jobject, jlong id) {
    auto d = get(e, id); if (!d) return nullptr;
    const jint values[] = {static_cast<jint>(d->meta.docWidth), static_cast<jint>(d->meta.docHeight),
                           static_cast<jint>(d->meta.bitsPerChannel), static_cast<jint>(d->meta.colorMode)};
    jintArray out = e->NewIntArray(4); if (out) e->SetIntArrayRegion(out, 0, 4, values);
    return out;
}
extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeGetLayerFeatures(JNIEnv* e, jobject, jlong id, jint index) {
    auto d = get(e, id); if (!d) return -1;
    if (index < 0 || static_cast<size_t>(index) >= d->meta.layers.size()) {
        error(e, "java/lang/IndexOutOfBoundsException", "PSD layer index"); return -1;
    }
    const auto& l = d->meta.layers[index];
    return (l.hasUserMask ? 1 : 0) | (l.hasVectorMask ? 2 : 0) | (l.hasSmartObject ? 4 : 0) | (l.isPassThrough ? 16 : 0);
}
extern "C" JNIEXPORT jobject JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeGetLayerInfo(JNIEnv* e, jobject, jlong id, jint index) {
    auto d = get(e,id); if (!d) return nullptr;
    if (index < 0 || static_cast<size_t>(index) >= d->meta.layers.size()) { error(e,"java/lang/IndexOutOfBoundsException","PSD layer index"); return nullptr; }
    const auto& l = d->meta.layers[index];
    jclass c = e->FindClass("com/vibetoon/nativebridge/LayerInfo"); if (!c) return nullptr;
    jmethodID ctor = e->GetMethodID(c,"<init>","(ILjava/lang/String;IIIIFZIILjava/lang/String;ZZ)V");
    if (!ctor) { e->DeleteLocalRef(c); return nullptr; }
    jstring name = e->NewString(reinterpret_cast<const jchar*>(l.name.data()), static_cast<jsize>(l.name.size()));
    jstring blend = e->NewStringUTF(l.blend); jobject obj = nullptr;
    if (name && blend) obj = e->NewObject(c,ctor,l.id,name,l.x,l.y,l.width,l.height,l.opacity,l.visible ? JNI_TRUE : JNI_FALSE,l.kind,l.parentId,blend,l.clipped ? JNI_TRUE : JNI_FALSE,l.hasAlphaChannel ? JNI_TRUE : JNI_FALSE);
    if (name) e->DeleteLocalRef(name); if (blend) e->DeleteLocalRef(blend); e->DeleteLocalRef(c); return obj;
}
// RGBA8 premultiplied/top-down, dimensions are derived from LayerInfo; offset 0 of direct slice.
extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeDecodeLayer(JNIEnv* e, jobject, jlong id, jint index, jobject buffer, jint stride) {
    try {
        auto d = get(e,id); if (!d) return -1;
        if (index < 0 || static_cast<size_t>(index) >= d->meta.layers.size()) { error(e,"java/lang/IndexOutOfBoundsException","PSD layer index"); return -1; }
        const auto& l = d->meta.layers[index];
        if (l.width <= 0 || l.height <= 0 || stride <= 0) { error(e,"java/lang/IllegalArgumentException","Empty layer or invalid stride"); return -1; }
        const uint64_t row = uint64_t(l.width)*4, need = uint64_t(l.height-1)*uint64_t(stride)+row;
        void* out = buffer ? e->GetDirectBufferAddress(buffer) : nullptr;
        jlong capacity = buffer ? e->GetDirectBufferCapacity(buffer) : -1;
        if (!out || row > uint64_t(stride) || capacity < 0 || need > uint64_t(capacity)) { error(e,"java/lang/IllegalArgumentException","Direct buffer too small or stride invalid"); return -1; }
        vt::DecodedLayer decoded;
        if (!d->session->decode(index, 1.0f, 32768, decoded) || decoded.width != l.width || decoded.height != l.height) { error(e,"java/io/IOException","PSD decode failed or dimensions exceed limit"); return -1; }
        auto* dst = static_cast<unsigned char*>(out);
        for (int y=0; y<l.height; ++y) std::memcpy(dst+size_t(y)*stride, decoded.rgba.data()+size_t(y)*row, size_t(row));
        return stride;
    } catch (const std::exception& ex) { error(e,"java/io/IOException",ex.what()); return -1; }
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeDecodeLayerScaled(
    JNIEnv* e, jobject, jlong id, jint index, jfloat scale, jint maxTex, jobject buffer) {
    try {
        auto d = get(e, id); if (!d) return nullptr;
        if (index < 0 || static_cast<size_t>(index) >= d->meta.layers.size()) {
            error(e, "java/lang/IndexOutOfBoundsException", "PSD layer index"); return nullptr;
        }
        const auto& l = d->meta.layers[index];
        if (l.width <= 0 || l.height <= 0 || !std::isfinite(scale) || scale <= 0.f || maxTex <= 0) return nullptr;
        void* out = buffer ? e->GetDirectBufferAddress(buffer) : nullptr;
        jlong capacity = buffer ? e->GetDirectBufferCapacity(buffer) : -1;
        if (!out || capacity <= 0) {
            error(e, "java/lang/IllegalArgumentException", "Direct buffer required"); return nullptr;
        }
        vt::DecodedLayer decoded;
        if (!d->session->decode(index, scale, maxTex, decoded) || decoded.width <= 0 || decoded.height <= 0) return nullptr;
        const size_t bytes = decoded.rgba.size();
        if (bytes > static_cast<size_t>(capacity)) {
            error(e, "java/lang/IllegalArgumentException", "Direct buffer too small for scaled decode"); return nullptr;
        }
        std::memcpy(out, decoded.rgba.data(), bytes);
        const jint dims[2] = {static_cast<jint>(decoded.width), static_cast<jint>(decoded.height)};
        jintArray res = e->NewIntArray(2);
        if (res) e->SetIntArrayRegion(res, 0, 2, dims);
        return res;
    } catch (const std::exception& ex) { error(e, "java/io/IOException", ex.what()); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_nativebridge_PsdNative_nativeClose(JNIEnv* e, jobject, jlong id) {
    std::shared_ptr<Document> old;
    { std::lock_guard<std::mutex> guard(mutex); auto it=docs.find(id); if (it == docs.end()) { error(e,"java/lang/IllegalStateException","PSD handle is closed or invalid"); return; } old = std::move(it->second); docs.erase(it); }
}
