/* taf-input: input helper for Total Annihilation under wine on macOS.
 *  - Cmd+P -> Pause (Macs have no Pause key; wine sends Command as Alt)
 *  - Middle click and the side buttons (4/5) -> any key or combo (e.g. "pause", "s", "ctrl+b"); holding the
 *    button holds the key. "none" (or empty) leaves the button alone.
 *  - Side button + left/right click chords -> their own keys.
 * Only acts while a TotalA.exe window is in front. Settings live in taf-input.ini next to the exe and are
 * re-read when the file changes, so edits apply immediately.
 *
 *   taf-input.exe              run beside the game (exits once neither TotalA.exe nor gpgnet4ta.exe is running)
 *   taf-input.exe --settings   open the settings window: it also shows the mice Windows (wine) sees and a live
 *                              test of which buttons actually arrive (press each one over the window)
 *   taf-input.exe --log        also log every key/button event to taf-input.log
 *
 * Build: i686-w64-mingw32-gcc -O2 -Wall -mwindows -static -o taf-input.exe taf-input.c -lcomctl32
 */
#include <windows.h>
#include <tlhelp32.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <ctype.h>

/* B_X1L..B_X2R are chords: hold a side button and left/right click. When a side button has any chord set,
 * its own key becomes a tap (sent on release, only if no chord was used while it was held). */
enum { B_MIDDLE, B_X1, B_X2, B_X1L, B_X1R, B_X2L, B_X2R, B_COUNT };
static const char *btn_key[B_COUNT]   = { "middle", "x1", "x2", "x1_left", "x1_right", "x2_left", "x2_right" };
static const char *btn_label[B_COUNT] = { "Middle click (wheel press)", "Back side button (4)", "Forward side button (5)",
                                          "Back (4) + left click", "Back (4) + right click",
                                          "Forward (5) + left click", "Forward (5) + right click" };
static BOOL side_held[2], chord_used[2];
static int chord_active[2] = { -1, -1 };   /* [0] left click, [1] right click: chord being held, or -1 */

typedef struct { WORD vk[4]; int n; } combo_t;   /* modifiers first, main key last */

static char ini_path[MAX_PATH];
static combo_t map[B_COUNT];
static BOOL cmdp_enabled = TRUE;
static BOOL native_mouse;   /* [native] enabled=1: the Mac's own remapper (taf-mousemap) maps the buttons, not us */
static FILETIME ini_time;
static HHOOK kb_hook, mouse_hook;
static FILE *logf;
static BOOL mod_down[256], p_swallowed;
static BOOL btn_active[B_COUNT];

/* Auto-repeat like a real held key: the main (non-modifier) key of a held combo repeats its key-down
 * after 250 ms, then every 33 ms, until the button is released. */
static UINT_PTR poll_timer, repeat_timer;
static WORD repeat_vk;
static BOOL repeat_started;
static BOOL is_modifier(WORD vk) { return vk == VK_SHIFT || vk == VK_CONTROL || vk == VK_MENU || vk == VK_LWIN; }
static void start_repeat(const combo_t *c)
{
    WORD vk = c->n ? c->vk[c->n - 1] : 0;
    if (!vk || is_modifier(vk)) return;
    repeat_vk = vk; repeat_started = FALSE;
    if (repeat_timer) KillTimer(NULL, repeat_timer);
    repeat_timer = SetTimer(NULL, 0, 250, NULL);
}
static void stop_repeat(void)
{
    if (repeat_timer) KillTimer(NULL, repeat_timer);
    repeat_timer = 0; repeat_vk = 0;
}

/* ---------- key names ---------- */
static const struct { const char *name; WORD vk; } names[] = {
    {"pause",VK_PAUSE},{"escape",VK_ESCAPE},{"esc",VK_ESCAPE},{"enter",VK_RETURN},{"return",VK_RETURN},
    {"space",VK_SPACE},{"tab",VK_TAB},{"backspace",VK_BACK},{"delete",VK_DELETE},{"insert",VK_INSERT},
    {"home",VK_HOME},{"end",VK_END},{"pageup",VK_PRIOR},{"pagedown",VK_NEXT},
    {"up",VK_UP},{"down",VK_DOWN},{"left",VK_LEFT},{"right",VK_RIGHT},
    {"shift",VK_SHIFT},{"ctrl",VK_CONTROL},{"control",VK_CONTROL},{"alt",VK_MENU},{"win",VK_LWIN},
    {"plus",VK_ADD},{"minus",VK_SUBTRACT},{"numplus",VK_ADD},{"numminus",VK_SUBTRACT},
    {"f1",VK_F1},{"f2",VK_F2},{"f3",VK_F3},{"f4",VK_F4},{"f5",VK_F5},{"f6",VK_F6},
    {"f7",VK_F7},{"f8",VK_F8},{"f9",VK_F9},{"f10",VK_F10},{"f11",VK_F11},{"f12",VK_F12},
};

static WORD name_to_vk(const char *s)
{
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++)
        if (!_stricmp(s, names[i].name)) return names[i].vk;
    if (strlen(s) == 1) {
        char c = (char)toupper((unsigned char)s[0]);
        if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) return (WORD)c;
        SHORT v = VkKeyScanA(s[0]);
        if (v != -1) return (WORD)(v & 0xff);
    }
    return 0;
}

/* "ctrl+shift+b" -> combo; returns FALSE if any part is unknown. Empty or "none" -> n = 0. */
static BOOL parse_combo(const char *text, combo_t *c)
{
    char buf[128], *tok, *ctx;
    c->n = 0;
    while (*text == ' ') text++;
    if (!*text || !_stricmp(text, "none")) return TRUE;
    lstrcpynA(buf, text, sizeof(buf));
    for (tok = strtok_r(buf, "+", &ctx); tok; tok = strtok_r(NULL, "+", &ctx)) {
        while (*tok == ' ') tok++;
        char *e = tok + strlen(tok);
        while (e > tok && e[-1] == ' ') *--e = 0;
        if (!*tok) { if (c->n < 4) c->vk[c->n++] = VK_ADD; continue; }   /* "ctrl++" -> ctrl+plus */
        WORD vk = name_to_vk(tok);
        if (!vk || c->n >= 4) { c->n = 0; return FALSE; }
        c->vk[c->n++] = vk;
    }
    return TRUE;
}

/* ---------- settings file ---------- */
static void load_settings(void)
{
    char v[128];
    for (int b = 0; b < B_COUNT; b++) {
        GetPrivateProfileStringA("mouse", btn_key[b], "none", v, sizeof(v), ini_path);
        if (!parse_combo(v, &map[b])) map[b].n = 0;
    }
    cmdp_enabled = GetPrivateProfileIntA("keys", "cmd_p_pause", 1, ini_path) != 0;
    native_mouse = GetPrivateProfileIntA("native", "enabled", 0, ini_path) != 0;
    if (logf) { fprintf(logf, "settings loaded: cmd_p_pause=%d\n", cmdp_enabled); fflush(logf); }
}

static BOOL ini_changed(void)
{
    WIN32_FILE_ATTRIBUTE_DATA a;
    if (!GetFileAttributesExA(ini_path, GetFileExInfoStandard, &a)) return FALSE;
    if (CompareFileTime(&a.ftLastWriteTime, &ini_time) == 0) return FALSE;
    ini_time = a.ftLastWriteTime;
    return TRUE;
}

/* ---------- input ---------- */
static void key(WORD vk, BOOL up)
{
    INPUT in = { 0 };
    in.type = INPUT_KEYBOARD;
    in.ki.wVk = vk;
    in.ki.wScan = (WORD)MapVirtualKeyA(vk, MAPVK_VK_TO_VSC);
    in.ki.dwFlags = up ? KEYEVENTF_KEYUP : 0;
    switch (vk) {
    case VK_LWIN: case VK_RWIN: case VK_RMENU: case VK_RCONTROL: case VK_INSERT: case VK_DELETE: case VK_HOME:
    case VK_END: case VK_PRIOR: case VK_NEXT: case VK_UP: case VK_DOWN: case VK_LEFT: case VK_RIGHT:
        in.ki.dwFlags |= KEYEVENTF_EXTENDEDKEY;
    }
    SendInput(1, &in, sizeof(in));
}

static BOOL totala_in_front(void)
{
    static DWORD last_pid; static BOOL last_result;
    HWND w = GetForegroundWindow();
    DWORD pid = 0;
    if (!w) return FALSE;
    GetWindowThreadProcessId(w, &pid);
    if (pid == last_pid) return last_result;
    last_pid = pid; last_result = FALSE;
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    PROCESSENTRY32 pe = { sizeof(pe) };
    if (snap == INVALID_HANDLE_VALUE) return FALSE;
    for (BOOL ok = Process32First(snap, &pe); ok; ok = Process32Next(snap, &pe))
        if (pe.th32ProcessID == pid) { last_result = !_stricmp(pe.szExeFile, "TotalA.exe"); break; }
    CloseHandle(snap);
    return last_result;
}

static LRESULT CALLBACK kb_proc(int code, WPARAM wp, LPARAM lp)
{
    if (code == HC_ACTION) {
        KBDLLHOOKSTRUCT *k = (KBDLLHOOKSTRUCT *)lp;
        BOOL up = (wp == WM_KEYUP || wp == WM_SYSKEYUP);
        BOOL injected = (k->flags & LLKHF_INJECTED) != 0;
        if (logf) { fprintf(logf, "key vk=0x%02lx %s%s\n", k->vkCode, up ? "up" : "down", injected ? " (injected)" : ""); fflush(logf); }
        if (!injected) {
            switch (k->vkCode) {
            case VK_LWIN: case VK_RWIN: case VK_LMENU: case VK_RMENU: case VK_MENU:
                mod_down[k->vkCode] = !up;
            }
            if (k->vkCode == 'P' && cmdp_enabled) {
                static const int mods[] = { VK_LMENU, VK_RMENU, VK_MENU, VK_LWIN, VK_RWIN };
                int m = 0;
                for (int i = 0; i < 5 && !m; i++) if (mod_down[mods[i]]) m = mods[i];
                if (!up && m && totala_in_front()) {
                    key((WORD)m, TRUE);       /* let go of Cmd so the game sees plain Pause */
                    key(VK_PAUSE, FALSE);
                    key(VK_PAUSE, TRUE);
                    key((WORD)m, FALSE);
                    p_swallowed = TRUE;
                    return 1;
                }
                if (up && p_swallowed) { p_swallowed = FALSE; return 1; }
            }
        }
    }
    return CallNextHookEx(kb_hook, code, wp, lp);
}

static LRESULT CALLBACK mouse_proc(int code, WPARAM wp, LPARAM lp)
{
    if (code == HC_ACTION) {
        MSLLHOOKSTRUCT *m = (MSLLHOOKSTRUCT *)lp;
        int b = -1; BOOL down = FALSE;
        switch (wp) {
        case WM_MBUTTONDOWN: b = B_MIDDLE; down = TRUE; break;
        case WM_MBUTTONUP:   b = B_MIDDLE; break;
        case WM_XBUTTONDOWN: b = HIWORD(m->mouseData) == XBUTTON1 ? B_X1 : B_X2; down = TRUE; break;
        case WM_XBUTTONUP:   b = HIWORD(m->mouseData) == XBUTTON1 ? B_X1 : B_X2; break;
        }
        int click = -1;   /* 0 left, 1 right */
        switch (wp) {
        case WM_LBUTTONDOWN: click = 0; down = TRUE; break;
        case WM_LBUTTONUP:   click = 0; break;
        case WM_RBUTTONDOWN: click = 1; down = TRUE; break;
        case WM_RBUTTONUP:   click = 1; break;
        }
        BOOL injected = (m->flags & LLMHF_INJECTED) != 0;
        if (b >= 0 && logf) { fprintf(logf, "mouse %s %s%s\n", btn_key[b], down ? "down" : "up", injected ? " (injected)" : ""); fflush(logf); }
        if (native_mouse) return CallNextHookEx(mouse_hook, code, wp, lp);

        /* left/right click while a side button is held -> chord key */
        if (click >= 0 && !injected) {
            if (down) {
                for (int s = 0; s < 2; s++) {
                    int c = B_X1L + s * 2 + click;
                    if (side_held[s] && map[c].n) {
                        for (int i = 0; i < map[c].n; i++) key(map[c].vk[i], FALSE);
                        chord_active[click] = c;
                        start_repeat(&map[c]);
                        chord_used[s] = TRUE;
                        if (logf) { fprintf(logf, "-> chord %s\n", btn_key[c]); fflush(logf); }
                        return 1;
                    }
                }
            } else if (chord_active[click] >= 0) {
                int c = chord_active[click];
                stop_repeat();
                for (int i = map[c].n - 1; i >= 0; i--) key(map[c].vk[i], TRUE);
                chord_active[click] = -1;
                return 1;
            }
        }

        /* side button with chords set: swallow it, track it, its own key becomes a tap on release */
        if ((b == B_X1 || b == B_X2) && !injected) {
            int s = b - B_X1;
            BOOL has_chords = map[B_X1L + s * 2].n || map[B_X1L + s * 2 + 1].n;
            if (down && has_chords && totala_in_front()) {
                side_held[s] = TRUE; chord_used[s] = FALSE;
                return 1;
            }
            if (!down && side_held[s]) {
                side_held[s] = FALSE;
                if (!chord_used[s] && map[b].n) {
                    for (int i = 0; i < map[b].n; i++) key(map[b].vk[i], FALSE);
                    for (int i = map[b].n - 1; i >= 0; i--) key(map[b].vk[i], TRUE);
                }
                return 1;
            }
        }

        if (b >= 0 && !injected) {
            if (down && map[b].n && totala_in_front()) {
                for (int i = 0; i < map[b].n; i++) key(map[b].vk[i], FALSE);
                btn_active[b] = TRUE;
                start_repeat(&map[b]);
                return 1;
            }
            if (!down && btn_active[b]) {
                stop_repeat();
                for (int i = map[b].n - 1; i >= 0; i--) key(map[b].vk[i], TRUE);
                btn_active[b] = FALSE;
                return 1;
            }
        }
    }
    return CallNextHookEx(mouse_hook, code, wp, lp);
}

static BOOL game_running(void)
{
    BOOL found = FALSE;
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    PROCESSENTRY32 pe = { sizeof(pe) };
    if (snap == INVALID_HANDLE_VALUE) return FALSE;
    for (BOOL ok = Process32First(snap, &pe); ok; ok = Process32Next(snap, &pe))
        if (!_stricmp(pe.szExeFile, "TotalA.exe") || !_stricmp(pe.szExeFile, "gpgnet4ta.exe")) { found = TRUE; break; }
    CloseHandle(snap);
    return found;
}

static int run_helper(HINSTANCE inst)
{
    HANDLE mutex = CreateMutexA(NULL, TRUE, "taf-input");
    if (GetLastError() == ERROR_ALREADY_EXISTS) return 0;
    ini_changed();
    load_settings();
    kb_hook = SetWindowsHookExA(WH_KEYBOARD_LL, kb_proc, inst, 0);
    mouse_hook = SetWindowsHookExA(WH_MOUSE_LL, mouse_proc, inst, 0);
    if (!kb_hook || !mouse_hook) return 1;

    poll_timer = SetTimer(NULL, 0, 2000, NULL);
    DWORD start = GetTickCount();
    MSG msg;
    while (GetMessageA(&msg, NULL, 0, 0) > 0) {
        if (msg.message == WM_TIMER && repeat_timer && msg.wParam == repeat_timer) {
            if (repeat_vk) key(repeat_vk, FALSE);
            if (!repeat_started) { repeat_started = TRUE; KillTimer(NULL, repeat_timer); repeat_timer = SetTimer(NULL, 0, 33, NULL); }
            continue;
        }
        if (msg.message == WM_TIMER && msg.wParam == poll_timer) {
            if (ini_changed()) load_settings();
            if (!game_running() && GetTickCount() - start > 60000) break;
            continue;
        }
        DispatchMessageA(&msg);
    }
    UnhookWindowsHookEx(kb_hook);
    UnhookWindowsHookEx(mouse_hook);
    if (logf) fclose(logf);
    ReleaseMutex(mutex);
    return 0;
}

/* ---------- mouse detection and button test (settings window) ---------- */
/* What reaches wine is what the helper can map: a button that never shows up here is taken by macOS (e.g. Mission
 * Control) or by mouse software (Logi Options+, ...) before wine sees it, or the mouse has no such button. */
enum { T_LEFT, T_RIGHT, T_MIDDLE, T_X1, T_X2, T_COUNT };
static const char *test_name[T_COUNT] = { "Left", "Right", "Middle", "Back (4)", "Forward (5)" };
static BOOL test_seen[T_COUNT];
static HWND mouse_info, test_line, test_hint;
static HHOOK test_hook;

static void update_test(void)
{
    char s[256]; int n = 0;
    for (int i = 0; i < T_COUNT; i++)
        n += snprintf(s + n, sizeof(s) - n, "%s: %s    ", test_name[i], test_seen[i] ? "OK" : "-");
    SetWindowTextA(test_line, s);
    if (test_seen[T_LEFT] && test_seen[T_RIGHT] && (!test_seen[T_MIDDLE] || !test_seen[T_X1] || !test_seen[T_X2]))
        SetWindowTextA(test_hint, "A button still at \"-\" after pressing it doesn't reach the game: the mouse lacks it, "
                                  "or macOS / mouse software (Logi Options+, Mission Control, ...) uses it.");
    else if (test_seen[T_MIDDLE] && test_seen[T_X1] && test_seen[T_X2])
        SetWindowTextA(test_hint, "All buttons reach the game. Map them below.");
}

static void test_mark(int t, const char *via)
{
    if (t < 0 || t >= T_COUNT) return;
    if (logf) { fprintf(logf, "test: %s button seen (%s)\n", test_name[t], via); fflush(logf); }
    if (test_seen[t]) return;
    test_seen[t] = TRUE;
    update_test();
}

static LRESULT CALLBACK test_mouse_proc(int code, WPARAM wp, LPARAM lp)
{
    if (code == HC_ACTION) {
        const MSLLHOOKSTRUCT *m = (const MSLLHOOKSTRUCT *)lp;
        switch (wp) {
        case WM_LBUTTONDOWN: test_mark(T_LEFT, "hook"); break;
        case WM_RBUTTONDOWN: test_mark(T_RIGHT, "hook"); break;
        case WM_MBUTTONDOWN: test_mark(T_MIDDLE, "hook"); break;
        case WM_XBUTTONDOWN: test_mark(HIWORD(m->mouseData) == XBUTTON1 ? T_X1 : T_X2, "hook"); break;
        }
    }
    return CallNextHookEx(test_hook, code, wp, lp);
}

static void test_raw_input(HRAWINPUT h)
{
    RAWINPUT ri; UINT size = sizeof(ri);
    if (GetRawInputData(h, RID_INPUT, &ri, &size, sizeof(RAWINPUTHEADER)) == (UINT)-1 || ri.header.dwType != RIM_TYPEMOUSE) return;
    USHORT f = ri.data.mouse.usButtonFlags;
    if (f & RI_MOUSE_LEFT_BUTTON_DOWN)   test_mark(T_LEFT, "raw input");
    if (f & RI_MOUSE_RIGHT_BUTTON_DOWN)  test_mark(T_RIGHT, "raw input");
    if (f & RI_MOUSE_MIDDLE_BUTTON_DOWN) test_mark(T_MIDDLE, "raw input");
    if (f & RI_MOUSE_BUTTON_4_DOWN)      test_mark(T_X1, "raw input");
    if (f & RI_MOUSE_BUTTON_5_DOWN)      test_mark(T_X2, "raw input");
}

/* The mice macOS sees (mice.txt next to the exe, written by list-mice.sh from the launcher and the client's
 * "Mouse buttons..." button: wine itself only has its own virtual mouse), and what wine reports. */
static void detect_mice(char *out, size_t size)
{
    char path[MAX_PATH], line[256];
    int n = 0, mac = 0;
    lstrcpyA(path, ini_path);
    lstrcpyA(strrchr(path, '\\') + 1, "mice.txt");
    FILE *f = fopen(path, "r");
    if (f) {
        while (fgets(line, sizeof(line), f) && n < (int)size - 1) {
            line[strcspn(line, "\r\n")] = 0;
            if (!*line) continue;
            n += snprintf(out + n, size - n, "%s%s", mac ? "; " : "Mouse (macOS): ", line);
            mac++;
        }
        fclose(f);
    }
    if (!mac) n += snprintf(out + n, size - n, "Mouse (macOS): unknown (no mice.txt)");
    if (logf) { fprintf(logf, "detect: %s\n", out); fflush(logf); }

    UINT count = 0, mice = 0, most = 0;
    if (GetRawInputDeviceList(NULL, &count, sizeof(RAWINPUTDEVICELIST)) == 0 && count) {
        RAWINPUTDEVICELIST *list = calloc(count, sizeof(*list));
        if (list && GetRawInputDeviceList(list, &count, sizeof(RAWINPUTDEVICELIST)) != (UINT)-1) {
            for (UINT i = 0; i < count; i++) {
                if (list[i].dwType != RIM_TYPEMOUSE) continue;
                RID_DEVICE_INFO info = { sizeof(info) }; UINT isz = sizeof(info);
                GetRawInputDeviceInfoA(list[i].hDevice, RIDI_DEVICEINFO, &info, &isz);
                if (info.mouse.dwNumberOfButtons > most) most = info.mouse.dwNumberOfButtons;
                mice++;
            }
        }
        free(list);
    }
    if (n < (int)size - 1)
        n += snprintf(out + n, size - n, "\nWine passes on up to %d buttons (%u mouse device%s).",
                      most ? (int)most : GetSystemMetrics(SM_CMOUSEBUTTONS), mice, mice == 1 ? "" : "s");
    if (logf) { fprintf(logf, "detect: wine mice=%u buttons=%u sm=%d\n", mice, most, GetSystemMetrics(SM_CMOUSEBUTTONS)); fflush(logf); }
}

/* ---------- settings window ---------- */
#define ID_COMBO   100
#define ID_CMDP    200
#define ID_SAVE    IDOK
#define ID_CANCEL  IDCANCEL
static HWND combos[B_COUNT], cmdp_box, status;

static const char *choices[] = {
    "none", "pause", "escape", "enter", "space", "tab", "shift", "ctrl", "alt",
    "a","b","c","d","e","f","g","h","i","j","k","l","m","n","o","p","q","r","s","t","u","v","w","x","y","z",
    "0","1","2","3","4","5","6","7","8","9",
    "f1","f2","f3","f4","f5","f6","f7","f8","f9","f10","f11","f12",
    "home","end","pageup","pagedown","insert","delete","plus","minus",
    "shift+x", "ctrl+b", "ctrl+c", "ctrl+1","ctrl+2","ctrl+3","ctrl+4","ctrl+5","alt+1","alt+2","alt+3","alt+4","alt+5",
};

static BOOL save_settings(HWND wnd)
{
    char v[128];
    for (int b = 0; b < B_COUNT; b++) {
        combo_t c;
        GetWindowTextA(combos[b], v, sizeof(v));
        if (!parse_combo(v, &c)) {
            char msg[200];
            snprintf(msg, sizeof(msg), "\"%s\" isn't a key I know for %s.\nUse names like s, pause, space, f5, ctrl+b.", v, btn_label[b]);
            MessageBoxA(wnd, msg, "TA Mouse Buttons", MB_OK | MB_ICONWARNING);
            SetFocus(combos[b]);
            return FALSE;
        }
        WritePrivateProfileStringA("mouse", btn_key[b], c.n ? v : "none", ini_path);
    }
    WritePrivateProfileStringA("keys", "cmd_p_pause",
        SendMessageA(cmdp_box, BM_GETCHECK, 0, 0) == BST_CHECKED ? "1" : "0", ini_path);
    WritePrivateProfileStringA(NULL, NULL, NULL, ini_path);   /* flush */
    return TRUE;
}

static LRESULT CALLBACK wnd_proc(HWND w, UINT msg, WPARAM wp, LPARAM lp)
{
    switch (msg) {
    case WM_COMMAND:
        if (LOWORD(wp) == ID_SAVE) {
            if (save_settings(w)) { SetWindowTextA(status, "Saved. Takes effect right away (or at the next game)."); }
            return 0;
        }
        if (LOWORD(wp) == ID_CANCEL) { DestroyWindow(w); return 0; }
        break;
    case WM_INPUT: test_raw_input((HRAWINPUT)lp); break;
    case WM_CLOSE: DestroyWindow(w); return 0;
    case WM_DESTROY: if (test_hook) UnhookWindowsHookEx(test_hook); PostQuitMessage(0); return 0;
    }
    return DefWindowProcA(w, msg, wp, lp);
}

static int run_settings(HINSTANCE inst)
{
    WNDCLASSA wc = { 0 };
    wc.lpfnWndProc = wnd_proc; wc.hInstance = inst; wc.lpszClassName = "TafInputSettings";
    wc.hbrBackground = (HBRUSH)(COLOR_BTNFACE + 1); wc.hCursor = LoadCursor(NULL, IDC_ARROW);
    RegisterClassA(&wc);
    HFONT font = (HFONT)GetStockObject(DEFAULT_GUI_FONT);
#define DY 106   /* room for the mouse detection and button test at the top */
    RECT r = { 0, 0, 440, 384 + DY };
    AdjustWindowRect(&r, WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU, FALSE);
    HWND w = CreateWindowA("TafInputSettings", "TA Mouse Buttons", WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU,
                           CW_USEDEFAULT, CW_USEDEFAULT, r.right - r.left, r.bottom - r.top, NULL, NULL, inst, NULL);
#define CTL(cls, text, style, x, y, cx, cy, id) \
    SendMessageA(CreateWindowA(cls, text, WS_CHILD | WS_VISIBLE | (style), x, y, cx, cy, w, (HMENU)(INT_PTR)(id), inst, NULL), WM_SETFONT, (WPARAM)font, TRUE)

    CTL("STATIC", "Pick or type the key each button sends in Total Annihilation.\n"
                  "Combos work too, e.g. ctrl+b. \"none\" = normal button.", 0, 16, 12, 410, 32, -1);
    char info[512];
    detect_mice(info, sizeof(info));
    mouse_info = CreateWindowA("STATIC", info, WS_CHILD | WS_VISIBLE, 16, 48, 410, 44, w, NULL, inst, NULL);
    SendMessageA(mouse_info, WM_SETFONT, (WPARAM)font, TRUE);
    CTL("STATIC", "Button test: press each mouse button over this window.", 0, 16, 96, 410, 14, -1);
    test_line = CreateWindowA("STATIC", "", WS_CHILD | WS_VISIBLE, 16, 112, 410, 14, w, NULL, inst, NULL);
    SendMessageA(test_line, WM_SETFONT, (WPARAM)font, TRUE);
    test_hint = CreateWindowA("STATIC", "", WS_CHILD | WS_VISIBLE, 16, 128, 410, 28, w, NULL, inst, NULL);
    SendMessageA(test_hint, WM_SETFONT, (WPARAM)font, TRUE);
    update_test();
    CTL("STATIC", "Hold a side button and click:", 0, 16, 156 + DY, 410, 16, -1);
    char v[128];
    for (int b = 0; b < B_COUNT; b++) {
        int y = 58 + DY + b * 32 + (b >= B_X1L ? 22 : 0);
        CTL("STATIC", btn_label[b], 0, 16, y + 4, 180, 20, -1);
        combos[b] = CreateWindowA("COMBOBOX", "", WS_CHILD | WS_VISIBLE | WS_TABSTOP | WS_VSCROLL | CBS_DROPDOWN | CBS_AUTOHSCROLL,
                                  200, y, 220, 300, w, (HMENU)(INT_PTR)(ID_COMBO + b), inst, NULL);
        SendMessageA(combos[b], WM_SETFONT, (WPARAM)font, TRUE);
        for (size_t i = 0; i < sizeof(choices) / sizeof(choices[0]); i++) SendMessageA(combos[b], CB_ADDSTRING, 0, (LPARAM)choices[i]);
        GetPrivateProfileStringA("mouse", btn_key[b], "none", v, sizeof(v), ini_path);
        SetWindowTextA(combos[b], v);
    }
    cmdp_box = CreateWindowA("BUTTON", "Cmd+P = Pause", WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX,
                             16, 308 + DY, 200, 22, w, (HMENU)ID_CMDP, inst, NULL);
    SendMessageA(cmdp_box, WM_SETFONT, (WPARAM)font, TRUE);
    SendMessageA(cmdp_box, BM_SETCHECK, GetPrivateProfileIntA("keys", "cmd_p_pause", 1, ini_path) ? BST_CHECKED : BST_UNCHECKED, 0);
    status = CreateWindowA("STATIC", "", WS_CHILD | WS_VISIBLE, 16, 350 + DY, 230, 20, w, NULL, inst, NULL);
    SendMessageA(status, WM_SETFONT, (WPARAM)font, TRUE);
    CTL("BUTTON", "Save", WS_TABSTOP | BS_DEFPUSHBUTTON, 256, 344 + DY, 80, 28, ID_SAVE);
    CTL("BUTTON", "Close", WS_TABSTOP, 344, 344 + DY, 80, 28, ID_CANCEL);
#undef CTL
#undef DY
    /* the button test: low-level hook (what the helper itself uses) and raw input (straight from the device) */
    test_hook = SetWindowsHookExA(WH_MOUSE_LL, test_mouse_proc, inst, 0);
    RAWINPUTDEVICE rid = { 0x01, 0x02, RIDEV_INPUTSINK, w };   /* generic desktop / mouse */
    RegisterRawInputDevices(&rid, 1, sizeof(rid));
    ShowWindow(w, SW_SHOW);
    SetForegroundWindow(w);
    MSG msg;
    while (GetMessageA(&msg, NULL, 0, 0) > 0) {
        if (!IsDialogMessageA(w, &msg)) { TranslateMessage(&msg); DispatchMessageA(&msg); }
    }
    return 0;
}

int WINAPI WinMain(HINSTANCE inst, HINSTANCE prev, LPSTR cmd, int show)
{
    char *slash;
    GetModuleFileNameA(NULL, ini_path, sizeof(ini_path));
    if ((slash = strrchr(ini_path, '\\'))) slash[1] = 0;
    lstrcatA(ini_path, "taf-input.ini");
    if (strstr(cmd, "--log")) {
        char logp[MAX_PATH];
        lstrcpyA(logp, ini_path);
        lstrcpyA(strrchr(logp, '\\') + 1, "taf-input.log");
        logf = fopen(logp, "a");
    }
    if (strstr(cmd, "--settings")) return run_settings(inst);
    return run_helper(inst);
}
