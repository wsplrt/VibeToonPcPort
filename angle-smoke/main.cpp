#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <cstdio>

int main() {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY) {
        std::printf("FAIL: eglGetDisplay returned EGL_NO_DISPLAY (EGL error 0x%x)\n", eglGetError());
        return 1;
    }
    EGLint major = 0, minor = 0;
    if (!eglInitialize(display, &major, &minor)) {
        std::printf("FAIL: eglInitialize failed (EGL error 0x%x)\n", eglGetError());
        return 1;
    }
    const char* vendor = eglQueryString(display, EGL_VENDOR);
    const char* version = eglQueryString(display, EGL_VERSION);
    std::printf("OK: EGL %d.%d\n", major, minor);
    std::printf("Vendor: %s\n", vendor ? vendor : "(unavailable)");
    std::printf("Version: %s\n", version ? version : "(unavailable)");
    eglTerminate(display);
    return 0;
}
