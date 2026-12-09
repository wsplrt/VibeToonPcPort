#include "gfx/GLCore.hpp"

#include <cstring>

namespace vibetoon::gl {
namespace {

Functions g_functions;
bool g_loaded = false;

template <typename T>
bool bind(T& slot, void* (*getProcAddress)(const char*), const char* name) {
    void* address = getProcAddress(name);
    if (!address) return false;
    std::memcpy(&slot, &address, sizeof(void*));
    return true;
}

}  // namespace

Functions& fn() { return g_functions; }

bool load(void* (*getProcAddress)(const char*)) {
    if (g_loaded) return true;
    if (!getProcAddress) return false;

    bool ok = true;
    auto need = [&](auto& slot, const char* name) { ok = bind(slot, getProcAddress, name) && ok; };

    need(g_functions.GenTextures, "glGenTextures");
    need(g_functions.DeleteTextures, "glDeleteTextures");
    need(g_functions.BindTexture, "glBindTexture");
    need(g_functions.ActiveTexture, "glActiveTexture");
    need(g_functions.TexImage2D, "glTexImage2D");
    need(g_functions.TexSubImage2D, "glTexSubImage2D");
    need(g_functions.TexParameteri, "glTexParameteri");
    need(g_functions.PixelStorei, "glPixelStorei");

    need(g_functions.CreateShader, "glCreateShader");
    need(g_functions.ShaderSource, "glShaderSource");
    need(g_functions.CompileShader, "glCompileShader");
    need(g_functions.GetShaderiv, "glGetShaderiv");
    need(g_functions.GetShaderInfoLog, "glGetShaderInfoLog");
    need(g_functions.DeleteShader, "glDeleteShader");
    need(g_functions.CreateProgram, "glCreateProgram");
    need(g_functions.AttachShader, "glAttachShader");
    need(g_functions.LinkProgram, "glLinkProgram");
    need(g_functions.GetProgramiv, "glGetProgramiv");
    need(g_functions.GetProgramInfoLog, "glGetProgramInfoLog");
    need(g_functions.DeleteProgram, "glDeleteProgram");
    need(g_functions.UseProgram, "glUseProgram");
    need(g_functions.GetUniformLocation, "glGetUniformLocation");
    need(g_functions.Uniform1i, "glUniform1i");
    need(g_functions.Uniform1f, "glUniform1f");
    need(g_functions.Uniform2f, "glUniform2f");
    need(g_functions.Uniform4f, "glUniform4f");

    need(g_functions.GenVertexArrays, "glGenVertexArrays");
    need(g_functions.DeleteVertexArrays, "glDeleteVertexArrays");
    need(g_functions.BindVertexArray, "glBindVertexArray");
    need(g_functions.GenBuffers, "glGenBuffers");
    need(g_functions.DeleteBuffers, "glDeleteBuffers");
    need(g_functions.BindBuffer, "glBindBuffer");
    need(g_functions.BufferData, "glBufferData");
    need(g_functions.EnableVertexAttribArray, "glEnableVertexAttribArray");
    need(g_functions.VertexAttribPointer, "glVertexAttribPointer");
    need(g_functions.DrawArrays, "glDrawArrays");

    need(g_functions.GenFramebuffers, "glGenFramebuffers");
    need(g_functions.DeleteFramebuffers, "glDeleteFramebuffers");
    need(g_functions.BindFramebuffer, "glBindFramebuffer");
    need(g_functions.FramebufferTexture2D, "glFramebufferTexture2D");
    need(g_functions.CheckFramebufferStatus, "glCheckFramebufferStatus");

    need(g_functions.Viewport, "glViewport");
    need(g_functions.ClearColor, "glClearColor");
    need(g_functions.Clear, "glClear");
    need(g_functions.Enable, "glEnable");
    need(g_functions.Disable, "glDisable");
    need(g_functions.BlendFunc, "glBlendFunc");
    need(g_functions.Finish, "glFinish");

    g_loaded = ok;
    return ok;
}

}  // namespace vibetoon::gl
