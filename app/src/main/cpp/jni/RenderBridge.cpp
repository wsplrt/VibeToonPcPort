// JNI для рендерера. Все вызовы (кроме create) приходят из GL-потока.
// Указатель на Renderer хранится в Kotlin как Long.
#include "render/MeshPackPolicy.h"
#include "render/PackPolicy.h"
#ifndef _WIN32
#include <android/bitmap.h>
#else
#include <limits>
#endif
#include <jni.h>
#include <cstring>
#include <new>
#include <vector>

#include "render/Renderer.h"
#include "render/UploadBufferPolicy.h"
#include "render/UploadQueue.h"

namespace {
vt::Renderer* R(jlong h) { return reinterpret_cast<vt::Renderer*>(h); }
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_vibetoon_nativebridge_RenderNative_create(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new vt::Renderer());
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_destroy(JNIEnv*, jobject, jlong h) {
    if (!h) return;
    R(h)->release();  // вызывать с текущим GL-контекстом
    delete R(h);
}

JNIEXPORT jint JNICALL
Java_com_vibetoon_nativebridge_RenderNative_initGL(JNIEnv*, jobject, jlong h) {
    return R(h)->initGL();
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setViewport(JNIEnv*, jobject, jlong h, jint w, jint hh) {
    R(h)->setViewport(w, hh);
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setCanvas(JNIEnv*, jobject, jlong h, jint w, jint hh) {
    R(h)->setCanvas(w, hh);
}

// ops: n*4 int (op, layerId, blend, flags); params: n*8 float (a, b, c, d, tx, ty, opacity, 0)
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setScene(JNIEnv* env, jobject, jlong h,
                                                      jintArray ops, jfloatArray params) {
    if (!ops || !params) { R(h)->setScene(nullptr, nullptr, 0); return; }
    // спринт 65: несогласованные длины - применяется целый префикс операций (раньше выход: оставалась прежняя сцена)
    const int n = vt::pack::fixedPrefix(env->GetArrayLength(ops) / 4, env->GetArrayLength(params), 8);
    jint* o = env->GetIntArrayElements(ops, nullptr);
    jfloat* p = env->GetFloatArrayElements(params, nullptr);
    if (o && p) R(h)->setScene(o, p, n);
    if (p) env->ReleaseFloatArrayElements(params, p, JNI_ABORT);
    if (o) env->ReleaseIntArrayElements(ops, o, JNI_ABORT);
}

// Warp: ids - слои, offsets - по 32 float (16 точек x 2) на слой
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setWarps(JNIEnv* env, jobject, jlong h, jintArray ids, jfloatArray offsets) {
    if (!ids || !offsets) { R(h)->setWarps(nullptr, nullptr, 0); return; }
    // спринт 65: обрезанный массив - целые записи применяются, остальные сбрасываются (раньше оставались прежние: «залипание»)
    const int n = vt::pack::fixedPrefix(env->GetArrayLength(ids), env->GetArrayLength(offsets), 32);
    jint* i = env->GetIntArrayElements(ids, nullptr);
    jfloat* o = env->GetFloatArrayElements(offsets, nullptr);
    if (i && o) R(h)->setWarps(i, o, n); else R(h)->setWarps(nullptr, nullptr, 0);
    if (o) env->ReleaseFloatArrayElements(offsets, o, JNI_ABORT);
    if (i) env->ReleaseIntArrayElements(ids, i, JNI_ABORT);
}

// Perspective: ids - слои, mats - по 9 float (3x3 по столбцам) на слой
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setPerspectives(JNIEnv* env, jobject, jlong h, jintArray ids, jfloatArray mats) {
    if (!ids || !mats) { R(h)->setPerspectives(nullptr, nullptr, 0); return; }
    // спринт 65: обрезанный массив - целые записи применяются, остальные сбрасываются (раньше оставались прежние: «залипание»)
    const int n = vt::pack::fixedPrefix(env->GetArrayLength(ids), env->GetArrayLength(mats), 9);
    jint* i = env->GetIntArrayElements(ids, nullptr);
    jfloat* m = env->GetFloatArrayElements(mats, nullptr);
    if (i && m) R(h)->setPerspectives(i, m, n); else R(h)->setPerspectives(nullptr, nullptr, 0);
    if (m) env->ReleaseFloatArrayElements(mats, m, JNI_ABORT);
    if (i) env->ReleaseIntArrayElements(ids, i, JNI_ABORT);
}

// Эффекты слоёв: ids - слои, counts - число эффектов на слой, data - по 10 float на эффект
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setEffects(JNIEnv* env, jobject, jlong h, jintArray ids, jintArray counts, jfloatArray data) {
    if (!ids || !counts || !data) { R(h)->setEffects(nullptr, nullptr, 0, nullptr); return; }
    const jsize declared = env->GetArrayLength(ids) < env->GetArrayLength(counts) ? env->GetArrayLength(ids) : env->GetArrayLength(counts);
    jint* i = env->GetIntArrayElements(ids, nullptr);
    jint* c = env->GetIntArrayElements(counts, nullptr);
    jfloat* d = env->GetFloatArrayElements(data, nullptr);
    if (i && c && d) {
        // спринт 65: отрицательный счётчик раньше уменьшал требуемую длину - чтение за концом массива. Теперь - префикс
        // слоёв, чьи эффекты целиком есть в данных; отрицательный счётчик = 0 эффектов
        const int n = vt::pack::effectPrefix(c, declared, env->GetArrayLength(data));
        R(h)->setEffects(i, c, n, d);
    } else {
        R(h)->setEffects(nullptr, nullptr, 0, nullptr);
    }
    if (d) env->ReleaseFloatArrayElements(data, d, JNI_ABORT);
    if (c) env->ReleaseIntArrayElements(counts, c, JNI_ABORT);
    if (i) env->ReleaseIntArrayElements(ids, i, JNI_ABORT);
}

// Turbulent Displace: ids - слои, data - по 4 float (intensity, size, complexity, seed) на слой
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setTurbulence(JNIEnv* env, jobject, jlong h, jintArray ids, jfloatArray data) {
    if (!ids || !data) { R(h)->setTurbulence(nullptr, nullptr, 0); return; }
    // спринт 65: обрезанный массив - целые записи применяются, остальные сбрасываются (раньше оставались прежние: «залипание»)
    const int n = vt::pack::fixedPrefix(env->GetArrayLength(ids), env->GetArrayLength(data), 4);
    jint* i = env->GetIntArrayElements(ids, nullptr);
    jfloat* d = env->GetFloatArrayElements(data, nullptr);
    if (i && d) R(h)->setTurbulence(i, d, n); else R(h)->setTurbulence(nullptr, nullptr, 0);
    if (d) env->ReleaseFloatArrayElements(data, d, JNI_ABORT);
    if (i) env->ReleaseIntArrayElements(ids, i, JNI_ABORT);
}

// Mesh: ids - слои; counts - [вершин, треугольников] на слой; verts - по 4 float на вершину; tris - индексы
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setMeshes(JNIEnv* env, jobject, jlong h, jintArray ids, jintArray counts,
                                                      jfloatArray verts, jintArray tris) {
    if (!ids || !counts || !verts || !tris) { R(h)->setMeshes(nullptr, nullptr, 0, nullptr, nullptr); return; }
    // спринт 65: короткий counts - сетки без счётчиков сбрасываются (раньше выход и прежние сетки «залипали»)
    const jsize n = vt::pack::fixedPrefix(env->GetArrayLength(ids), env->GetArrayLength(counts), 2);
    jint* i = env->GetIntArrayElements(ids, nullptr);
    jint* c = env->GetIntArrayElements(counts, nullptr);
    jfloat* v = env->GetFloatArrayElements(verts, nullptr);
    jint* t = env->GetIntArrayElements(tris, nullptr);
    if (i && c && v && t) {
        // спринт 43: сетки проверяются по одной - рассогласование в конце пакета не сбрасывает предыдущие сетки
        const int fit = vt::meshpack::fittingPrefix(c, n, env->GetArrayLength(verts), env->GetArrayLength(tris));
        R(h)->setMeshes(i, c, fit, v, t);
    } else {
        R(h)->setMeshes(nullptr, nullptr, 0, nullptr, nullptr);
    }
    if (t) env->ReleaseIntArrayElements(tris, t, JNI_ABORT);
    if (v) env->ReleaseFloatArrayElements(verts, v, JNI_ABORT);
    if (c) env->ReleaseIntArrayElements(counts, c, JNI_ABORT);
    if (i) env->ReleaseIntArrayElements(ids, i, JNI_ABORT);
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setCamera(JNIEnv*, jobject, jlong h, jfloat zoom,
                                                       jfloat panX, jfloat panY, jfloat rotDeg,
                                                       jboolean flipX, jboolean flipY) {
    R(h)->setCamera(zoom, panX, panY, rotDeg, flipX == JNI_TRUE, flipY == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setBackground(JNIEnv*, jobject, jlong h, jint argb) {
    const unsigned c = static_cast<unsigned>(argb);
    R(h)->setBackground(((c >> 16) & 0xFF) / 255.f, ((c >> 8) & 0xFF) / 255.f, (c & 0xFF) / 255.f,
                        ((c >> 24) & 0xFF) / 255.f);
}

// Передаёт Bitmap (RGBA_8888, premultiplied alpha, как выдаёт BitmapFactory) в очередь загрузки
// текстур: пиксели копируются построчно с учётом stride, дальше путь тот же, что у слоёв PSD.
// Возвращает false, если формат не RGBA_8888 или Bitmap нельзя заблокировать.
#ifndef _WIN32
static jboolean uploadBitmap(JNIEnv* env, jint layerId, jobject bitmap, bool checked, uint64_t ticket, bool shadow = false) {
    AndroidBitmapInfo info;
    if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width == 0 || info.height == 0) return JNI_FALSE;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) return JNI_FALSE;

    vt::PendingUpload up;
    up.layerId = layerId;
    up.width = static_cast<int>(info.width);
    up.height = static_cast<int>(info.height);
    const size_t total = static_cast<size_t>(info.width) * info.height * 4;
    // Спринт 31: буфер из пула (без нового выделения на каждый кадр видео/рисунка); без stride-выравнивания - один memcpy.
    try { up.rgba = vt::uploadQueue::acquireBuffer(total); }
    catch (const std::bad_alloc&) { AndroidBitmap_unlockPixels(env, bitmap); return JNI_FALSE; }
    const auto* src = static_cast<const uint8_t*>(pixels);
    if (vt::uploadbuf::singleCopy(info.stride, info.width)) {
        std::memcpy(up.rgba.data(), src, total);
    } else {
        for (uint32_t y = 0; y < info.height; ++y) {
            std::memcpy(&up.rgba[static_cast<size_t>(y) * info.width * 4], src + static_cast<size_t>(y) * info.stride,
                        static_cast<size_t>(info.width) * 4);
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    // 0.4.0: альфа-канал для hit-test считается здесь (поток загрузчика), а не проходом по всем пикселям на GL-потоке;
    // не хватило памяти - GL-поток посчитает его сам, как раньше
    if (!shadow) {
        try {
            const size_t px = static_cast<size_t>(info.width) * info.height;
            up.alpha.resize(px);
            const uint8_t* rgba = up.rgba.data();
            uint8_t* a = up.alpha.data();
            for (size_t i = 0; i < px; ++i) a[i] = rgba[i * 4 + 3];
        } catch (const std::bad_alloc&) { up.alpha = std::vector<uint8_t>(); }
    }
    if (shadow) { vt::uploadQueue::pushShadow(std::move(up)); return JNI_TRUE; }
    if (checked) {
        // pushIfCurrent при отказе буфер не забирает: устаревший кадр возвращает память в пул
        if (vt::uploadQueue::pushIfCurrent(std::move(up), ticket)) return JNI_TRUE;
        vt::uploadQueue::recycleBuffer(std::move(up.rgba));
        return JNI_FALSE;
    }
    vt::uploadQueue::push(std::move(up));
    return JNI_TRUE;
}

#else
// Desktop buffers start at offset zero of the supplied direct ByteBuffer/slice.
// Rows are top-down premultiplied RGBA8. The caller's position/limit are not used.
static jboolean uploadDirect(JNIEnv* env, jint layerId, jobject buffer, jint width, jint height, jint stride,
                             bool checked, uint64_t ticket, bool shadow) {
    if (!buffer || width <= 0 || height <= 0 || stride <= 0) return JNI_FALSE;
    const uint64_t row = static_cast<uint64_t>(width) * 4;
    const uint64_t required = static_cast<uint64_t>(height - 1) * static_cast<uint64_t>(stride) + row;
    const uint64_t total = row * static_cast<uint64_t>(height);
    if (row > static_cast<uint64_t>(stride) || required > static_cast<uint64_t>(INT64_MAX) ||
        total > static_cast<uint64_t>(std::numeric_limits<size_t>::max())) return JNI_FALSE;
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    const auto* pixels = static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (!pixels || capacity < 0 || static_cast<uint64_t>(capacity) < required) return JNI_FALSE;
    try {
        vt::PendingUpload up; up.layerId = layerId; up.width = width; up.height = height;
        up.rgba = vt::uploadQueue::acquireBuffer(static_cast<size_t>(total));
        for (int y = 0; y < height; ++y)
            std::memcpy(up.rgba.data() + static_cast<size_t>(y) * row, pixels + static_cast<size_t>(y) * stride, static_cast<size_t>(row));
        if (!shadow) {
            up.alpha.resize(static_cast<size_t>(width) * height);
            for (size_t i = 0; i < up.alpha.size(); ++i) up.alpha[i] = up.rgba[i * 4 + 3];
        }
        if (shadow) { vt::uploadQueue::pushShadow(std::move(up)); return JNI_TRUE; }
        if (checked && !vt::uploadQueue::pushIfCurrent(std::move(up), ticket)) {
            vt::uploadQueue::recycleBuffer(std::move(up.rgba)); return JNI_FALSE;
        }
        if (!checked) vt::uploadQueue::push(std::move(up));
        return JNI_TRUE;
    } catch (const std::exception&) { return JNI_FALSE; }
}
#endif

#ifdef _WIN32
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadBitmap(JNIEnv* env, jobject, jint id, jobject buffer, jint w, jint h, jint stride) {
    return uploadDirect(env, id, buffer, w, h, stride, false, 0, false);
}
#else
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadBitmap(JNIEnv* env, jobject, jint layerId, jobject bitmap) {
    return uploadBitmap(env, layerId, bitmap, false, 0);
}
#endif
// Спринт 65: в очереди ещё есть загрузка для слоя (рисунок кадра не лёг в текстуру) - Kotlin ждёт её перед записью.
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadPendingFor(JNIEnv*, jobject, jint layerId) {
    return vt::uploadQueue::pendingFor(layerId) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jlong JNICALL
Java_com_vibetoon_nativebridge_RenderNative_textureUploadTicket(JNIEnv*, jobject, jint layerId) {
    return static_cast<jlong>(vt::uploadQueue::ticket(layerId));
}
#ifdef _WIN32
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadBitmapIfCurrent(JNIEnv* env, jobject, jint id, jobject buffer, jint w, jint h, jint stride, jlong ticket) {
    return uploadDirect(env, id, buffer, w, h, stride, true, static_cast<uint64_t>(ticket), false);
}
#else
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadBitmapIfCurrent(JNIEnv* env, jobject, jint layerId, jobject bitmap, jlong ticket) {
    return uploadBitmap(env, layerId, bitmap, true, static_cast<uint64_t>(ticket));
}
#endif

// Теневая текстура участника символа: используется только ближайшим снимком символа (kCaptureShadow),
// текстура слоя в редакторе не меняется.
#ifdef _WIN32
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadShadowBitmap(JNIEnv* env, jobject, jint id, jobject buffer, jint w, jint h, jint stride) {
    return uploadDirect(env, id, buffer, w, h, stride, false, 0, true);
}
#else
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_uploadShadowBitmap(JNIEnv* env, jobject, jint layerId, jobject bitmap) {
    return uploadBitmap(env, layerId, bitmap, false, 0, true);
}
#endif

// Сколько байт ждёт загрузки в GPU (ограничение памяти при массовом восстановлении текстур).
JNIEXPORT jlong JNICALL
Java_com_vibetoon_nativebridge_RenderNative_pendingUploadBytes(JNIEnv*, jobject) {
    return static_cast<jlong>(vt::uploadQueue::bytes());
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setInteractive(JNIEnv*, jobject, jlong h, jboolean on) {
    R(h)->setInteractive(on == JNI_TRUE);
}

// 0.4.0: идёт Play - рисунки кадра загружаются в текстуры за один кадр GL (UploadBudgetPolicy).
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setPlayback(JNIEnv*, jobject, jlong h, jboolean on) {
    R(h)->setPlayback(on == JNI_TRUE);
}

// 0.5.0: «Разрешение при Play» - доля стороны буфера сцены во время Play (PlaybackScalePolicy.h).
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setPlaybackScale(JNIEnv*, jobject, jlong h, jfloat scale) {
    R(h)->setPlaybackScale(static_cast<float>(scale));
}

// Формы символов для экземпляров: применяется вместе со сценой (тот же кадр GL).
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setTextureAliases(JNIEnv* env, jobject, jlong h, jintArray ids, jintArray prim, jintArray fb, jfloatArray rects) {
    if (!ids || !prim || !fb || !rects) { R(h)->setTextureAliases(nullptr, nullptr, nullptr, nullptr, 0); return; }
    const jsize n = env->GetArrayLength(ids);
    if (env->GetArrayLength(prim) < n || env->GetArrayLength(fb) < n || env->GetArrayLength(rects) < n * 8) return;
    std::vector<jint> a(n), b(n), c(n);
    std::vector<jfloat> r(static_cast<size_t>(n) * 8);
    if (n > 0) {
        env->GetIntArrayRegion(ids, 0, n, a.data());
        env->GetIntArrayRegion(prim, 0, n, b.data());
        env->GetIntArrayRegion(fb, 0, n, c.data());
        env->GetFloatArrayRegion(rects, 0, n * 8, r.data());
    }
    R(h)->setTextureAliases(reinterpret_cast<const int*>(a.data()), reinterpret_cast<const int*>(b.data()),
                            reinterpret_cast<const int*>(c.data()), r.data(), static_cast<int>(n));
}

// Спринт 45: обрезка слоёв (вкладка «Обрезка»): id и по 4 числа l, t, r, b в долях текстуры.
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setCrops(JNIEnv* env, jobject, jlong h, jintArray ids, jfloatArray rects) {
    if (!ids || !rects) { R(h)->setCrops(nullptr, nullptr, 0); return; }
    const jsize n = env->GetArrayLength(ids);
    if (env->GetArrayLength(rects) < n * 4) return;
    std::vector<jint> a(n);
    std::vector<jfloat> r(static_cast<size_t>(n) * 4);
    if (n > 0) {
        env->GetIntArrayRegion(ids, 0, n, a.data());
        env->GetFloatArrayRegion(rects, 0, n * 4, r.data());
    }
    R(h)->setCrops(reinterpret_cast<const int*>(a.data()), r.data(), static_cast<int>(n));
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_dropTextures(JNIEnv* env, jobject, jlong h, jintArray ids) {
    if (!ids) return;
    const jsize n = env->GetArrayLength(ids);
    std::vector<jint> a(n);
    if (n > 0) env->GetIntArrayRegion(ids, 0, n, a.data());
    R(h)->dropTextures(reinterpret_cast<const int*>(a.data()), static_cast<int>(n));
}

// Пакет 29: бюджет GPU-памяти под текстуры (байты), считается в Kotlin по памяти устройства.
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setTextureBudget(JNIEnv*, jobject, jlong h, jlong bytes) {
    R(h)->setTextureBudget(static_cast<int64_t>(bytes));
}

// [занято, бюджет] в байтах.
JNIEXPORT jlongArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_textureMemory(JNIEnv* env, jobject, jlong h) {
    const jlong v[2] = {static_cast<jlong>(R(h)->textureBytesUsed()), static_cast<jlong>(R(h)->textureBudget())};
    jlongArray out = env->NewLongArray(2);
    if (out) env->SetLongArrayRegion(out, 0, 2, v);
    return out;
}

// Текстуры, которые можно вытеснить при нехватке памяти (Kotlin их восстановит). null - ни одной.
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setEvictable(JNIEnv* env, jobject, jlong h, jintArray ids) {
    const jsize n = ids ? env->GetArrayLength(ids) : 0;
    std::vector<jint> a(n);
    if (n > 0) env->GetIntArrayRegion(ids, 0, n, a.data());
    R(h)->setEvictable(reinterpret_cast<const int*>(a.data()), static_cast<int>(n));
}

// События памяти текстур [вид, id, ...] с прошлого вызова или null (их нет - без выделения памяти).
JNIEXPORT jintArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_takeTextureEvents(JNIEnv* env, jobject, jlong h) {
    std::vector<int> ev;
    R(h)->takeTextureEvents(ev);
    if (ev.empty()) return nullptr;
    jintArray out = env->NewIntArray(static_cast<jsize>(ev.size()));
    if (out) env->SetIntArrayRegion(out, 0, static_cast<jsize>(ev.size()), reinterpret_cast<const jint*>(ev.data()));
    return out;
}

// Отбрасывает ещё не загруженные в GPU текстуры предыдущего проекта
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_clearPendingUploads(JNIEnv*, jobject) {
    vt::uploadQueue::clear();
}

// Смена проекта: старые GPU-текстуры слоёв удаляются (иначе миниатюра нового слоя берёт картинку из прошлого проекта)
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_clearTextures(JNIEnv*, jobject, jlong h) {
    R(h)->clearTextures();
}

// quad: 8 float (4 угла рамки выделения в координатах холста) или null
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_setSelection(JNIEnv* env, jobject, jlong h, jfloatArray quad) {
    const int n = quad ? env->GetArrayLength(quad) / 8 : 0;
    if (n <= 0) {
        R(h)->setSelection(nullptr, 0);
        return;
    }
    jfloat* q = env->GetFloatArrayElements(quad, nullptr);
    if (!q) { R(h)->setSelection(nullptr, 0); return; }
    R(h)->setSelection(q, n);
    env->ReleaseFloatArrayElements(quad, q, JNI_ABORT);
}

JNIEXPORT jint JNICALL
Java_com_vibetoon_nativebridge_RenderNative_hitTest(JNIEnv*, jobject, jlong h, jfloat x, jfloat y) {
    return R(h)->hitTest(x, y);
}

// Альфа слоя: первые 8 байт - ширина и высота (int32, little-endian), дальше по байту на пиксель; null - нет текстуры
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_layerAlpha(JNIEnv* env, jobject, jlong h, jint layerId) {
    int w = 0, hh = 0;
    const uint8_t* a = R(h)->layerAlpha(layerId, w, hh);
    if (!a || w <= 0 || hh <= 0) return nullptr;
    const jsize n = static_cast<jsize>(w) * hh;
    jbyteArray out = env->NewByteArray(8 + n);
    if (!out) return nullptr;
    jbyte head[8];
    for (int i = 0; i < 4; ++i) { head[i] = static_cast<jbyte>((w >> (8 * i)) & 0xFF); head[4 + i] = static_cast<jbyte>((hh >> (8 * i)) & 0xFF); }
    env->SetByteArrayRegion(out, 0, 8, head);
    env->SetByteArrayRegion(out, 8, n, reinterpret_cast<const jbyte*>(a));
    return out;
}

// Миниатюра слоя: size*size*4 байта RGBA premultiplied (строка 0 - верх); null - слой не загружен
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_layerThumb(JNIEnv* env, jobject, jlong h, jint layerId, jint size) {
    std::vector<uint8_t> px;
    if (!R(h)->layerThumb(layerId, size, px)) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(px.size()));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(px.size()), reinterpret_cast<const jbyte*>(px.data()));
    return out;
}

// Пиксели слоя: первые 8 байт - ширина и высота (int32 LE), дальше RGBA premultiplied; null - нет текстуры
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_layerPixels(JNIEnv* env, jobject, jlong h, jint layerId) {
    std::vector<uint8_t> px;
    int w = 0, hh = 0;
    if (!R(h)->readLayerPixels(layerId, px, w, hh)) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(8 + px.size()));
    if (!out) return nullptr;
    jbyte head[8];
    for (int i = 0; i < 4; ++i) { head[i] = static_cast<jbyte>((w >> (8 * i)) & 0xFF); head[4 + i] = static_cast<jbyte>((hh >> (8 * i)) & 0xFF); }
    env->SetByteArrayRegion(out, 0, 8, head);
    env->SetByteArrayRegion(out, 8, static_cast<jsize>(px.size()), reinterpret_cast<const jbyte*>(px.data()));
    return out;
}

// Размер текстуры слоя в пикселях: [w, h] или null, если текстура ещё не загружена. Только из GL-потока.
JNIEXPORT jintArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_layerSize(JNIEnv* env, jobject, jlong h, jint layerId) {
    int w = 0, hh = 0;
    R(h)->layerAlpha(layerId, w, hh);
    if (w <= 0 || hh <= 0) return nullptr;
    jintArray out = env->NewIntArray(2);
    if (!out) return nullptr;
    const jint v[2] = {w, hh};
    env->SetIntArrayRegion(out, 0, 2, v);
    return out;
}

// Рисование (только из GL-потока): начало штриха; mode 0 - CAP_OPACITY, 1 - ACCUMULATE, 2 - ластик; shape 0 - круг, 1 - квадрат
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintBegin(JNIEnv* env, jobject, jlong h, jint layerId, jint mode, jfloat opacity, jboolean alphaLock,
                                                      jfloat r, jfloat g, jfloat b, jint shape, jfloat hardness,
                                                      jint grainKind, jint grainMode, jfloat grainScale, jfloat grainContrast, jfloat roundness, jint curve, jbyteArray grain) {
    vt::Renderer::BrushPreset p;
    p.shape = shape; p.hardness = hardness; p.grainKind = grainKind; p.grainMode = grainMode;
    p.grainScale = grainScale; p.grainContrast = grainContrast; p.roundness = roundness; p.curve = curve;
    jbyte* gb = nullptr;
    if (grain && env->GetArrayLength(grain) >= vt::Renderer::kGrainSize * vt::Renderer::kGrainSize) gb = env->GetByteArrayElements(grain, nullptr);
    R(h)->applyStagedExt(p);   // 0.3.0: кончик/узор/режим своей кисти (stageBrushExt в том же событии GL-потока)
    const bool ok = R(h)->paintBegin(layerId, mode, opacity, alphaLock == JNI_TRUE, r, g, b, p, reinterpret_cast<const uint8_t*>(gb));
    if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Превью кисти w x h (RGBA premultiplied, строка 0 - верх); null - не удалось
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_brushPreview(JNIEnv* env, jobject, jlong h, jint mode, jfloat r, jfloat g, jfloat b,
                                                        jint shape, jfloat hardness, jint grainKind, jint grainMode, jfloat grainScale,
                                                        jfloat grainContrast, jfloat roundness, jint curve, jbyteArray grain, jfloatArray dabs, jint count, jint w, jint hh) {
    if (!dabs || count <= 0 || env->GetArrayLength(dabs) < count * vt::Renderer::kDabStride) return nullptr;
    vt::Renderer::BrushPreset p;
    p.shape = shape; p.hardness = hardness; p.grainKind = grainKind; p.grainMode = grainMode;
    p.grainScale = grainScale; p.grainContrast = grainContrast; p.roundness = roundness; p.curve = curve;
    jbyte* gb = nullptr;
    if (grain && env->GetArrayLength(grain) >= vt::Renderer::kGrainSize * vt::Renderer::kGrainSize) gb = env->GetByteArrayElements(grain, nullptr);
    R(h)->applyStagedExt(p);
    jfloat* d = env->GetFloatArrayElements(dabs, nullptr);
    if (!d) { if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT); return nullptr; }
    std::vector<uint8_t> px;
    const bool ok = R(h)->brushPreview(mode, r, g, b, p, reinterpret_cast<const uint8_t*>(gb), d, count, w, hh, px);
    env->ReleaseFloatArrayElements(dabs, d, JNI_ABORT);
    if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT);
    if (!ok) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(px.size()));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(px.size()), reinterpret_cast<const jbyte*>(px.data()));
    return out;
}

// 0.3.2: песочница конструктора кистей: мазки (starts - первый штамп каждого мазка) запекаются по одному с
// непрозрачностью штриха и режимом смешивания; RGBA premultiplied w x h или null.
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_brushSandbox(JNIEnv* env, jobject, jlong h, jint mode, jfloat r, jfloat g, jfloat b,
                                                        jint shape, jfloat hardness, jint grainKind, jint grainMode, jfloat grainScale,
                                                        jfloat grainContrast, jfloat roundness, jint curve, jbyteArray grain, jfloatArray dabs, jint count,
                                                        jintArray starts, jfloat opacity, jint w, jint hh) {
    if (!dabs || count <= 0 || env->GetArrayLength(dabs) < count * vt::Renderer::kDabStride) return nullptr;
    if (w <= 0 || hh <= 0 || static_cast<long long>(w) * hh > 4096LL * 4096LL) return nullptr;
    vt::Renderer::BrushPreset p;
    p.shape = shape; p.hardness = hardness; p.grainKind = grainKind; p.grainMode = grainMode;
    p.grainScale = grainScale; p.grainContrast = grainContrast; p.roundness = roundness; p.curve = curve;
    R(h)->applyStagedExt(p);
    std::vector<int> st;
    if (starts) {
        const jsize n = env->GetArrayLength(starts);
        if (n > 0 && n <= 65536) { st.resize(static_cast<size_t>(n)); env->GetIntArrayRegion(starts, 0, n, reinterpret_cast<jint*>(st.data())); }
    }
    jbyte* gb = nullptr;
    if (grain && env->GetArrayLength(grain) >= vt::Renderer::kGrainSize * vt::Renderer::kGrainSize) gb = env->GetByteArrayElements(grain, nullptr);
    jfloat* d = env->GetFloatArrayElements(dabs, nullptr);
    if (!d) { if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT); return nullptr; }
    std::vector<uint8_t> px;
    const bool ok = R(h)->brushSandbox(mode, r, g, b, p, reinterpret_cast<const uint8_t*>(gb), d, count,
                                       st.empty() ? nullptr : st.data(), static_cast<int>(st.size()), opacity, w, hh, px);
    env->ReleaseFloatArrayElements(dabs, d, JNI_ABORT);
    if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT);
    if (!ok) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(px.size()));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(px.size()), reinterpret_cast<const jbyte*>(px.data()));
    return out;
}

// 0.3.3: живой мазок песочницы: только новые штампы; результат - [x, y, w, h] в rect и пиксели прямоугольника
// (RGBA premultiplied, строка 0 - верх) или null (нечего показывать / ошибка; rect тогда нулевой).
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_brushSandboxLive(JNIEnv* env, jobject, jlong h, jint mode, jfloat r, jfloat g, jfloat b,
                                                            jint shape, jfloat hardness, jint grainKind, jint grainMode, jfloat grainScale,
                                                            jfloat grainContrast, jfloat roundness, jint curve, jbyteArray grain, jfloatArray dabs, jint count,
                                                            jint flags, jfloat opacity, jint w, jint hh, jintArray rectOut) {
    if (w <= 0 || hh <= 0 || static_cast<long long>(w) * hh > 4096LL * 4096LL) return nullptr;
    if (count < 0 || (count > 0 && (!dabs || env->GetArrayLength(dabs) < count * vt::Renderer::kDabStride))) return nullptr;
    vt::Renderer::BrushPreset p;
    p.shape = shape; p.hardness = hardness; p.grainKind = grainKind; p.grainMode = grainMode;
    p.grainScale = grainScale; p.grainContrast = grainContrast; p.roundness = roundness; p.curve = curve;
    R(h)->applyStagedExt(p);
    jbyte* gb = nullptr;
    if (grain && env->GetArrayLength(grain) >= vt::Renderer::kGrainSize * vt::Renderer::kGrainSize) gb = env->GetByteArrayElements(grain, nullptr);
    jfloat* d = count > 0 ? env->GetFloatArrayElements(dabs, nullptr) : nullptr;
    if (count > 0 && !d) { if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT); return nullptr; }
    std::vector<uint8_t> px;
    int rect[4] = {0, 0, 0, 0};
    const bool ok = R(h)->brushSandboxLive(mode, r, g, b, p, reinterpret_cast<const uint8_t*>(gb), d, count, flags, opacity, w, hh, rect, px);
    if (d) env->ReleaseFloatArrayElements(dabs, d, JNI_ABORT);
    if (gb) env->ReleaseByteArrayElements(grain, gb, JNI_ABORT);
    if (rectOut && env->GetArrayLength(rectOut) >= 4) {
        const jint rr[4] = {rect[0], rect[1], rect[2], rect[3]};
        env->SetIntArrayRegion(rectOut, 0, 4, rr);
    }
    if (!ok || px.empty()) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(px.size()));
    if (!out) return nullptr;
    env->SetByteArrayRegion(out, 0, static_cast<jsize>(px.size()), reinterpret_cast<const jbyte*>(px.data()));
    return out;
}

// 0.3.0: расширенные параметры своей кисти для следующего paintBegin/brushPreview. ext - kCount float или null (как в 0.2);
// tip/pattern - маски w x h (по байту на пиксель) или null, ключ - 64 бита хэша содержимого (кэш текстур в GPU).
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_stageBrushExt(JNIEnv* env, jobject, jlong h, jfloatArray ext, jlong tipKey, jbyteArray tip, jint tw, jint th,
                                                         jlong patKey, jbyteArray pat, jint pw, jint ph) {
    float v[vt::brushext::kCount] = {};
    int n = 0;
    if (ext && env->GetArrayLength(ext) >= vt::brushext::kCount) { env->GetFloatArrayRegion(ext, 0, vt::brushext::kCount, v); n = vt::brushext::kCount; }
    std::vector<uint8_t> tb, pb;
    if (tip && vt::brushext::validTexture(tw, th, env->GetArrayLength(tip))) {
        tb.resize(static_cast<size_t>(tw) * th);
        env->GetByteArrayRegion(tip, 0, static_cast<jsize>(tb.size()), reinterpret_cast<jbyte*>(tb.data()));
    }
    if (pat && vt::brushext::validTexture(pw, ph, env->GetArrayLength(pat))) {
        pb.resize(static_cast<size_t>(pw) * ph);
        env->GetByteArrayRegion(pat, 0, static_cast<jsize>(pb.size()), reinterpret_cast<jbyte*>(pb.data()));
    }
    R(h)->stageBrushExt(n ? v : nullptr, n, static_cast<uint64_t>(tipKey), tb.empty() ? nullptr : tb.data(), tw, th,
                        static_cast<uint64_t>(patKey), pb.empty() ? nullptr : pb.data(), pw, ph);
}

// 0.4.4: маска выделения для следующих штрихов слоя layerId (key 0 - снять). Покрытие cov (w*h байт) читается из
// Java, только если такой маски на GPU ещё нет: повторные штрихи в том же выделении не копируют мегабайты.
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintClip(JNIEnv* env, jobject, jlong h, jint layerId, jlong key, jint w, jint hh,
                                                     jintArray bounds, jbyteArray cov) {
    const uint64_t k = static_cast<uint64_t>(key);
    if (k == 0 || !bounds || env->GetArrayLength(bounds) < 4) return R(h)->paintSetClip(layerId, 0, 0, 0, nullptr, nullptr) ? JNI_TRUE : JNI_FALSE;
    jint b[4]; env->GetIntArrayRegion(bounds, 0, 4, b);
    const int bi[4] = {b[0], b[1], b[2], b[3]};
    if (!R(h)->paintClipNeedsData(k)) return R(h)->paintSetClip(layerId, k, w, hh, bi, nullptr) ? JNI_TRUE : JNI_FALSE;
    size_t n = 0;
    if (!cov || !vt::paintclip::maskBytes(w, hh, n) || static_cast<size_t>(env->GetArrayLength(cov)) < n) {
        R(h)->paintSetClip(layerId, 0, 0, 0, nullptr, nullptr);
        return JNI_FALSE;
    }
    jbyte* c = env->GetByteArrayElements(cov, nullptr);
    if (!c) return JNI_FALSE;
    const bool ok = R(h)->paintSetClip(layerId, k, w, hh, bi, reinterpret_cast<const uint8_t*>(c));
    env->ReleaseByteArrayElements(cov, c, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// count штампов по kDabStride float (DabStroker.STRIDE): x, y, радиус, непрозрачность, поворот, размытие, сдвиги HSV
JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintDabs(JNIEnv* env, jobject, jlong h, jfloatArray dabs, jint count) {
    if (!dabs || count <= 0 || env->GetArrayLength(dabs) < count * vt::Renderer::kDabStride) return;
    jfloat* d = env->GetFloatArrayElements(dabs, nullptr);
    if (!d) return;
    R(h)->paintDabs(d, count);
    env->ReleaseFloatArrayElements(dabs, d, JNI_ABORT);
}

JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintGradient(JNIEnv* env, jobject, jlong h, jint layerId, jfloatArray geometry) {
    // 0.4.5: 10 чисел - линейный градиент (как раньше), 11-е - признак радиального
    const jsize n = geometry ? env->GetArrayLength(geometry) : 0;
    if (n != 10 && n != 11) return JNI_FALSE;
    float g[11] = {0.f}; env->GetFloatArrayRegion(geometry, 0, n, g);
    return R(h)->paintGradient(layerId, g) ? JNI_TRUE : JNI_FALSE;
}

// Асинхронный конец штриха (чтение в PBO): true - чтение поставлено в очередь
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintEndAsync(JNIEnv*, jobject, jlong h, jint layerId) {
    return R(h)->paintEndAsync(layerId) ? JNI_TRUE : JNI_FALSE;
}

// Результат асинхронного чтения: null - очередь пуста/ошибка, пустой массив - ещё читается, иначе как paintEnd
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintPoll(JNIEnv* env, jobject, jlong h) {
    std::vector<uint8_t> out;
    const int st = R(h)->paintPoll(out);
    if (st < 0) return nullptr;
    const jsize n = st == 0 ? 0 : static_cast<jsize>(out.size());
    jbyteArray arr = env->NewByteArray(n);
    if (!arr) return nullptr;
    if (n > 0) env->SetByteArrayRegion(arr, 0, n, reinterpret_cast<const jbyte*>(out.data()));
    return arr;
}

// Конец штриха: x, y, w, h (int32 LE) + пиксели "до" + пиксели "после"; null - отмена или пустой штрих
JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintEnd(JNIEnv* env, jobject, jlong h, jboolean commit) {
    std::vector<uint8_t> out;
    if (!R(h)->paintEnd(commit == JNI_TRUE, out) || out.empty()) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(out.size()));
    if (!arr) return nullptr;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(out.size()), reinterpret_cast<const jbyte*>(out.data()));
    return arr;
}

// Undo/Redo: прямая перезапись прямоугольника слоя (RGBA premultiplied)
JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_paintRestore(JNIEnv* env, jobject, jlong h, jint layerId, jint x, jint y, jint w, jint hh, jbyteArray data) {
    // спринт 65: размер в 64 битах (w * h * 4 в int переполнялся и проходил проверку длины)
    const long long need = vt::pack::rgbaBytes(w, hh);
    if (!data || need < 0 || env->GetArrayLength(data) < need) return JNI_FALSE;
    jbyte* d = env->GetByteArrayElements(data, nullptr);
    if (!d) return JNI_FALSE;
    const bool ok = R(h)->paintRestore(layerId, x, y, w, hh, reinterpret_cast<const uint8_t*>(d));
    env->ReleaseByteArrayElements(data, d, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_vibetoon_nativebridge_RenderNative_replaceTextureChecked(JNIEnv* env, jobject, jlong handle, jint id,
        jint expectedW, jint expectedH, jint width, jint height, jbyteArray data) {
    if (!handle || !data || width <= 0 || height <= 0 || width > 4096 || height > 4096 ||
        static_cast<int64_t>(width) * height > 4194304 ||
        env->GetArrayLength(data) != static_cast<int64_t>(width) * height * 4) return -1;
    jbyte* pixels = env->GetByteArrayElements(data, nullptr);
    if (!pixels) return -5;
    const int result = R(handle)->replaceTextureChecked(id, expectedW, expectedH, width, height,
                                                         reinterpret_cast<const uint8_t*>(pixels));
    env->ReleaseByteArrayElements(data, pixels, JNI_ABORT);
    return result;
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_beginExport(JNIEnv*, jobject, jlong h, jint w, jint hh) {
    R(h)->beginExport(w, hh);
}

JNIEXPORT void JNICALL
Java_com_vibetoon_nativebridge_RenderNative_endExport(JNIEnv*, jobject, jlong h) {
    R(h)->endExport();
}

JNIEXPORT jbyteArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_captureFrame(JNIEnv* env, jobject, jlong h, jint w, jint hh, jboolean transparent, jint flags) {
    std::vector<uint8_t> px;
    if (!R(h)->captureFrame(w, hh, transparent == JNI_TRUE, px, flags)) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(px.size()));
    if (!arr) return nullptr;
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(px.size()), reinterpret_cast<const jbyte*>(px.data()));
    return arr;
}

// Пакет 29: снимок прямо в текстуру [id] (формы символов для экспорта): 1 - готово, 0 - текстуры участников ещё
// грузятся (kCaptureStrict), -1 - ошибка, -2 - не хватает бюджета памяти текстур.
JNIEXPORT jint JNICALL
Java_com_vibetoon_nativebridge_RenderNative_captureToTexture(JNIEnv*, jobject, jlong h, jint id, jint w, jint hh, jboolean transparent, jint flags) {
    return R(h)->captureToTexture(id, w, hh, transparent == JNI_TRUE, flags);
}

JNIEXPORT jint JNICALL
Java_com_vibetoon_nativebridge_RenderNative_readPixel(JNIEnv*, jobject, jlong h, jint x, jint y) {
    return R(h)->readPixel(x, y);
}

JNIEXPORT jboolean JNICALL
Java_com_vibetoon_nativebridge_RenderNative_drawFrame(JNIEnv*, jobject, jlong h) {
    return R(h)->drawFrame() ? JNI_TRUE : JNI_FALSE;
}

// Метрики последнего кадра: [нарисовано, отсечено, эффектов в рамке, проходов эффектов, эффектов из кэша,
// без текстуры, групп из кэша поддерева (пакет 27)]
JNIEXPORT jintArray JNICALL
Java_com_vibetoon_nativebridge_RenderNative_frameStats(JNIEnv* env, jobject, jlong h) {
    const vt::FrameStats& s = R(h)->lastStats();
    const jint v[7] = {s.drawn, s.culled, s.scissoredFx, s.fxPasses, s.fxCached, s.missing, s.groupCached};
    jintArray out = env->NewIntArray(7);
    if (out) env->SetIntArrayRegion(out, 0, 7, v);
    return out;
}

}  // extern "C"
