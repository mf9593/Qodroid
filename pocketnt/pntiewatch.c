#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdio.h>

static BOOL CALLBACK find_ie(HWND h, LPARAM lp) {
    if (!IsWindowVisible(h) || IsIconic(h) || IsHungAppWindow(h)) return TRUE;
    LONG_PTR st = GetWindowLongPtrW(h, GWL_STYLE);
    LONG_PTR ex = GetWindowLongPtrW(h, GWL_EXSTYLE);
    if (st & WS_DISABLED) return TRUE;
    if (ex & WS_EX_TOOLWINDOW) return TRUE;
    WCHAR cls[128] = {0};
    GetClassNameW(h, cls, 127);
    if (wcscmp(cls, L"Alternate Modal Top Most") == 0) {
        *(HWND*)lp = h;
        return FALSE;
    }
    return TRUE;
}

static int usable(HWND h) {
    if (!h || !IsWindow(h) || !IsWindowVisible(h) || IsIconic(h)) return 0;
    LONG_PTR st = GetWindowLongPtrW(h, GWL_STYLE);
    if (st & WS_DISABLED) return 0;
    return 1;
}

int WINAPI WinMain(HINSTANCE inst, HINSTANCE prev, LPSTR cmd, int show) {
    (void)inst; (void)prev; (void)cmd; (void)show;
    HANDLE once = CreateMutexW(NULL, TRUE, L"Local\\QodroidEdgeIeWatch");
    if (!once || GetLastError() == ERROR_ALREADY_EXISTS) return 0;
    for (;;) {
        HWND fg = GetForegroundWindow();
        if (!usable(fg)) {
            HWND target = NULL;
            EnumWindows(find_ie, (LPARAM)&target);
            if (target && usable(target)) {
                ShowWindow(target, SW_SHOW);
                SetWindowPos(target, HWND_TOP, 0, 0, 0, 0, SWP_NOMOVE | SWP_NOSIZE);
                SetForegroundWindow(target);
                Sleep(150);
                if (GetForegroundWindow() != target) SetForegroundWindow(target);
            }
        }
        Sleep(500);
    }
    return 0;
}
