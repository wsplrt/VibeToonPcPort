// S1 diagnostic: a native HWND, ANGLE D3D11, GLES 3, and a triangle.
// A visible physical-GPU test is still required; CI is not sufficient.
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <EGL/eglext_angle.h>
#include <GLES3/gl3.h>
#include <cstdio>

static bool running = true;
static LRESULT CALLBACK windowProc(HWND hwnd, UINT message, WPARAM wp, LPARAM lp) {
    if (message == WM_CLOSE) { DestroyWindow(hwnd); return 0; }
    if (message == WM_DESTROY) { running = false; PostQuitMessage(0); return 0; }
    return DefWindowProcW(hwnd, message, wp, lp);
}
static GLuint shader(GLenum type, const char* source) {
    GLuint id = glCreateShader(type);
    glShaderSource(id, 1, &source, nullptr);
    glCompileShader(id);
    GLint ok = 0;
    glGetShaderiv(id, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[2048] = {};
        glGetShaderInfoLog(id, sizeof(log), nullptr, log);
        std::fprintf(stderr, "shader error: %s\n", log);
        glDeleteShader(id);
        return 0;
    }
    return id;
}
int main() {
    HINSTANCE instance = GetModuleHandleW(nullptr);
    WNDCLASSW wc{};
    wc.lpfnWndProc = windowProc; wc.hInstance = instance; wc.lpszClassName = L"VibeToonAngleSmoke";
    if (!RegisterClassW(&wc)) { std::fprintf(stderr, "RegisterClass failed: %lu\n", GetLastError()); return 1; }
    HWND window = CreateWindowExW(0, wc.lpszClassName, L"ANGLE D3D11 triangle smoke", WS_OVERLAPPEDWINDOW,
        CW_USEDEFAULT, CW_USEDEFAULT, 800, 600, nullptr, nullptr, instance, nullptr);
    if (!window) { std::fprintf(stderr, "CreateWindow failed: %lu\n", GetLastError()); return 1; }
    ShowWindow(window, SW_SHOW);
    auto getPlatformDisplay = reinterpret_cast<PFNEGLGETPLATFORMDISPLAYEXTPROC>(eglGetProcAddress("eglGetPlatformDisplayEXT"));
    if (!getPlatformDisplay) { std::fprintf(stderr, "eglGetPlatformDisplayEXT unavailable\n"); DestroyWindow(window); return 1; }
    const EGLint attrs[] = {EGL_PLATFORM_ANGLE_TYPE_ANGLE, EGL_PLATFORM_ANGLE_TYPE_D3D11_ANGLE, EGL_NONE};
    EGLDisplay display = getPlatformDisplay(EGL_PLATFORM_ANGLE_ANGLE, EGL_DEFAULT_DISPLAY, attrs);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr)) {
        std::fprintf(stderr, "D3D11 EGL display/init failed: 0x%x\n", eglGetError()); DestroyWindow(window); return 1;
    }
    EGLSurface surface = EGL_NO_SURFACE;
    EGLContext context = EGL_NO_CONTEXT;
    GLuint program = 0, vao = 0;
    int result = 1;
    do {
        if (!eglBindAPI(EGL_OPENGL_ES_API)) { std::fprintf(stderr, "eglBindAPI: 0x%x\n", eglGetError()); break; }
        const EGLint configAttrs[] = {EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        EGLConfig config{}; EGLint count = 0;
        if (!eglChooseConfig(display, configAttrs, &config, 1, &count) || count != 1) {
            std::fprintf(stderr, "eglChooseConfig: 0x%x\n", eglGetError()); break;
        }
        surface = eglCreateWindowSurface(display, config, window, nullptr);
        const EGLint contextAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, contextAttrs);
        if (surface == EGL_NO_SURFACE || context == EGL_NO_CONTEXT || !eglMakeCurrent(display, surface, surface, context)) {
            std::fprintf(stderr, "surface/context/current failed: 0x%x\n", eglGetError()); break;
        }
        std::printf("EGL: %s\nGL version: %s\nGL renderer: %s\n", eglQueryString(display, EGL_VERSION),
            glGetString(GL_VERSION), glGetString(GL_RENDERER));
        const char* vs = "#version 300 es\nconst vec2 p[3]=vec2[3](vec2(0.0,0.8),vec2(-0.8,-0.8),vec2(0.8,-0.8)); void main(){gl_Position=vec4(p[gl_VertexID],0.,1.);}";
        const char* fs = "#version 300 es\nprecision mediump float; out vec4 color; void main(){color=vec4(0.2,0.7,0.9,1.0);}";
        GLuint vert = shader(GL_VERTEX_SHADER, vs), frag = shader(GL_FRAGMENT_SHADER, fs);
        if (!vert || !frag) { if (vert) glDeleteShader(vert); if (frag) glDeleteShader(frag); break; }
        program = glCreateProgram(); glAttachShader(program, vert); glAttachShader(program, frag); glLinkProgram(program);
        glDeleteShader(vert); glDeleteShader(frag);
        GLint linked = 0; glGetProgramiv(program, GL_LINK_STATUS, &linked);
        if (!linked) { char log[2048] = {}; glGetProgramInfoLog(program, sizeof(log), nullptr, log); std::fprintf(stderr, "link error: %s\n", log); break; }
        glGenVertexArrays(1, &vao); glBindVertexArray(vao); glUseProgram(program);
        result = 0;
        while (running) {
            MSG msg;
            while (PeekMessageW(&msg, nullptr, 0, 0, PM_REMOVE)) { if (msg.message == WM_QUIT) running = false; TranslateMessage(&msg); DispatchMessageW(&msg); }
            if (!running) break;
            RECT rect{}; GetClientRect(window, &rect);
            int width = rect.right - rect.left, height = rect.bottom - rect.top;
            if (width > 0 && height > 0) {
                glViewport(0, 0, width, height); glClearColor(0.08f, 0.08f, 0.1f, 1.f); glClear(GL_COLOR_BUFFER_BIT);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                if (!eglSwapBuffers(display, surface)) { std::fprintf(stderr, "eglSwapBuffers: 0x%x\n", eglGetError()); result = 1; break; }
            }
            Sleep(16);
        }
    } while (false);
    if (context != EGL_NO_CONTEXT && eglGetCurrentContext() == context) {
        if (vao) glDeleteVertexArrays(1, &vao);
        if (program) glDeleteProgram(program);
    }
    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
    if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
    eglTerminate(display);
    if (IsWindow(window)) DestroyWindow(window);
    UnregisterClassW(wc.lpszClassName, instance);
    return result;
}
