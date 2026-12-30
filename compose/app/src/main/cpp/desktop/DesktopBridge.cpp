#if defined(_WIN32)
#include <windows.h>
#include <jawt.h>
#include <jawt_md.h>
#endif
#include <jni.h>

#include <cstdint>
#include <exception>
#include <memory>
#include <string>
#include <vector>

#if defined(_WIN32)
#include "desktop/WindowThemeWin32.h"
#endif
#include "desktop/ConsoleEncoding.h"
#include "desktop/DesktopRenderHost.h"

namespace {
void fail(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message.c_str());
}
// Handle из Kotlin проверяется по реестру живых хостов: обращение к уже закрытому
// хосту должно давать Java-исключение, а не падение внутри d3d11.dll.
DesktopRenderHost* from(jlong handle) {
    auto* host = reinterpret_cast<DesktopRenderHost*>(static_cast<intptr_t>(handle));
    return isLiveRenderHost(host) ? host : nullptr;
}

// Проверяет прямой ByteBuffer под RGBA8: размеры, шаг строки и вместимость.
bool directPixels(JNIEnv* env, jobject buffer, jint width, jint height, jint stride, const unsigned char** pixels,
                  std::string& error) {
    *pixels = nullptr;
    const uint64_t row = width > 0 ? uint64_t(width) * 4 : 0;
    const uint64_t need = height > 0 && stride > 0 ? uint64_t(height - 1) * uint64_t(stride) + row : 0;
    const jlong capacity = buffer ? env->GetDirectBufferCapacity(buffer) : -1;
    const auto* address = buffer ? static_cast<const unsigned char*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    if (!address || width <= 0 || height <= 0 || stride <= 0 || row > uint64_t(stride) || capacity < 0 ||
        need > uint64_t(capacity)) {
        error = "invalid direct RGBA buffer, dimensions or stride";
        return false;
    }
    *pixels = address;
    return true;
}
}  // namespace

/**
 * Кодировка консоли выравнивается **до** первого вывода журнала (sprint 25).
 *
 * Библиотека грузится из `VtLog.install()`, то есть раньше всех остальных вызовов:
 * JVM успевает создать `System.err` уже с UTF-8, и переключения посреди сессии
 * (после `[warmup]`, из-за которого весь дальнейший журнал становился «╤…╨╛╤Б╤В»)
 * больше не происходит.
 */
extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM*, void*) {
    vt::desktop::ensureUtf8ConsoleOutput();
    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_desktop_NativeSmoke_ping(JNIEnv*, jobject) { return 2026; }

/**
 * Переключает консоль вывода на UTF-8 из Kotlin (см. `VtLog.install`). Идемпотентно:
 * повторные вызовы ничего не меняют. `false` — переключить не удалось (консоль чужого
 * процесса/запрет), и тогда Kotlin-логгер печатает зеркало в кодировке консоли.
 */
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_ensureUtf8Console(JNIEnv*, jobject) {
    return vt::desktop::ensureUtf8ConsoleOutput() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_createHost(JNIEnv* env, jobject, jint w,
                                                                                    jint h) {
    try {
        auto host = std::make_unique<DesktopRenderHost>();
        std::string error;
        if (!host->initialize(w, h, error)) {
            fail(env, error);
            return 0;
        }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(host.release()));
    } catch (const std::exception& e) {
        fail(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_createTriangleHost(JNIEnv* env, jobject,
                                                                                            jint w, jint h) {
    try {
        auto host = std::make_unique<DesktopRenderHost>();
        std::string error;
        if (!host->initialize(w, h, error, true)) {
            fail(env, error);
            return 0;
        }
        return static_cast<jlong>(reinterpret_cast<intptr_t>(host.release()));
    } catch (const std::exception& e) {
        fail(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_resizeHost(JNIEnv* env, jobject, jlong handle,
                                                                                   jint w, jint h) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    std::string error;
    if (!host->resize(w, h, error)) fail(env, error);
}

namespace {
jintArray renderArgb(JNIEnv* env, jlong handle, bool triangle, float angle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return nullptr;
    }
    try {
        std::vector<unsigned char> rgba;
        bool needsMore = false;
        std::string error;
        const bool ok = triangle ? host->renderTriangle(rgba, angle, error) : host->render(rgba, needsMore, error);
        if (!ok) {
            fail(env, error);
            return nullptr;
        }
        const int w = host->width(), h = host->height();
        std::vector<jint> argb(static_cast<size_t>(w) * h + 1);
        argb.back() = needsMore ? 1 : 0;
        // Кадр уже ориентирован сверху вниз: строки не переворачиваем, порядок RGBA -> ARGB.
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                const size_t src = (static_cast<size_t>(y) * w + x) * 4;
                const uint32_t color = (static_cast<uint32_t>(rgba[src + 3]) << 24) |
                                       (static_cast<uint32_t>(rgba[src]) << 16) |
                                       (static_cast<uint32_t>(rgba[src + 1]) << 8) | rgba[src + 2];
                argb[static_cast<size_t>(y) * w + x] = static_cast<jint>(color);
            }
        jintArray out = env->NewIntArray(static_cast<jsize>(argb.size()));
        if (out) env->SetIntArrayRegion(out, 0, static_cast<jsize>(argb.size()), argb.data());
        return out;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return nullptr;
    }
}
}  // namespace

extern "C" JNIEXPORT jintArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderHost(JNIEnv* env, jobject,
                                                                                        jlong handle) {
    return renderArgb(env, handle, false, 0.f);
}

extern "C" JNIEXPORT jintArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderTriangleHost(JNIEnv* env, jobject,
                                                                                                jlong handle,
                                                                                                jfloat angle) {
    return renderArgb(env, handle, true, angle);
}

// Кадр без копирования: прямой ByteBuffer поверх переиспользуемого буфера пикселей хоста.
// HWND тяжёлого AWT-компонента через JAWT — тот же путь, что у адаптера указателя.
// Вызывается с EDT: рисование Swing требует блокировки поверхности.
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_hwndOfComponent(JNIEnv* env, jobject,
                                                                                        jobject component) {
    if (!component) { fail(env, "null component"); return 0; }
    JAWT awt{}; awt.version = JAWT_VERSION_1_4;
    if (!JAWT_GetAWT(env, &awt)) { fail(env, "JAWT unavailable"); return 0; }
    JAWT_DrawingSurface* surface = awt.GetDrawingSurface(env, component);
    if (!surface) { fail(env, "No heavyweight drawing surface"); return 0; }
    jlong hwnd = 0;
    const jint lock = surface->Lock(surface);
    if (!(lock & JAWT_LOCK_ERROR)) {
        JAWT_DrawingSurfaceInfo* info = surface->GetDrawingSurfaceInfo(surface);
        if (info) {
            auto* win = static_cast<JAWT_Win32DrawingSurfaceInfo*>(info->platformInfo);
            if (win) hwnd = reinterpret_cast<jlong>(win->hwnd);
            surface->FreeDrawingSurfaceInfo(info);
        }
        surface->Unlock(surface);
    }
    awt.FreeDrawingSurface(surface);
    if (!hwnd) { fail(env, "No HWND for component"); return 0; }
    return hwnd;
}

// Спринт 33: системное перемещение окна (WM_NCLBUTTONDOWN/HTCAPTION).
// Отдаём жест Win32: модальный цикл двигает окно сам, без Compose-реlayout и Skia-Present на
// каждый пиксель. HWND ищется вверх по иерархии (GA_ROOT): у нас может прийти холст внутри рамки.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_beginWindowMove(JNIEnv*, jobject,
                                                                                           jlong hwnd) {
#if defined(_WIN32)
    HWND window = reinterpret_cast<HWND>(static_cast<intptr_t>(hwnd));
    if (!window) return JNI_FALSE;
    HWND root = GetAncestor(window, GA_ROOT);
    if (root) window = root;
    if (!IsWindow(window)) return JNI_FALSE;
    // Только верхнеуровневое окно с заголовком умеет HTCAPTION-перемещение.
    if ((GetWindowLongPtrW(window, GWL_STYLE) & static_cast<LONG_PTR>(WS_CHILD)) != 0) return JNI_FALSE;
    if (IsZoomed(window)) return JNI_FALSE;
    RECT before{};
    GetWindowRect(window, &before);
    // Захват мыши держит дочернее окно Compose: без ReleaseCapture системный цикл перемещения
    // не стартует и окно «не таскается вообще». ReleaseCapture обязан идти с того же потока,
    // который ставил захват (EDT), поэтому вызов идёт прямо из обработчика указателя.
    ReleaseCapture();
    // SendMessage, а не PostMessage (спринт 34): WM_NCLBUTTONDOWN обязан попасть в DefWindowProc
    // синхронно, пока кнопка мыши нажата и окно не перехватило состояние назад. Синхронный вызов
    // сам крутит модальный цикл перемещения до отпускания кнопки — так же делают Chromium и Qt.
    SendMessageW(window, WM_NCLBUTTONDOWN, static_cast<WPARAM>(HTCAPTION), 0);
    RECT after{};
    GetWindowRect(window, &after);
    const bool moved = before.left != after.left || before.top != after.top;
    // Фолбэк: синхронный жест не сдвинул окно (некоторые оболочки/WM-хуки глотают NCLBUTTONDOWN).
    // SC_MOVE отправляем только пока кнопка нажата, иначе система ждала бы клика — «зависание».
    if (!moved && (GetKeyState(VK_LBUTTON) & 0x8000) != 0) {
        ReleaseCapture();
        SendMessageW(window, WM_SYSCOMMAND, static_cast<WPARAM>(SC_MOVE | HTCAPTION), 0);
    }
    return IsWindow(window) ? JNI_TRUE : JNI_FALSE;
#else
    (void)hwnd;
    return JNI_FALSE;
#endif
}

// Подключение swap chain к окну холста: кадр дальше уходит на экран без readback.
// Пачка MOVE-сэмплов активного штриха: прямой FloatBuffer (x, y, давление, радиус) без копии
// в промежуточный массив, один нативный батч оттисков на вызов.
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_penMoveBatch(
    JNIEnv* env, jobject, jlong handle, jobject samples, jint count) {
    auto* host = from(handle);
    if (!host) { fail(env, "null host"); return; }
    if (count <= 0) return;
    auto* data = static_cast<const float*>(env->GetDirectBufferAddress(samples));
    if (!data) { fail(env, "pen batch requires a direct buffer"); return; }
    try {
        std::string error;
        if (!host->penMoveBatch(data, count, error)) fail(env, error.empty() ? "pen batch failed" : error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_attachPresentSurface(
    JNIEnv* env, jobject, jlong handle, jlong hwnd) {
    auto* host = from(handle);
    if (!host) { fail(env, "null host"); return JNI_FALSE; }
    // Подложка окна и рамка DWM — до создания swap chain: первый же кадр и первый же
    // ресайз не должны показывать белый зазор (AWT красит его системным COLOR_WINDOW).
#if defined(_WIN32)
    vt::windowtheme::applyWindowTheme(reinterpret_cast<HWND>(static_cast<intptr_t>(hwnd)));
#endif
    std::string error;
    if (!host->attachPresentSurface(reinterpret_cast<void*>(hwnd), error)) {
        fail(env, error);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_detachPresentSurface(JNIEnv*, jobject,
                                                                                             jlong handle) {
    auto* host = from(handle);
    if (host) host->detachPresentSurface();
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_presentsToWindow(JNIEnv*, jobject,
                                                                                            jlong handle) {
    auto* host = from(handle);
    return host && host->presentsToWindow() ? JNI_TRUE : JNI_FALSE;
}

// Кадр рисуется и презентуется сразу в окно. Пиксели в JVM не отдаются.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderHostPresented(JNIEnv* env,
                                                                                               jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) { fail(env, "null host"); return JNI_FALSE; }
    try {
        bool needsMore = false;
        std::string error;
        if (!host->renderFrame(needsMore, error)) { fail(env, error); return JNI_FALSE; }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

// Кольцо курсора кисти рисуется в back buffer: в режиме окна AWT-оверлей не нужен.
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setCursorRing(
    JNIEnv*, jobject, jlong handle, jboolean visible, jfloat x, jfloat y, jfloat radius, jfloat width) {
    auto* host = from(handle);
    if (host) host->setCursorRing(visible == JNI_TRUE, x, y, radius, width);
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setPressureResponse(
    JNIEnv* env, jobject, jlong handle, jfloat gamma, jfloat sizeInfluence, jfloat alphaInfluence) {
    auto* host = from(handle);
    if (!host) { fail(env, "null host"); return; }
    try {
        std::string error;
        if (!host->setPressureResponse(gamma, sizeInfluence, alphaInfluence, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

// Окно пирог-меню не должно перехватывать мышь, события остаются на холсте.: позиция и клики остаются на холсте.
extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setWindowClickThrough(
    JNIEnv*, jobject, jlong hwnd, jboolean enabled) {
    HWND h = reinterpret_cast<HWND>(static_cast<intptr_t>(hwnd));
    if (!h || !IsWindow(h)) return;
    const LONG_PTR ex = GetWindowLongPtrW(h, GWL_EXSTYLE);
    LONG_PTR next = ex;
    if (enabled == JNI_TRUE) {
        next = ex | WS_EX_TRANSPARENT | WS_EX_LAYERED | WS_EX_NOACTIVATE;
    } else {
        next = ex & ~static_cast<LONG_PTR>(WS_EX_TRANSPARENT | WS_EX_NOACTIVATE);
    }
    if (next != ex) SetWindowLongPtrW(h, GWL_EXSTYLE, next);
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setEditOverlay(
    JNIEnv* env, jobject, jlong handle, jobject buffer, jint width, jint height, jboolean present) {
    auto* host = from(handle);
    if (!host) { fail(env, "null host"); return; }
    const auto* pixels = buffer ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    if (buffer && (!pixels || width <= 0 || height <= 0 || width > 2048 || height > 2048 ||
                   env->GetDirectBufferCapacity(buffer) < static_cast<jlong>(width) * height * 4)) {
        fail(env, "Invalid edit overlay buffer");
        return;
    }
    try {
        std::string error;
        if (!host->setEditOverlay(pixels, width, height, present == JNI_TRUE, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_redrawCursorRing(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) return JNI_FALSE;
    try {
        std::string error;
        if (!host->presentCursorRing(error)) { fail(env, error); return JNI_FALSE; }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_presentInteractiveFrame(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) return JNI_FALSE;
    try {
        std::string error;
        if (!host->presentInteractiveFrame(error)) { fail(env, error); return JNI_FALSE; }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jobject JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderHostDirect(JNIEnv* env, jobject,
                                                                                            jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return nullptr;
    }
    try {
        bool needsMore = false;
        std::string error;
        if (!host->renderFrame(needsMore, error)) {
            fail(env, error);
            return nullptr;
        }
        const unsigned char* data = host->frameData();
        const jlong capacity = static_cast<jlong>(host->frameBytes());
        if (!data || capacity <= 0) {
            fail(env, "empty frame buffer");
            return nullptr;
        }
        return env->NewDirectByteBuffer(const_cast<unsigned char*>(data), capacity);
    } catch (const std::exception& e) {
        fail(env, e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_frameGeneration(JNIEnv* env, jobject,
                                                                                         jlong handle) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return 0;
    }
    return static_cast<jlong>(host->frameCounter());
}

// Подпись кадра: используется UI как «кадр изменился» без сравнения пикселей.
extern "C" JNIEXPORT jstring JNICALL Java_com_vibetoon_desktop_NativeSmoke_renderStats(JNIEnv* env, jobject,
                                                                                       jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "invalid host");
        return nullptr;
    }
    // Статистика читается только с потока-владельца устройства: иначе это гонка с рендером.
    if (!host->onOwnerThread()) {
        fail(env, "render stats requested from wrong thread");
        return nullptr;
    }
    return env->NewStringUTF(host->frameStats().c_str());
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_frameHash(JNIEnv* env, jobject,
                                                                                   jlong handle) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return 0;
    }
    return static_cast<jlong>(host->frameHash());
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_showLayer(JNIEnv* env, jobject, jlong handle,
                                                                                  jint id, jint width, jint height,
                                                                                  jobject buffer, jint stride) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    std::string error;
    const unsigned char* pixels = nullptr;
    if (!directPixels(env, buffer, width, height, stride, &pixels, error)) {
        fail(env, error);
        return;
    }
    try {
        if (!host->showLayer(id, width, height, pixels, static_cast<size_t>(stride), error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_uploadLayer(
    JNIEnv* env, jobject, jlong handle, jint id, jint width, jint height, jobject buffer, jint stride) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    std::string error;
    const unsigned char* pixels = nullptr;
    if (!directPixels(env, buffer, width, height, stride, &pixels, error)) {
        fail(env, error);
        return;
    }
    try {
        if (!host->uploadLayer(id, width, height, pixels, static_cast<size_t>(stride), error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_uploadOnionFrame(
    JNIEnv* env, jobject, jlong handle, jint slot, jint width, jint height, jobject buffer, jint stride, jfloat tintR,
    jfloat tintG, jfloat tintB, jfloat alpha) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    std::string error;
    const unsigned char* pixels = nullptr;
    if (!directPixels(env, buffer, width, height, stride, &pixels, error)) {
        fail(env, error);
        return;
    }
    try {
        if (!host->uploadOnionFrame(slot, width, height, pixels, static_cast<size_t>(stride), tintR, tintG, tintB,
                                    alpha, error)) {
            fail(env, error);
        }
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_clearOnionFrames(JNIEnv* env, jobject,
                                                                                          jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        host->clearOnionFrames();
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_configureScene(
    JNIEnv* env, jobject, jlong handle, jint canvasWidth, jint canvasHeight, jintArray opsArray, jfloatArray paramsArray,
    jint itemCount, jint activeLayerId, jint activeWidth, jint activeHeight) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    if (itemCount < 0 || itemCount > 1024) {
        fail(env, "invalid scene item count");
        return;
    }
    std::vector<jint> ops;
    std::vector<jfloat> params;
    if (itemCount > 0) {
        if (!opsArray || !paramsArray || env->GetArrayLength(opsArray) < itemCount * 4 ||
            env->GetArrayLength(paramsArray) < itemCount * 8) {
            fail(env, "scene arrays shorter than itemCount");
            return;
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
                                  itemCount > 0 ? params.data() : nullptr, itemCount, activeLayerId, activeWidth,
                                  activeHeight, error)) {
            fail(env, error);
        }
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_dropLayers(JNIEnv* env, jobject, jlong handle,
                                                                                   jintArray idsArray) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    if (!idsArray) {
        fail(env, "null layer ID array");
        return;
    }
    const jsize count = env->GetArrayLength(idsArray);
    if (count < 0 || count > 4096) {
        fail(env, "invalid layer ID count");
        return;
    }
    std::vector<jint> ids(static_cast<size_t>(count));
    if (count > 0) {
        env->GetIntArrayRegion(idsArray, 0, count, ids.data());
        if (env->ExceptionCheck()) return;
    }
    try {
        std::string error;
        if (!host->dropLayers(count > 0 ? reinterpret_cast<const int*>(ids.data()) : nullptr, count, error)) {
            fail(env, error);
        }
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_clearLayers(JNIEnv* env, jobject,
                                                                                    jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->clearAllLayers(error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_readLayerPixels(JNIEnv* env, jobject,
                                                                                              jlong handle,
                                                                                              jint layerId) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return nullptr;
    }
    try {
        std::vector<uint8_t> pixels;
        int w = 0, h = 0;
        std::string error;
        if (!host->readLayerPixels(layerId, pixels, w, h, error)) {
            fail(env, error);
            return nullptr;
        }
        jbyteArray out = env->NewByteArray(static_cast<jsize>(pixels.size()));
        if (out && !pixels.empty())
            env->SetByteArrayRegion(out, 0, static_cast<jsize>(pixels.size()),
                                    reinterpret_cast<const jbyte*>(pixels.data()));
        return out;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setPaintStyle(JNIEnv* env, jobject,
                                                                                      jlong handle, jfloat r, jfloat g,
                                                                                      jfloat b, jfloat opacity,
                                                                                      jboolean alphaLock) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->setPaintStyle(r, g, b, opacity, alphaLock == JNI_TRUE, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setBrushHardness(JNIEnv* env, jobject,
                                                                                        jlong handle,
                                                                                        jfloat hardness) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->setBrushHardness(hardness, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setCameraView(
    JNIEnv* env, jobject, jlong handle, jfloat zoom, jfloat panX, jfloat panY, jfloat rotDeg, jboolean flipX,
    jboolean flipY) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->setCameraView(zoom, panX, panY, rotDeg, flipX == JNI_TRUE, flipY == JNI_TRUE, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setCanvasBackground(
    JNIEnv* env, jobject, jlong handle, jfloat r, jfloat g, jfloat b, jfloat a) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->setCanvasBackground(r, g, b, a, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_desktop_NativeSmoke_sampleScreenPixel(JNIEnv* env, jobject,
                                                                                          jlong handle, jint x,
                                                                                          jint y) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return 0;
    }
    try {
        std::string error;
        const int color = host->sampleScreenPixel(x, y, error);
        if (!error.empty()) fail(env, error);
        return color;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return 0;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_closeHost(JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) return;
    if (!host->onOwnerThread()) {
        fail(env, "render host must close on its owning thread");
        return;
    }
    delete host;
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_penEvent(
    JNIEnv* env, jobject, jlong handle, jint phase, jint pointerId, jint pointerType, jint tool, jfloat x, jfloat y,
    jfloat pressure, jfloat tiltX, jfloat tiltY, jfloat radius) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->penEvent(phase, pointerId, pointerType, tool, x, y, pressure, tiltX, tiltY, radius, error))
            fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_copyShaderVerified(JNIEnv* env, jobject,
                                                                                               jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return JNI_FALSE;
    }
    std::string error;
    const bool verified = host->copyShaderVerified(error);
    if (!error.empty()) fail(env, error);
    return verified ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL Java_com_vibetoon_desktop_NativeSmoke_replaceLayerChecked(
    JNIEnv* env, jobject, jlong handle, jint id, jint width, jint height, jobject buffer) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return -99;
    }
    const auto* pixels = buffer ? static_cast<const unsigned char*>(env->GetDirectBufferAddress(buffer)) : nullptr;
    const jlong capacity = buffer ? env->GetDirectBufferCapacity(buffer) : -1;
    if (!pixels || width <= 0 || height <= 0 || width > 4096 || height > 4096 ||
        int64_t(width) * height * 4 > capacity) {
        fail(env, "invalid replacement buffer");
        return -99;
    }
    try {
        std::string error;
        const int result = host->replaceLayerChecked(id, width, height, pixels, error);
        // -3 — это контракт возврата «идёт штрих», а не ошибка: исключение не бросаем.
        if (result == -3) return -3;
        if (!error.empty()) fail(env, error);
        return result;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return -99;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_flushStrokeBarrier(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return JNI_FALSE;
    }
    try {
        std::string error;
        if (!host->flushStrokeBarrier(error)) {
            if (!error.empty()) fail(env, error);
            return JNI_FALSE;
        }
        return JNI_TRUE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_injectContextLossForSmoke(JNIEnv* env,
                                                                                                  jobject,
                                                                                                  jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    std::string error;
    if (!host->injectContextLossForSmoke(error)) fail(env, error);
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_textureGeneration(JNIEnv* env, jobject,
                                                                                            jlong handle) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return 0;
    }
    return static_cast<jlong>(host->textureGeneration());
}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_layerGeneration(JNIEnv* env, jobject,
                                                                                         jlong handle,
                                                                                         jint layerId) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return 0;
    }
    return static_cast<jlong>(host->layerGeneration(layerId));
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_vibetoon_desktop_NativeSmoke_takeStrokePatch(JNIEnv* env, jobject,
                                                                                              jlong handle) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return nullptr;
    }
    try {
        auto data = host->takeStrokePatch();
        if (data.empty()) return nullptr;
        jbyteArray result = env->NewByteArray(static_cast<jsize>(data.size()));
        if (result)
            env->SetByteArrayRegion(result, 0, static_cast<jsize>(data.size()),
                                    reinterpret_cast<const jbyte*>(data.data()));
        return result;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return nullptr;
    }
}

// Отложенный снимок области штриха: пока GPU копирует прямоугольник, воркер не ждёт.
// Вызывается рабочим потоком между кадрами; падение сюда не превращается в исключение,
// потому что это диагностический такт, а не операция пользователя.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_pollStrokePatch(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return JNI_FALSE;
    }
    try {
        std::string error;
        if (!host->pollStrokePatch(error)) {
            fail(env, error.empty() ? "stroke patch poll failed" : error);
            return JNI_FALSE;
        }
        return host->strokePatchPending() ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_strokePatchPending(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host || !host->onOwnerThread()) {
        fail(env, "invalid host or owner thread");
        return JNI_FALSE;
    }
    return host->strokePatchPending() ? JNI_TRUE : JNI_FALSE;
}

// Пиксели слоя, прочитанные во время активного штриха: критерий приёмки — ноль.
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_strokeReadbacks(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return 0;
    }
    return static_cast<jlong>(host->strokeReadbacks());
}

// Штрихи без шага Undo (патч больше бюджета истории): рисунок остался на холсте.
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_historySkipped(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return 0;
    }
    return static_cast<jlong>(host->historySkipped());
}

// Заранее снять CPU-копию слоя: тогда нажатие пера не платит за чтение слоя с GPU.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_prefetchStrokeMirror(
    JNIEnv* env, jobject, jlong handle, jint layerId) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return JNI_FALSE;
    }
    try {
        std::string error;
        if (!host->prefetchStrokeMirror(layerId, error)) return JNI_FALSE;
    } catch (const std::exception& e) {
        fail(env, e.what());
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

// Чтения слоя целиком с GPU: на штрихе не должны расти (smoke-критерий).
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_layerReadbacks(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return 0;
    }
    return static_cast<jlong>(host->layerReadbacks());
}

// Сколько микросекунд заняла подготовка «before» в последнем нажатии пера (smoke-критерий).
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_strokePrepMicros(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return 0;
    }
    return static_cast<jlong>(host->lastStrokePrepMicros());
}

// Микросекунды фонового прогрева GPU (0 — прогрев не удался и не считается).
extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_warmupMicros(
    JNIEnv* env, jobject, jlong handle) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return 0;
    }
    return static_cast<jlong>(host->warmupMicros());
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_setSmudgeParams(
    JNIEnv* env, jobject, jlong handle, jfloat strength, jfloat lengthPx, jfloat spacingPx,
    jfloat pressureInfluence) {
    auto* host = from(handle);
    if (!host) {
        fail(env, "null host");
        return;
    }
    try {
        std::string error;
        if (!host->setSmudgeParams(strength, lengthPx, spacingPx, pressureInfluence, error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_restoreStrokePatch(
    JNIEnv* env, jobject, jlong handle, jlong generation, jint x, jint y, jint w, jint h, jbyteArray bytes) {
    auto* host = from(handle);
    if (!host || !bytes) {
        fail(env, "invalid stroke patch");
        return;
    }
    const jsize size = env->GetArrayLength(bytes);
    if (size <= 0 || size > 8 * 1024 * 1024) {
        fail(env, "invalid stroke patch size");
        return;
    }
    try {
        std::vector<unsigned char> pixels(static_cast<size_t>(size));
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(pixels.data()));
        if (env->ExceptionCheck()) return;
        std::string error;
        if (!host->restoreStrokePatch(generation, x, y, w, h, pixels.data(), pixels.size(), error)) fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_restoreLayerStrokePatch(
    JNIEnv* env, jobject, jlong handle, jint layerId, jlong generation, jint x, jint y, jint w, jint h,
    jbyteArray bytes) {
    auto* host = from(handle);
    if (!host || !bytes) {
        fail(env, "invalid stroke patch");
        return;
    }
    const jsize size = env->GetArrayLength(bytes);
    if (size <= 0 || size > 8 * 1024 * 1024) {
        fail(env, "invalid stroke patch size");
        return;
    }
    try {
        std::vector<unsigned char> pixels(static_cast<size_t>(size));
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(pixels.data()));
        if (env->ExceptionCheck()) return;
        std::string error;
        if (!host->restoreLayerStrokePatch(layerId, generation, x, y, w, h, pixels.data(), pixels.size(), error))
            fail(env, error);
    } catch (const std::exception& e) {
        fail(env, e.what());
    }
}
