#pragma once
#ifdef _WIN32
#include <windows.h>
#include <cstdio>
#define VT_TAG "VT/Native"
#define VT_LOG(...) do { char message[2048]; std::snprintf(message, sizeof(message), __VA_ARGS__); OutputDebugStringA(VT_TAG ": "); OutputDebugStringA(message); OutputDebugStringA("\n"); std::fprintf(stderr, "%s: %s\n", VT_TAG, message); } while (0)
#define LOGI(...) VT_LOG(__VA_ARGS__)
#define LOGW(...) VT_LOG(__VA_ARGS__)
#define LOGE(...) VT_LOG(__VA_ARGS__)
#else
#include <android/log.h>
#define VT_TAG "VT/Native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, VT_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, VT_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, VT_TAG, __VA_ARGS__)
#endif
