/**
 * JNI-мост системных диалогов (sprint 27).
 *
 * Один вход: `NativeFileDialog.show(kind, title, defaultExtension, suggestedName, labels, patterns)`.
 * Ответ — массив из четырёх строк: `[итог, путь, индекс фильтра, строка журнала]`, где итог —
 * `chosen` / `cancelled` / `failed`. Такой контракт выбран специально: «отмена» и «сбой» — это
 * разные вещи, и если их склеить в `null`, приложение показывало бы Swing-диалог **после**
 * того, как пользователь уже нажал «Отмена» в системном окне.
 *
 * Любое исключение (нехватка памяти, неожиданный сбой COM) превращается в `failed`: Kotlin
 * обязан уметь откатиться на привычный диалог, а не упасть.
 */
#include <jni.h>

#include <string>
#include <vector>

#include "desktop/FileDialogWin32.h"

namespace {

std::wstring toWide(JNIEnv* env, jstring text) {
    if (text == nullptr) return std::wstring();
    const jsize length = env->GetStringLength(text);
    if (length <= 0) return std::wstring();
    const jchar* chars = env->GetStringChars(text, nullptr);
    if (chars == nullptr) return std::wstring();
    std::wstring result(chars, chars + length);
    env->ReleaseStringChars(text, chars);
    return result;
}

std::vector<std::wstring> splitPatterns(const std::wstring& text) {
    std::vector<std::wstring> patterns;
    std::wstring current;
    for (wchar_t c : text) {
        if (c == L';' || c == L'|') {
            if (!current.empty()) patterns.push_back(current);
            current.clear();
            continue;
        }
        current.push_back(c);
    }
    if (!current.empty()) patterns.push_back(current);
    return patterns;
}

jobjectArray failureArray(JNIEnv* env, const char* detail) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(4, stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (result == nullptr) return nullptr;
    jstring outcome = env->NewStringUTF("failed");
    jstring path = env->NewStringUTF("");
    jstring index = env->NewStringUTF("-1");
    jstring log = env->NewStringUTF(detail);
    if (outcome == nullptr || path == nullptr || index == nullptr || log == nullptr) return nullptr;
    env->SetObjectArrayElement(result, 0, outcome);
    env->SetObjectArrayElement(result, 1, path);
    env->SetObjectArrayElement(result, 2, index);
    env->SetObjectArrayElement(result, 3, log);
    env->DeleteLocalRef(outcome);
    env->DeleteLocalRef(path);
    env->DeleteLocalRef(index);
    env->DeleteLocalRef(log);
    return result;
}

jobjectArray buildResponse(JNIEnv* env, const vt::desktop::FileDialogResponse& response) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(4, stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (result == nullptr) return nullptr;

    const char* outcomeText = "failed";
    switch (response.outcome) {
        case vt::desktop::FileDialogOutcome::Chosen: outcomeText = "chosen"; break;
        case vt::desktop::FileDialogOutcome::Cancelled: outcomeText = "cancelled"; break;
        case vt::desktop::FileDialogOutcome::Failed: outcomeText = "failed"; break;
    }
    jstring outcome = env->NewStringUTF(outcomeText);
    jstring path = env->NewString(
        reinterpret_cast<const jchar*>(response.path.c_str()),
        static_cast<jsize>(response.path.size()));
    const std::string indexText = std::to_string(response.filterIndex);
    jstring index = env->NewStringUTF(indexText.c_str());
    jstring log = env->NewStringUTF(response.log.c_str());
    if (outcome == nullptr || path == nullptr || index == nullptr || log == nullptr) return nullptr;
    env->SetObjectArrayElement(result, 0, outcome);
    env->SetObjectArrayElement(result, 1, path);
    env->SetObjectArrayElement(result, 2, index);
    env->SetObjectArrayElement(result, 3, log);
    env->DeleteLocalRef(outcome);
    env->DeleteLocalRef(path);
    env->DeleteLocalRef(index);
    env->DeleteLocalRef(log);
    return result;
}

}  // namespace

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_vibetoon_desktop_NativeFileDialogJni_show(JNIEnv* env, jobject /*thiz*/,
                                                jint kind,
                                                jstring title,
                                                jstring defaultExtension,
                                                jstring suggestedName,
                                                jobjectArray filterLabels,
                                                jobjectArray filterPatterns) {
    try {
        vt::desktop::FileDialogRequest request;
        // 0 — «Открыть», 1 — «Сохранить как», 2 — выбор папки (значения совпадают с Kotlin).
        request.kind = kind == 1 ? vt::desktop::FileDialogKind::Save
            : (kind == 2 ? vt::desktop::FileDialogKind::Folder : vt::desktop::FileDialogKind::Open);
        request.title = toWide(env, title);
        request.defaultExtension = toWide(env, defaultExtension);
        request.suggestedName = toWide(env, suggestedName);

        const jsize labelCount = filterLabels != nullptr ? env->GetArrayLength(filterLabels) : 0;
        const jsize patternCount = filterPatterns != nullptr ? env->GetArrayLength(filterPatterns) : 0;
        const jsize count = labelCount < patternCount ? labelCount : patternCount;
        for (jsize i = 0; i < count; ++i) {
            auto* label = static_cast<jstring>(env->GetObjectArrayElement(filterLabels, i));
            auto* patterns = static_cast<jstring>(env->GetObjectArrayElement(filterPatterns, i));
            vt::desktop::RawFilter filter;
            filter.label = toWide(env, label);
            filter.patterns = splitPatterns(toWide(env, patterns));
            if (label != nullptr) env->DeleteLocalRef(label);
            if (patterns != nullptr) env->DeleteLocalRef(patterns);
            if (!filter.patterns.empty()) request.filters.push_back(std::move(filter));
        }

        return buildResponse(env, vt::desktop::showNativeFileDialog(request));
    } catch (...) {
        return failureArray(env, "сбой нативного диалога — фолбэк на Swing");
    }
}

// Версия ABI моста: Kotlin сверяет её, чтобы старая DLL не отвечала новому контракту.
extern "C" JNIEXPORT jint JNICALL
Java_com_vibetoon_desktop_NativeFileDialogJni_abiVersion(JNIEnv* /*env*/, jobject /*thiz*/) {
    return 1;
}
