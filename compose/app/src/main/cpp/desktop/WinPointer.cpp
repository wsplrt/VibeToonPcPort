// HWND subclass and POINTER APIs run on the HWND owner thread. No GL work here.
#include <windows.h>
#include <commctrl.h>
#include <jawt.h>
#include <jawt_md.h>
#include <jni.h>
#include <atomic>
#include <cstdio>
#include <mutex>
#include <memory>
#include <future>
#include <thread>
#include <unordered_map>
#include "desktop/PointerPolicy.h"
#include "desktop/WindowThemeWin32.h"

namespace {
struct Adapter {
    HWND hwnd; JavaVM* vm; jobject receiver; jmethodID eventMethod; jmethodID statusMethod;
    jmethodID sessionMethod;   // onNativeWindowSession(kind, width, height): перетаскивание/ресайз окна
    HHOOK hook = nullptr, destroyHook = nullptr, msgHook = nullptr, dpiHook = nullptr;
    uintptr_t cookie = 0; bool installed = false, destroyBeforeInstallForSmoke = false;
    UINT32 active = 0; bool hasActive = false; int kind = 0, eraser = 0;
    float x = 0, y = 0, pressure = 1, tiltX = 0, tiltY = 0;
};
std::mutex mutex;
std::unordered_map<HWND, std::shared_ptr<Adapter>> adapters;
constexpr wchar_t kOwnerProperty[] = L"VibeToon.PointerAdapter.Cookie.v1";
std::atomic<uintptr_t> nextCookie{1};
UINT controlMessage() { static UINT msg = RegisterWindowMessageW(L"VibeToon.PointerAdapter.Control.v1"); return msg; }

struct Env {
    JavaVM* vm; JNIEnv* env = nullptr; bool attached = false;
    explicit Env(JavaVM* v) : vm(v) {
        if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED)
            attached = vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) == JNI_OK;
    }
    ~Env() { if (attached) vm->DetachCurrentThread(); }
};
void status(Adapter* a, bool ok) {
    if (!a->receiver) return;
    Env e(a->vm); if (!e.env) return;
    e.env->CallVoidMethod(a->receiver, a->statusMethod, ok ? JNI_TRUE : JNI_FALSE);
    if (e.env->ExceptionCheck()) e.env->ExceptionClear();
}
void emit(Adapter* a, int phase) {
    if (!a->receiver) return;
    Env e(a->vm); if (!e.env) return;
    e.env->CallVoidMethod(a->receiver, a->eventMethod, phase, static_cast<jint>(a->active), a->kind, a->eraser,
        a->x, a->y, a->pressure, a->tiltX, a->tiltY);
    if (e.env->ExceptionCheck()) e.env->ExceptionClear();
}
// WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE/WM_SIZE: пока Windows крутит модальный цикл перемещения
// окна, кадр нужно пере-презентовать, а тяжёлый ResizeBuffers — отложить. Отдаём это в Java.
void emitSession(Adapter* a, int kind, int width, int height) {
    if (!a->receiver || !a->sessionMethod) return;
    Env e(a->vm); if (!e.env) return;
    e.env->CallVoidMethod(a->receiver, a->sessionMethod, static_cast<jint>(kind),
                          static_cast<jint>(width), static_cast<jint>(height));
    if (e.env->ExceptionCheck()) e.env->ExceptionClear();
}
// Постоянный WH_GETMESSAGE перехватчик потока окна: WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE приходят
// только верхнеуровневому окну (рамке), а вложенный холст их не видит. Здесь ловим их и сообщаем
// в Java, чтобы на время модального цикла перетаскивания/ресайза кадр только пере-презентовался.
LRESULT CALLBACK messageHook(int code, WPARAM wp, LPARAM lp) {
    if (code >= 0) {
        auto* m = reinterpret_cast<MSG*>(lp);
        if (m && m->hwnd && (m->message == WM_ENTERSIZEMOVE || m->message == WM_EXITSIZEMOVE)) {
            std::shared_ptr<Adapter> a;
            {
                std::lock_guard<std::mutex> lock(mutex);
                for (auto& entry : adapters) {
                    if (!entry.second->installed || !entry.second->sessionMethod) continue;
                    if (entry.first == m->hwnd || GetAncestor(entry.first, GA_ROOT) == m->hwnd) { a = entry.second; break; }
                }
            }
            if (a) {
                emitSession(a.get(), m->message == WM_ENTERSIZEMOVE ? 1 : 2, 0, 0);
            }
        }
    }
    return CallNextHookEx(nullptr, code, wp, lp);
}
// WM_DPICHANGED is sent synchronously to the top-level window and is not observed by
// WH_GETMESSAGE. Watch dispatched messages on the HWND owner thread instead.
LRESULT CALLBACK dpiMessageHook(int code, WPARAM wp, LPARAM lp) {
    if (code >= 0) {
        auto* message = reinterpret_cast<CWPSTRUCT*>(lp);
        if (message && message->message == WM_DPICHANGED && message->hwnd) {
            std::shared_ptr<Adapter> a;
            {
                std::lock_guard<std::mutex> lock(mutex);
                for (auto& entry : adapters) {
                    if (!entry.second->installed || !entry.second->sessionMethod) continue;
                    if (entry.first == message->hwnd || GetAncestor(entry.first, GA_ROOT) == message->hwnd) {
                        a = entry.second; break;
                    }
                }
            }
            if (a) emitSession(a.get(), 4, 0, 0);
        }
    }
    return CallNextHookEx(nullptr, code, wp, lp);
}
void destroy(const std::shared_ptr<Adapter>& a) {
    {
        std::lock_guard<std::mutex> lock(mutex);
        auto i = adapters.find(a->hwnd);
        if (i == adapters.end() || i->second != a) return;
        adapters.erase(i);
    }
    if (GetPropW(a->hwnd, kOwnerProperty) == reinterpret_cast<HANDLE>(a->cookie)) RemovePropW(a->hwnd, kOwnerProperty);
    if (a->hook) { UnhookWindowsHookEx(a->hook); a->hook = nullptr; }
    if (a->destroyHook) { UnhookWindowsHookEx(a->destroyHook); a->destroyHook = nullptr; }
    if (a->msgHook) { UnhookWindowsHookEx(a->msgHook); a->msgHook = nullptr; }
    if (a->dpiHook) { UnhookWindowsHookEx(a->dpiHook); a->dpiHook = nullptr; }
    Env e(a->vm); if (e.env && a->receiver) e.env->DeleteGlobalRef(a->receiver);
    a->receiver = nullptr;
}
LRESULT CALLBACK subclass(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp, UINT_PTR id, DWORD_PTR data) {
    std::shared_ptr<Adapter> a;
    { std::lock_guard<std::mutex> lock(mutex); auto it = adapters.find(hwnd);
      if (it != adapters.end() && it->second.get() == reinterpret_cast<Adapter*>(data)) a = it->second; }
    if (!a) return DefSubclassProc(hwnd, msg, wp, lp);
    if (msg == controlMessage() && wp == 2 && static_cast<uintptr_t>(lp) == a->cookie) {
        if (a->hasActive) { emit(a.get(), 3); a->hasActive = false; }
        RemoveWindowSubclass(hwnd, subclass, id);
        LRESULT result = DefSubclassProc(hwnd, msg, wp, lp); status(a.get(), false); destroy(a); return result;
    }
    if (msg == controlMessage() && wp == 3 && static_cast<uintptr_t>(lp) == a->cookie) {
        // Reentrant delivery on owner thread: PostMessage cannot post restricted pointer messages.
        SendMessageW(hwnd, WM_POINTERDOWN, 0, 0);
        status(a.get(), true); return 0;
    }
    if (msg == WM_NCDESTROY) {
        if (a->hasActive) { emit(a.get(), 3); a->hasActive = false; }
        RemoveWindowSubclass(hwnd, subclass, id);
        LRESULT result = DefSubclassProc(hwnd, msg, wp, lp); destroy(a); return result;
    }
    if (msg == WM_ENTERSIZEMOVE || msg == WM_EXITSIZEMOVE || msg == WM_SIZE) {
        // 1 — начался жест перемещения/ресайза (WM_ENTERSIZEMOVE),
        // 2 — жест закончился (WM_EXITSIZEMOVE), 3 — очередной WM_SIZE с новым клиентским размером.
        const int kind = msg == WM_ENTERSIZEMOVE ? 1 : msg == WM_EXITSIZEMOVE ? 2 : 3;
        const int cw = msg == WM_SIZE ? static_cast<int>(LOWORD(lp)) : 0;
        const int ch = msg == WM_SIZE ? static_cast<int>(HIWORD(lp)) : 0;
        emitSession(a.get(), kind, cw, ch);
        return DefSubclassProc(hwnd, msg, wp, lp);
    }
    if (msg == WM_ERASEBKGND) {
        // Область только что открылась (ресайз) — закрашиваем цветом холста сами, не отдавая
        // это DefWindowProc с системной (белой) кистью.
        if (vt::windowtheme::fillClientArea(hwnd, reinterpret_cast<HDC>(wp))) return 1;
        return DefSubclassProc(hwnd, msg, wp, lp);
    }
    if (msg >= WM_MOUSEFIRST && msg <= WM_MOUSELAST && vt::pointer::promotedMouse(static_cast<uintptr_t>(GetMessageExtraInfo()))) return 0;
    if (msg == WM_POINTERDOWN || msg == WM_POINTERUPDATE || msg == WM_POINTERUP || msg == WM_POINTERCAPTURECHANGED) {
        const UINT32 pid = GET_POINTERID_WPARAM(wp);
        if (msg == WM_POINTERCAPTURECHANGED) {
            if (a->hasActive && a->active == pid) { emit(a.get(), 3); a->hasActive = false; return 0; }
            return DefSubclassProc(hwnd, msg, wp, lp);
        }
        POINTER_INPUT_TYPE type; POINTER_INFO info{};
        if (!GetPointerType(pid, &type) || !GetPointerInfo(pid, &info)) {
            if (a->hasActive && a->active == pid) { emit(a.get(), 3); a->hasActive = false; return 0; }
            return DefSubclassProc(hwnd, msg, wp, lp);
        }
        // A changed or unsupported type for the active ID must cancel the transaction;
        // unrelated unknown pointers must not cancel another pointer's stroke.
        const int currentKind = type == PT_PEN ? 0 : type == PT_MOUSE ? 1 : type == PT_TOUCH ? 2 : -1;
        if (vt::pointer::cancelOnTypeChange(a->hasActive, a->active, pid, a->kind, currentKind)) {
            emit(a.get(), 3); a->hasActive = false; return 0;
        }
        // Only pen and touch use WM_POINTER; mouse stays on AWT (where real mouse messages are never suppressed).
        if (currentKind < 0 || currentKind == 1) return DefSubclassProc(hwnd, msg, wp, lp);
        if (msg == WM_POINTERDOWN) {
            if (a->hasActive) return 0;
            a->active = pid; a->hasActive = true; a->kind = currentKind; a->eraser = 0;
            SetCapture(hwnd);
        } else if (!a->hasActive) {
            // Перо в воздухе (WM_POINTERUPDATE без касания): отдаём позицию фазой 4, чтобы
            // кольцо-прицел ходило за пером. Штрих не начинается, захват не берём.
            if (currentKind != 0) return 0;
            POINT hp = info.ptPixelLocation; RECT hr{};
            if (!ScreenToClient(hwnd, &hp) || !GetClientRect(hwnd, &hr) || hr.right <= 0 || hr.bottom <= 0) return 0;
            a->kind = currentKind; a->eraser = 0;
            a->x = static_cast<float>(hp.x) / static_cast<float>(hr.right);
            a->y = static_cast<float>(hp.y) / static_cast<float>(hr.bottom);
            a->pressure = 0.f; a->tiltX = a->tiltY = 0.f;
            emit(a.get(), 4);
            return 0;
        } else if (a->active != pid) return 0;
        POINT p = info.ptPixelLocation; RECT rect{};
        if (!ScreenToClient(hwnd, &p) || !GetClientRect(hwnd, &rect) || rect.right <= 0 || rect.bottom <= 0) {
            emit(a.get(), 3); a->hasActive = false; if (GetCapture() == hwnd) ReleaseCapture(); return 0;
        }
        a->x = static_cast<float>(p.x) / rect.right; a->y = static_cast<float>(p.y) / rect.bottom;
        a->pressure = vt::pointer::effectivePressure(currentKind, 0.f); a->tiltX = a->tiltY = 0.f;
        if (type == PT_PEN) {
            POINTER_PEN_INFO pen{};
            if (!GetPointerPenInfo(pid, &pen)) { emit(a.get(), 3); a->hasActive = false; if (GetCapture() == hwnd) ReleaseCapture(); return 0; }
            a->pressure = vt::pointer::pressure((pen.penMask & PEN_MASK_PRESSURE) != 0, pen.pressure);
            a->tiltX = vt::pointer::tilt((pen.penMask & PEN_MASK_TILT_X) != 0, pen.tiltX);
            a->tiltY = vt::pointer::tilt((pen.penMask & PEN_MASK_TILT_Y) != 0, pen.tiltY);
            if (msg == WM_POINTERDOWN) a->eraser = vt::pointer::eraser(pen.penFlags) ? 1 : 0;
        }
        const bool cancel = (info.pointerFlags & POINTER_FLAG_CANCELED) != 0;
        const int phase = cancel ? 3 : msg == WM_POINTERDOWN ? 0 : msg == WM_POINTERUP ? 2 : 1;
        emit(a.get(), phase);
        if (phase == 2 || phase == 3) { a->hasActive = false; if (GetCapture() == hwnd) ReleaseCapture(); }
        return 0;
    }
    return DefSubclassProc(hwnd, msg, wp, lp);
}
LRESULT CALLBACK installHook(int code, WPARAM wp, LPARAM lp) {
    if (code >= 0) {
        auto* m = reinterpret_cast<MSG*>(lp);
        std::shared_ptr<Adapter> a;
        { std::lock_guard<std::mutex> lock(mutex); auto it = adapters.find(m->hwnd); if (it != adapters.end()) a = it->second; }
        if (a && !a->installed && m->message == controlMessage() && m->wParam == 1 && static_cast<uintptr_t>(m->lParam) == a->cookie) {
            if (a->destroyBeforeInstallForSmoke) {
                // Deterministic test of WM_NCDESTROY while the install hook holds a reference.
                DestroyWindow(a->hwnd);
                PostQuitMessage(0);
                return CallNextHookEx(nullptr, code, wp, lp);
            }
            const bool ok = IsWindow(a->hwnd) && GetPropW(a->hwnd, kOwnerProperty) == reinterpret_cast<HANDLE>(a->cookie) &&
                SetWindowSubclass(a->hwnd, subclass, 1, reinterpret_cast<DWORD_PTR>(a.get())) != FALSE;
            a->installed = ok;
            if (ok) {
                // Окно уже создано: тёмная подложка и рамка DWM ставятся здесь, на потоке окна.
                vt::windowtheme::applyWindowTheme(a->hwnd);
                // Тот же поток окна: перехватчик видит WM_ENTERSIZEMOVE/WM_EXITSIZEMOVE рамки.
                a->msgHook = SetWindowsHookExW(WH_GETMESSAGE, messageHook, nullptr, GetCurrentThreadId());
                a->dpiHook = SetWindowsHookExW(WH_CALLWNDPROC, dpiMessageHook, nullptr, GetCurrentThreadId());
            }
            HHOOK h = a->hook; a->hook = nullptr; if (h) UnhookWindowsHookEx(h);
            h = a->destroyHook; a->destroyHook = nullptr; if (h) UnhookWindowsHookEx(h);
            if (!ok) std::fprintf(stderr, "Pointer adapter: subclass installation failed\n");
            status(a.get(), ok);
            if (!ok) destroy(a);
        }
    }
    return CallNextHookEx(nullptr, code, wp, lp);
}
// WM_NCDESTROY is usually sent rather than posted. Watch it separately while
// installation is pending so a disappearing Canvas cannot strand the hook/ref.
LRESULT CALLBACK pendingDestroyHook(int code, WPARAM wp, LPARAM lp) {
    if (code >= 0) {
        auto* m = reinterpret_cast<CWPSTRUCT*>(lp);
        if (m->message == WM_NCDESTROY) {
            std::shared_ptr<Adapter> a;
            { std::lock_guard<std::mutex> lock(mutex); auto it = adapters.find(m->hwnd); if (it != adapters.end()) a = it->second; }
            if (a && !a->installed) { status(a.get(), false); destroy(a); }
        }
    }
    return CallNextHookEx(nullptr, code, wp, lp);
}
void fail(JNIEnv* env, const char* text) {
    jclass cls = env->FindClass("java/lang/IllegalStateException"); if (cls) env->ThrowNew(cls, text);
}
jlong scheduleAdapter(JNIEnv* env, HWND hwnd, jobject receiver, bool destroyForSmoke) {
    if (!hwnd || !IsWindow(hwnd) || !controlMessage()) { fail(env, "No valid HWND"); return 0; }
    jclass cls = env->GetObjectClass(receiver);
    jmethodID event = env->GetMethodID(cls, "onNativePointer", "(IIIIFFFFF)V");
    jmethodID result = env->GetMethodID(cls, "onNativePointerStatus", "(Z)V");
    // Необязательный колбэк: если Java-сторона его не объявила, жест просто не сообщается.
    jmethodID session = env->GetMethodID(cls, "onNativeWindowSession", "(III)V");
    if (!session) env->ExceptionClear();
    env->DeleteLocalRef(cls);
    if (!event || !result) return 0;
    auto a = std::make_shared<Adapter>(); a->hwnd = hwnd; a->eventMethod = event; a->statusMethod = result; a->destroyBeforeInstallForSmoke = destroyForSmoke;
    a->sessionMethod = session;
    env->GetJavaVM(&a->vm); a->receiver = env->NewGlobalRef(receiver); a->cookie = nextCookie.fetch_add(1);
    if (!a->receiver) return 0;
    const uintptr_t cookie = a->cookie;
    DWORD thread = 0; bool scheduled = false, duplicate = false;
    {
        // Do not let either hook free a until setup has finished.
        std::lock_guard<std::mutex> lock(mutex);
        if (adapters.count(hwnd) || GetPropW(hwnd, kOwnerProperty)) duplicate = true;
        else if (IsWindow(hwnd) && SetPropW(hwnd, kOwnerProperty, reinterpret_cast<HANDLE>(cookie))) {
            adapters[hwnd] = a;
            thread = GetWindowThreadProcessId(hwnd, nullptr);
            if (thread) {
                a->hook = SetWindowsHookExW(WH_GETMESSAGE, installHook, nullptr, thread);
                a->destroyHook = SetWindowsHookExW(WH_CALLWNDPROC, pendingDestroyHook, nullptr, thread);
                scheduled = a->hook && a->destroyHook && PostMessageW(hwnd, controlMessage(), 1, static_cast<LPARAM>(cookie));
            }
            if (!scheduled) { adapters.erase(hwnd); if (GetPropW(hwnd, kOwnerProperty) == reinterpret_cast<HANDLE>(cookie)) RemovePropW(hwnd, kOwnerProperty); }
        }
    }
    if (!scheduled) {
        if (a->hook) UnhookWindowsHookEx(a->hook);
        if (a->destroyHook) UnhookWindowsHookEx(a->destroyHook);
        env->DeleteGlobalRef(a->receiver); a->receiver = nullptr;
        fail(env, duplicate ? "Pointer adapter already installed" : "Unable to schedule pointer subclass on HWND thread"); return 0;
    }
    return static_cast<jlong>(cookie);
}

}

extern "C" JNIEXPORT jlong JNICALL Java_com_vibetoon_desktop_NativeSmoke_installPointerAdapter(JNIEnv* env, jobject, jobject component, jobject receiver) {
    JAWT awt{}; awt.version = JAWT_VERSION_1_4;
    if (!JAWT_GetAWT(env, &awt)) { fail(env, "JAWT unavailable"); return 0; }
    JAWT_DrawingSurface* surface = awt.GetDrawingSurface(env, component);
    if (!surface) { fail(env, "No heavyweight drawing surface"); return 0; }
    struct SurfaceGuard {
        JAWT* awt; JAWT_DrawingSurface* surface; bool locked = false;
        ~SurfaceGuard() { if (locked) surface->Unlock(surface); awt->FreeDrawingSurface(surface); }
    } guard{&awt, surface};
    HWND hwnd = nullptr;
    guard.locked = !(surface->Lock(surface) & JAWT_LOCK_ERROR);
    if (guard.locked) {
        JAWT_DrawingSurfaceInfo* info = surface->GetDrawingSurfaceInfo(surface);
        if (info) { hwnd = static_cast<JAWT_Win32DrawingSurfaceInfo*>(info->platformInfo)->hwnd; surface->FreeDrawingSurfaceInfo(info); }
    }
    return scheduleAdapter(env, hwnd, receiver, false);
}

extern "C" JNIEXPORT void JNICALL Java_com_vibetoon_desktop_NativeSmoke_removePointerAdapter(JNIEnv*, jobject, jlong cookie) {
    std::lock_guard<std::mutex> lock(mutex);
    for (const auto& item : adapters) if (item.second->cookie == static_cast<uintptr_t>(cookie)) {
        PostMessageW(item.first, controlMessage(), 2, static_cast<LPARAM>(item.second->cookie)); return;
    }
}

// Test-only probe: dispatch a fabricated ID synchronously from the HWND thread.
// The acknowledgement proves only procedure routing, not real pen input.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_probePointerAdapter(JNIEnv*, jobject, jlong cookie) {
    std::lock_guard<std::mutex> lock(mutex);
    for (const auto& item : adapters) if (item.second->cookie == static_cast<uintptr_t>(cookie)) {
        return PostMessageW(item.first, controlMessage(), 3, static_cast<LPARAM>(item.second->cookie)) ? JNI_TRUE : JNI_FALSE;
    }
    return JNI_FALSE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_pointerAdapterRegistered(JNIEnv*, jobject, jlong cookie) {
    std::lock_guard<std::mutex> lock(mutex);
    for (const auto& item : adapters) if (item.second->cookie == static_cast<uintptr_t>(cookie)) return JNI_TRUE;
    return JNI_FALSE;
}

// Creates an ordinary test HWND on its own thread, then forces destruction in the
// install hook before SetWindowSubclass. No physical pen and no AWT peer is faked.
extern "C" JNIEXPORT jboolean JNICALL Java_com_vibetoon_desktop_NativeSmoke_pointerDestroyDuringInstallForSmoke(JNIEnv* env, jobject, jobject receiver) {
    std::promise<HWND> ready; auto future = ready.get_future();
    std::thread owner([p = std::move(ready)]() mutable {
        HWND hwnd = CreateWindowExW(0, L"STATIC", L"pointer-race", WS_OVERLAPPED, 0, 0, 10, 10, nullptr, nullptr, GetModuleHandleW(nullptr), nullptr);
        p.set_value(hwnd);
        if (!hwnd) return;
        MSG msg; while (GetMessageW(&msg, nullptr, 0, 0) > 0) { TranslateMessage(&msg); DispatchMessageW(&msg); }
        if (IsWindow(hwnd)) DestroyWindow(hwnd);
    });
    const HWND hwnd = future.get();
    if (!hwnd) { owner.join(); return JNI_FALSE; }
    const DWORD tid = GetWindowThreadProcessId(hwnd, nullptr);
    const jlong cookie = scheduleAdapter(env, hwnd, receiver, true);
    if (!cookie) PostThreadMessageW(tid, WM_QUIT, 0, 0);
    // An unexpectedly stuck hook must not hang the whole Windows CI job forever.
    if (WaitForSingleObject(owner.native_handle(), 10000) != WAIT_OBJECT_0) {
        PostThreadMessageW(tid, WM_QUIT, 0, 0); owner.detach(); return JNI_FALSE;
    }
    owner.join();
    if (!cookie) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(mutex);
    for (const auto& item : adapters) if (item.second->cookie == static_cast<uintptr_t>(cookie)) return JNI_FALSE;
    return !IsWindow(hwnd) ? JNI_TRUE : JNI_FALSE;
}
