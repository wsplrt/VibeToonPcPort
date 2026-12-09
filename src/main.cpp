// VibeToon — точка входа.
// Windows: GUI-подсистема, точка входа WinMain вызывает общий main().
#include "app/Application.hpp"

#if defined(_WIN32)
#include <windows.h>

int main(int argc, char** argv);

int WINAPI WinMain(HINSTANCE, HINSTANCE, LPSTR, int) {
    return main(__argc, __argv);
}
#endif

int main(int argc, char** argv) {
    vibetoon::app::Application application;
    return application.run(argc, argv);
}
