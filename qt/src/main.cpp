// SPDX-FileCopyrightText: 2026 hochykvasik and Margo
// SPDX-License-Identifier: GPL-3.0-or-later
#include "MainWindow.h"

#include <QApplication>
#include <QByteArray>
#include <QCoreApplication>
#include <QDebug>
#include <QDir>
#include <QFile>
#include <QIcon>
#include <QLibraryInfo>
#include <QLocale>
#include <QStandardPaths>
#include <QTimer>

#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <exception>
#include <filesystem>
#include <fstream>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <ctime>
#include <vector>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#endif

namespace {
std::mutex g_logMutex;
std::ofstream g_logFile;
std::filesystem::path g_logPath;
FILE* g_consoleOut = stdout;
FILE* g_consoleErr = stderr;

const char* messageTypeName(QtMsgType type) {
    switch (type) {
    case QtDebugMsg: return "DEBUG";
    case QtInfoMsg: return "INFO";
    case QtWarningMsg: return "WARNING";
    case QtCriticalMsg: return "CRITICAL";
    case QtFatalMsg: return "FATAL";
    }
    return "UNKNOWN";
}

QByteArray timestamp() {
    const auto now = std::chrono::system_clock::now();
    const auto millis = std::chrono::duration_cast<std::chrono::milliseconds>(now.time_since_epoch()).count() % 1000;
    const std::time_t seconds = std::chrono::system_clock::to_time_t(now);
    std::tm local{};
#ifdef _WIN32
    localtime_s(&local, &seconds);
#else
    localtime_r(&seconds, &local);
#endif
    char text[32]{};
    std::strftime(text, sizeof(text), "%Y-%m-%d %H:%M:%S", &local);
    QByteArray result(text);
    result += '.';
    result += QByteArray::number(millis).rightJustified(3, '0');
    return result;
}

void writeLogLine(QByteArray line, bool errorStream = false) noexcept {
    try {
        if (!line.endsWith('\n')) line.append('\n');
        std::lock_guard<std::mutex> lock(g_logMutex);
        FILE* console = errorStream ? g_consoleErr : g_consoleOut;
        if (console) {
            (void)std::fwrite(line.constData(), 1, static_cast<size_t>(line.size()), console);
            (void)std::fflush(console);
        }
        if (g_logFile.is_open()) {
            g_logFile.write(line.constData(), static_cast<std::streamsize>(line.size()));
            g_logFile.flush();
        }
#ifdef _WIN32
        if (!line.isEmpty()) {
            const QString wide = QString::fromUtf8(line.constData(), line.size());
            OutputDebugStringW(reinterpret_cast<const wchar_t*>(wide.utf16()));
        }
#endif
    } catch (...) {
        // The crash logger must never throw while handling another failure.
    }
}

void qtMessageHandler(QtMsgType type, const QMessageLogContext& context, const QString& message) {
    QByteArray line = timestamp();
    line += " [";
    line += messageTypeName(type);
    line += "] ";
    if (context.category && *context.category) {
        line += '[';
        line += context.category;
        line += "] ";
    }
    line += message.toUtf8();
    if (context.file && *context.file) {
        line += " (";
        line += context.file;
        line += ':';
        line += QByteArray::number(context.line);
        line += ')';
    }
    const bool isError = type == QtWarningMsg || type == QtCriticalMsg || type == QtFatalMsg;
    writeLogLine(line, isError);
#ifdef _WIN32
    if (type == QtFatalMsg) Sleep(1800); // Keep the allocated console visible long enough to read qFatal.
#endif
}

std::filesystem::path pathFromQString(const QString& value) {
#ifdef _WIN32
    return std::filesystem::path(value.toStdWString());
#else
    const QByteArray utf8 = value.toUtf8();
    return std::filesystem::u8path(utf8.constData());
#endif
}

QString pathToQString(const std::filesystem::path& value) {
#ifdef _WIN32
    return QString::fromStdWString(value.wstring());
#else
    return QString::fromStdString(value.string());
#endif
}

bool openLogFile(const std::filesystem::path& path) {
    std::error_code error;
    const auto parent = path.parent_path();
    if (!parent.empty()) std::filesystem::create_directories(parent, error);
    if (error) return false;
    std::ofstream candidate(path, std::ios::out | std::ios::app | std::ios::binary);
    if (!candidate.is_open()) return false;
    std::lock_guard<std::mutex> lock(g_logMutex);
    g_logFile = std::move(candidate);
    g_logPath = path;
    return true;
}

std::filesystem::path executableDirectory(int argc, char** argv) {
#ifdef _WIN32
    std::vector<wchar_t> buffer(32768);
    const DWORD length = GetModuleFileNameW(nullptr, buffer.data(), static_cast<DWORD>(buffer.size()));
    if (length > 0 && length < buffer.size()) return std::filesystem::path(std::wstring(buffer.data(), length)).parent_path();
#endif
    if (argc > 0 && argv && argv[0]) {
        std::error_code error;
        const auto executable = std::filesystem::absolute(std::filesystem::u8path(argv[0]), error);
        if (!error && !executable.parent_path().empty()) return executable.parent_path();
    }
    return std::filesystem::current_path();
}

void initializeConsole() {
#ifdef _WIN32
    // A GUI-subsystem process may have invalid CRT stdout/stderr handles before a console exists.
    g_consoleOut = nullptr;
    g_consoleErr = nullptr;
    if (!AttachConsole(ATTACH_PARENT_PROCESS)) (void)AllocConsole();
    if (!GetConsoleWindow()) return;
    (void)SetConsoleOutputCP(CP_UTF8);
    (void)SetConsoleCP(CP_UTF8);
    (void)SetConsoleTitleW(L"VibeToon Qt — startup log");
#if defined(_MSC_VER)
    FILE* stream = nullptr;
    if (freopen_s(&stream, "CONOUT$", "w", stdout) == 0 && stream) g_consoleOut = stream;
    stream = nullptr;
    if (freopen_s(&stream, "CONOUT$", "w", stderr) == 0 && stream) g_consoleErr = stream;
#else
    if (std::freopen("CONOUT$", "w", stdout)) g_consoleOut = stdout;
    if (std::freopen("CONOUT$", "w", stderr)) g_consoleErr = stderr;
#endif
    if (g_consoleOut) (void)std::setvbuf(g_consoleOut, nullptr, _IONBF, 0);
    if (g_consoleErr) (void)std::setvbuf(g_consoleErr, nullptr, _IONBF, 0);
#endif
}

void initializeDiagnostics(int argc, char** argv) {
    initializeConsole();
    qInstallMessageHandler(qtMessageHandler);
#ifdef _WIN32
    SetUnhandledExceptionFilter([](EXCEPTION_POINTERS* exception) -> LONG {
        const DWORD code = exception && exception->ExceptionRecord ? exception->ExceptionRecord->ExceptionCode : 0;
        void* address = exception && exception->ExceptionRecord ? exception->ExceptionRecord->ExceptionAddress : nullptr;
        QByteArray line = timestamp() + " [SEH] Unhandled Windows exception code=0x";
        line += QByteArray::number(code, 16).rightJustified(8, '0');
        line += " address=0x";
        line += QByteArray::number(reinterpret_cast<quintptr>(address), 16);
        writeLogLine(line, true);
        Sleep(2200);
        return EXCEPTION_EXECUTE_HANDLER;
    });
#endif
    std::set_terminate([] {
        QByteArray line = timestamp() + " [FATAL] Unhandled C++ exception";
        try {
            if (const std::exception_ptr current = std::current_exception()) {
                try { std::rethrow_exception(current); }
                catch (const std::exception& error) { line += ": "; line += error.what(); }
                catch (...) { line += ": non-std exception"; }
            }
        } catch (...) { }
        writeLogLine(line, true);
#ifdef _WIN32
        Sleep(2200);
#endif
        std::abort();
    });

    QCoreApplication::setOrganizationName(QStringLiteral("VibeToon"));
    QCoreApplication::setApplicationName(QStringLiteral("VibeToon"));
    bool opened = openLogFile(executableDirectory(argc, argv) / "vibetoon-qt.log");
    if (!opened) {
        const QString temp = QStandardPaths::writableLocation(QStandardPaths::TempLocation);
        if (!temp.isEmpty()) opened = openLogFile(pathFromQString(QDir(temp).filePath(QStringLiteral("VibeToon/vibetoon-qt.log"))));
    }
    if (!opened) {
        const QString appData = QStandardPaths::writableLocation(QStandardPaths::AppLocalDataLocation);
        if (!appData.isEmpty()) opened = openLogFile(pathFromQString(QDir(appData).filePath(QStringLiteral("vibetoon-qt.log"))));
    }
    qputenv("QT_DEBUG_PLUGINS", "1");
    if (opened) qInfo().noquote() << "Startup diagnostics initialized; log file:" << pathToQString(g_logPath);
    else qWarning() << "Could not open vibetoon-qt.log in executable, temp, or application-data directories; console/debug output remains enabled";
}

void pauseBeforeCrashExit() {
#ifdef _WIN32
    Sleep(2200);
#endif
}
} // namespace

int main(int argc, char** argv) {
    try {
        initializeDiagnostics(argc, argv);
        qInfo() << "Startup stage: main start";
        QLocale::setDefault(QLocale(QLocale::Russian, QLocale::Russia));
        qInfo() << "Startup stage: Qt initialization begins; plugin diagnostics enabled";
        QApplication app(argc, argv);
        QApplication::setApplicationName(QStringLiteral("VibeToon"));
        QApplication::setApplicationDisplayName(QStringLiteral("VibeToon"));
        QApplication::setOrganizationName(QStringLiteral("VibeToon"));
        const QIcon appIcon(QStringLiteral(":/icons/vibetoon_icon.png"));
        QApplication::setWindowIcon(appIcon);
        QFile studioTheme(QStringLiteral(":/themes/compose-studio.qss"));
        if (studioTheme.open(QIODevice::ReadOnly)) app.setStyleSheet(QString::fromUtf8(studioTheme.readAll()));
        else qWarning() << "Could not load embedded Compose Studio theme";
        qInfo() << "Compose icon loaded:" << !appIcon.isNull();
        qInfo() << "Startup stage: QApplication ready; Qt" << qVersion()
                << "plugin root" << QLibraryInfo::path(QLibraryInfo::PluginsPath)
                << "active plugin paths" << QCoreApplication::libraryPaths();

        qInfo() << "Startup stage: creating MainWindow";
        MainWindow window;
        const bool ciSmoke = qEnvironmentVariableIsSet("VIBETOON_CI_SMOKE");
        if (ciSmoke) {
            // Hosted Windows runners do not have an interactive desktop/window station.
            // Construct the real UI, exercise the event loop, but avoid retrying HWND creation.
            qInfo() << "Startup stage: MainWindow constructed; CI smoke mode skips native window show";
            QTimer::singleShot(1500, &app, &QCoreApplication::quit);
        } else {
            qInfo() << "Startup stage: MainWindow constructed; showing window";
            window.show();
            qInfo() << "Startup stage: show() returned; visible=" << window.isVisible()
                    << "geometry=" << window.geometry();
        }
        qInfo() << "Startup stage: entering app.exec()";
        const int result = app.exec();
        qInfo() << "Startup stage: app.exec() returned" << result;
        return result;
    } catch (const std::exception& error) {
        QByteArray line = "[FATAL] Unhandled exception in main: ";
        line += error.what();
        writeLogLine(line, true);
        pauseBeforeCrashExit();
        return 1;
    } catch (...) {
        writeLogLine("[FATAL] Unknown exception in main", true);
        pauseBeforeCrashExit();
        return 1;
    }
}
