// taf-mousemap: native macOS mouse-button remapper for Total Annihilation under wine.
//
// Some mice or macOS set-ups never hand the middle or side buttons to wine, so the in-wine helper (taf-input.exe)
// can't see them. This small background app sits in front of everything with a Quartz event tap, and while a wine
// window (TA) is the frontmost app it turns those buttons into the keys set in taf-input.ini:
//
//   [mouse]  middle, x1 (back, button 4), x2 (forward, button 5), x1_left, x1_right, x2_left, x2_right
//            values like "ctrl+c", "shift+x", "tab", "f5", "none"
//   [native] enabled=1   (0: do nothing; the wine helper maps the buttons instead)
//
// The same file is read by taf-input.exe, which leaves the mouse alone when [native] enabled=1 (it keeps doing
// Cmd+P -> Pause). A "pause" mapping is sent as Cmd+P for that reason: macOS has no Pause key.
//
// It needs Accessibility permission (System Settings > Privacy & Security > Accessibility > TA Mouse Remap).
// It re-reads the ini when it changes, writes its state to mousemap.status next to it, and quits once the
// TA Forever client (bundle id com.taforever.client) is no longer running.
//
//   taf-mousemap [--ini PATH] [--parent-pid PID] [--log] [--keep]
//
// Build (universal): clang -O2 -fobjc-arc -arch arm64 -arch x86_64 -mmacosx-version-min=11.0 \
//                      -framework AppKit -framework ApplicationServices -o taf-mousemap taf-mousemap.m

#import <AppKit/AppKit.h>
#import <ApplicationServices/ApplicationServices.h>
#import <Carbon/Carbon.h>   // kVK_* key codes
#include <stdio.h>
#include <string.h>
#include <strings.h>
#include <sys/stat.h>
#include <errno.h>
#include <signal.h>

enum { B_MIDDLE, B_X1, B_X2, B_X1L, B_X1R, B_X2L, B_X2R, B_COUNT };
static const char *btn_key[B_COUNT] = { "middle", "x1", "x2", "x1_left", "x1_right", "x2_left", "x2_right" };

typedef struct { CGKeyCode code; CGEventFlags flags; BOOL set; } combo_t;

static combo_t map[B_COUNT];
static BOOL enabled;
static char ini_path[PATH_MAX], status_path[PATH_MAX];
static struct timespec ini_mtime;
static FILE *log_fp;
static CFMachPortRef tap;
static BOOL side_held[2], chord_used[2];
static int chord_active[2] = { -1, -1 };   // [0] left, [1] right click: chord being held, or -1
static int held_button = -1;                // B_MIDDLE/B_X1/B_X2 whose key is held down, or -1
static char last_event[64] = "none";

static void logmsg(const char *fmt, ...)
{
    if (!log_fp) return;
    va_list ap; va_start(ap, fmt); vfprintf(log_fp, fmt, ap); va_end(ap);
    fputc('\n', log_fp); fflush(log_fp);
}

// ---------------------------------------------------------------- key names -> macOS virtual key codes
static const struct { const char *name; CGKeyCode code; } keys[] = {
    {"a",kVK_ANSI_A},{"b",kVK_ANSI_B},{"c",kVK_ANSI_C},{"d",kVK_ANSI_D},{"e",kVK_ANSI_E},{"f",kVK_ANSI_F},
    {"g",kVK_ANSI_G},{"h",kVK_ANSI_H},{"i",kVK_ANSI_I},{"j",kVK_ANSI_J},{"k",kVK_ANSI_K},{"l",kVK_ANSI_L},
    {"m",kVK_ANSI_M},{"n",kVK_ANSI_N},{"o",kVK_ANSI_O},{"p",kVK_ANSI_P},{"q",kVK_ANSI_Q},{"r",kVK_ANSI_R},
    {"s",kVK_ANSI_S},{"t",kVK_ANSI_T},{"u",kVK_ANSI_U},{"v",kVK_ANSI_V},{"w",kVK_ANSI_W},{"x",kVK_ANSI_X},
    {"y",kVK_ANSI_Y},{"z",kVK_ANSI_Z},
    {"0",kVK_ANSI_0},{"1",kVK_ANSI_1},{"2",kVK_ANSI_2},{"3",kVK_ANSI_3},{"4",kVK_ANSI_4},{"5",kVK_ANSI_5},
    {"6",kVK_ANSI_6},{"7",kVK_ANSI_7},{"8",kVK_ANSI_8},{"9",kVK_ANSI_9},
    {"escape",kVK_Escape},{"esc",kVK_Escape},{"enter",kVK_Return},{"return",kVK_Return},{"space",kVK_Space},
    {"tab",kVK_Tab},{"backspace",kVK_Delete},{"delete",kVK_ForwardDelete},{"insert",kVK_Help},
    {"home",kVK_Home},{"end",kVK_End},{"pageup",kVK_PageUp},{"pagedown",kVK_PageDown},
    {"up",kVK_UpArrow},{"down",kVK_DownArrow},{"left",kVK_LeftArrow},{"right",kVK_RightArrow},
    {"plus",kVK_ANSI_KeypadPlus},{"numplus",kVK_ANSI_KeypadPlus},{"minus",kVK_ANSI_KeypadMinus},
    {"numminus",kVK_ANSI_KeypadMinus},
    {"f1",kVK_F1},{"f2",kVK_F2},{"f3",kVK_F3},{"f4",kVK_F4},{"f5",kVK_F5},{"f6",kVK_F6},{"f7",kVK_F7},
    {"f8",kVK_F8},{"f9",kVK_F9},{"f10",kVK_F10},{"f11",kVK_F11},{"f12",kVK_F12},
};
#define NO_KEY ((CGKeyCode)0xFFFF)

static CGKeyCode key_code(const char *s)
{
    for (size_t i = 0; i < sizeof(keys) / sizeof(keys[0]); i++)
        if (!strcasecmp(s, keys[i].name)) return keys[i].code;
    return NO_KEY;
}

// "ctrl+shift+b" -> combo. Modifiers become event flags; the last non-modifier is the key. "pause" -> Cmd+P.
static BOOL parse_combo(const char *text, combo_t *c)
{
    char buf[128], *tok, *ctx;
    memset(c, 0, sizeof(*c));
    c->code = NO_KEY;
    while (*text == ' ') text++;
    if (!*text || !strcasecmp(text, "none")) return TRUE;
    strlcpy(buf, text, sizeof(buf));
    for (tok = strtok_r(buf, "+", &ctx); tok; tok = strtok_r(NULL, "+", &ctx)) {
        while (*tok == ' ') tok++;
        char *e = tok + strlen(tok);
        while (e > tok && e[-1] == ' ') *--e = 0;
        if (!strcasecmp(tok, "ctrl") || !strcasecmp(tok, "control")) c->flags |= kCGEventFlagMaskControl;
        else if (!strcasecmp(tok, "shift")) c->flags |= kCGEventFlagMaskShift;
        else if (!strcasecmp(tok, "alt")) c->flags |= kCGEventFlagMaskAlternate;
        else if (!strcasecmp(tok, "win") || !strcasecmp(tok, "cmd")) c->flags |= kCGEventFlagMaskCommand;
        else if (!strcasecmp(tok, "pause")) { c->flags |= kCGEventFlagMaskCommand; c->code = kVK_ANSI_P; }
        else {
            CGKeyCode k = key_code(tok);
            if (k == NO_KEY) return FALSE;
            c->code = k;
        }
    }
    if (c->code == NO_KEY) {   // modifiers only, e.g. "shift": send the modifier key itself
        if (c->flags & kCGEventFlagMaskShift) c->code = kVK_Shift;
        else if (c->flags & kCGEventFlagMaskControl) c->code = kVK_Control;
        else if (c->flags & kCGEventFlagMaskAlternate) c->code = kVK_Option;
        else if (c->flags & kCGEventFlagMaskCommand) c->code = kVK_Command;
        else return FALSE;
    }
    c->set = TRUE;
    return TRUE;
}

// ---------------------------------------------------------------- ini (same format as GetPrivateProfileString)
static BOOL ini_get(const char *section, const char *key, char *out, size_t n)
{
    FILE *f = fopen(ini_path, "r");
    if (!f) return FALSE;
    char line[256], cur[64] = "";
    BOOL found = FALSE;
    while (fgets(line, sizeof(line), f)) {
        char *s = line;
        while (*s == ' ' || *s == '\t') s++;
        s[strcspn(s, "\r\n")] = 0;
        if (*s == ';' || *s == '#' || !*s) continue;
        if (*s == '[') { char *e = strchr(s, ']'); if (e) { *e = 0; strlcpy(cur, s + 1, sizeof(cur)); } continue; }
        char *eq = strchr(s, '=');
        if (!eq || strcasecmp(cur, section)) continue;
        *eq = 0;
        char *k = s, *v = eq + 1, *ke = eq;
        while (ke > k && (ke[-1] == ' ' || ke[-1] == '\t')) *--ke = 0;
        while (*v == ' ' || *v == '\t') v++;
        if (!strcasecmp(k, key)) { strlcpy(out, v, n); found = TRUE; break; }
    }
    fclose(f);
    return found;
}

static void load_settings(void)
{
    char v[128];
    enabled = ini_get("native", "enabled", v, sizeof(v)) && atoi(v) != 0;
    for (int b = 0; b < B_COUNT; b++) {
        if (!ini_get("mouse", btn_key[b], v, sizeof(v)) || !parse_combo(v, &map[b])) memset(&map[b], 0, sizeof(map[b]));
    }
    logmsg("settings loaded from %s: enabled=%d", ini_path, enabled);
}

static BOOL ini_changed(void)
{
    struct stat st;
    if (stat(ini_path, &st) != 0) return FALSE;
    if (st.st_mtimespec.tv_sec == ini_mtime.tv_sec && st.st_mtimespec.tv_nsec == ini_mtime.tv_nsec) return FALSE;
    ini_mtime = st.st_mtimespec;
    return TRUE;
}

static void write_status(void)
{
    FILE *f = fopen(status_path, "w");
    if (!f) return;
    fprintf(f, "trusted=%d\ntap=%d\nenabled=%d\nlast=%s\npid=%d\ntime=%ld\n", AXIsProcessTrusted() ? 1 : 0,
            tap && CGEventTapIsEnabled(tap) ? 1 : 0, enabled, last_event, getpid(), (long)time(NULL));
    fclose(f);
}

// ---------------------------------------------------------------- output
#define OUR_EVENT 0x7461660A   /* "taf\n" in kCGEventSourceUserData: posted by us, never remapped */
static void post_key(CGKeyCode code, BOOL down, CGEventFlags flags)
{
    CGEventRef e = CGEventCreateKeyboardEvent(NULL, code, down);
    if (!e) return;
    CGEventSetFlags(e, flags);
    CGEventSetIntegerValueField(e, kCGEventSourceUserData, OUR_EVENT);
    CGEventPost(kCGSessionEventTap, e);
    CFRelease(e);
}

// Like typing it: modifier keys down first (each with the flags so far), then the key; release in reverse.
static const struct { CGEventFlags flag; CGKeyCode code; } mods[] = {
    { kCGEventFlagMaskControl, kVK_Control }, { kCGEventFlagMaskShift, kVK_Shift },
    { kCGEventFlagMaskAlternate, kVK_Option }, { kCGEventFlagMaskCommand, kVK_Command },
};
static void send_key(const combo_t *c, BOOL down)
{
    CGEventFlags f = 0;
    int nmods = sizeof(mods) / sizeof(mods[0]);
    if (down) {
        for (int i = 0; i < nmods; i++)
            if ((c->flags & mods[i].flag) && c->code != mods[i].code) { f |= mods[i].flag; post_key(mods[i].code, TRUE, f); }
        post_key(c->code, TRUE, c->flags);
    } else {
        f = c->flags;
        post_key(c->code, FALSE, f);
        for (int i = nmods - 1; i >= 0; i--)
            if ((c->flags & mods[i].flag) && c->code != mods[i].code) { f &= ~mods[i].flag; post_key(mods[i].code, FALSE, f); }
    }
}

// Let go of every key we are holding down (turned off, tap disabled, quitting), so none sticks in wine.
static void release_all(void)
{
    for (int i = 0; i < 2; i++) if (chord_active[i] >= 0) { send_key(&map[chord_active[i]], FALSE); chord_active[i] = -1; }
    if (held_button >= 0) { send_key(&map[held_button], FALSE); held_button = -1; }
    side_held[0] = side_held[1] = FALSE;
}

// Wine runs Windows programs as wine-preloader inside the bundled "Wine CX.app" (or another wine); a native
// game build is named ta-native.
static BOOL wine_in_front(void)
{
    NSRunningApplication *app = [[NSWorkspace sharedWorkspace] frontmostApplication];
    if (!app) return FALSE;
    NSString *path = app.executableURL.path ?: @"";
    NSString *name = app.localizedName ?: @"";
    return [path rangeOfString:@"wine" options:NSCaseInsensitiveSearch].location != NSNotFound
        || [name rangeOfString:@"totala" options:NSCaseInsensitiveSearch].location != NSNotFound
        || [path.lastPathComponent rangeOfString:@"ta-native" options:NSCaseInsensitiveSearch].location != NSNotFound
        || [name rangeOfString:@"ta-native" options:NSCaseInsensitiveSearch].location != NSNotFound;
}

// macOS button numbers: 0 left, 1 right, 2 middle, 3 back, 4 forward
static int button_of(int64_t n) { return n == 2 ? B_MIDDLE : n == 3 ? B_X1 : n == 4 ? B_X2 : -1; }

static CGEventRef tap_cb(CGEventTapProxy proxy, CGEventType type, CGEventRef ev, void *ctx)
{
    if (type == kCGEventTapDisabledByTimeout || type == kCGEventTapDisabledByUserInput) {
        release_all();
        CGEventTapEnable(tap, true);
        return ev;
    }
    if (CGEventGetIntegerValueField(ev, kCGEventSourceUserData) == OUR_EVENT) return ev;
    int64_t num = CGEventGetIntegerValueField(ev, kCGMouseEventButtonNumber);
    BOOL down = type == kCGEventOtherMouseDown || type == kCGEventLeftMouseDown || type == kCGEventRightMouseDown;
    BOOL drag = type == kCGEventOtherMouseDragged;
    int b = (type == kCGEventOtherMouseDown || type == kCGEventOtherMouseUp || drag) ? button_of(num) : -1;
    int click = type == kCGEventLeftMouseDown || type == kCGEventLeftMouseUp ? 0
              : type == kCGEventRightMouseDown || type == kCGEventRightMouseUp ? 1 : -1;
    if (b >= 0 && !drag) {
        snprintf(last_event, sizeof(last_event), "%s %s", btn_key[b], down ? "down" : "up");
        logmsg("mouse button %lld (%s) %s", num, btn_key[b], down ? "down" : "up");
    }

    // Releases of what we pressed are handled whatever is in front now, so no key stays down in wine.
    if (!down && !drag) {
        if (click >= 0 && chord_active[click] >= 0) {
            send_key(&map[chord_active[click]], FALSE);
            chord_active[click] = -1;
            return NULL;
        }
        if (b >= 0 && held_button == b) {
            send_key(&map[b], FALSE);
            held_button = -1;
            logmsg("-> %s up", btn_key[b]);
            return NULL;
        }
        if ((b == B_X1 || b == B_X2) && side_held[b - B_X1]) {
            int s = b - B_X1;
            side_held[s] = FALSE;   // its own key is a tap on release, if no chord was used while it was held
            if (enabled && !chord_used[s] && map[b].set && wine_in_front()) { send_key(&map[b], TRUE); send_key(&map[b], FALSE); }
            return NULL;
        }
    }
    // Plain left/right clicks only matter while a side button is held: don't ask for the front app on every click.
    if (click >= 0 && !side_held[0] && !side_held[1]) return ev;
    if (b < 0 && click < 0) return ev;
    BOOL side_chords = (b == B_X1 || b == B_X2) && (map[B_X1L + (b - B_X1) * 2].set || map[B_X1L + (b - B_X1) * 2 + 1].set);
    if (drag) return (b >= 0 && (held_button == b || ((b == B_X1 || b == B_X2) && side_held[b - B_X1]))) ? NULL : ev;
    if (!down) return ev;   // an up we didn't press for
    if (!enabled || !wine_in_front()) return ev;

    // left/right click while a side button is held -> chord key
    if (click >= 0) {
        for (int s = 0; s < 2; s++) {
            int c = B_X1L + s * 2 + click;
            if (side_held[s] && map[c].set) {
                send_key(&map[c], TRUE);
                chord_active[click] = c; chord_used[s] = TRUE;
                logmsg("-> chord %s", btn_key[c]);
                return NULL;
            }
        }
        return ev;
    }
    if (side_chords) {   // swallow it and track it; see the release above
        side_held[b - B_X1] = TRUE; chord_used[b - B_X1] = FALSE;
        return NULL;
    }
    if (!map[b].set) return ev;   // not mapped here: leave it to wine (and the wine helper)
    send_key(&map[b], TRUE);
    held_button = b;
    logmsg("-> %s down", btn_key[b]);
    return NULL;
}

static pid_t parent_pid;   // --parent-pid: the client's process; else look for its bundle id
static BOOL client_running(void)
{
    if (parent_pid > 0) return kill(parent_pid, 0) == 0 || errno == EPERM;
    return [NSRunningApplication runningApplicationsWithBundleIdentifier:@"com.taforever.client"].count > 0;
}

int main(int argc, char **argv)
{
    @autoreleasepool {
        snprintf(ini_path, sizeof(ini_path), "%s/.taforever/mac-fixes/pausekey/taf-input.ini", getenv("HOME"));
        BOOL want_log = FALSE, keep = FALSE;
        for (int i = 1; i < argc; i++) {
            if (!strcmp(argv[i], "--ini") && i + 1 < argc) strlcpy(ini_path, argv[++i], sizeof(ini_path));
            else if (!strcmp(argv[i], "--log")) want_log = TRUE;
            else if (!strcmp(argv[i], "--keep")) keep = TRUE;
            else if (!strcmp(argv[i], "--parent-pid") && i + 1 < argc) parent_pid = (pid_t)atoi(argv[++i]);   // don't quit when the client is gone (testing)
        }
        strlcpy(status_path, ini_path, sizeof(status_path));
        char *slash = strrchr(status_path, '/');
        if (slash) strlcpy(slash + 1, "mousemap.status", sizeof(status_path) - (slash + 1 - status_path));
        if (want_log) {
            char lp[PATH_MAX]; strlcpy(lp, status_path, sizeof(lp));
            char *d = strrchr(lp, '.'); if (d) strlcpy(d, ".log", sizeof(lp) - (d - lp));
            log_fp = fopen(lp, "a");
        }
        [NSApplication sharedApplication];
        [NSApp setActivationPolicy:NSApplicationActivationPolicyAccessory];

        // Ask for Accessibility once (shows the system prompt); the tap only works once it is granted.
        NSDictionary *opts = @{ (__bridge NSString *)kAXTrustedCheckOptionPrompt: @YES };
        BOOL trusted = AXIsProcessTrustedWithOptions((__bridge CFDictionaryRef)opts);
        logmsg("started, trusted=%d, ini=%s", trusted, ini_path);
        ini_changed(); load_settings();

        CGEventMask mask = CGEventMaskBit(kCGEventOtherMouseDown) | CGEventMaskBit(kCGEventOtherMouseUp)
                         | CGEventMaskBit(kCGEventOtherMouseDragged)
                         | CGEventMaskBit(kCGEventLeftMouseDown) | CGEventMaskBit(kCGEventLeftMouseUp)
                         | CGEventMaskBit(kCGEventRightMouseDown) | CGEventMaskBit(kCGEventRightMouseUp);
        __block int idle_checks = 0;
        // Poll: settings changes, permission arriving later (create the tap then), the client quitting.
        [NSTimer scheduledTimerWithTimeInterval:2.0 repeats:YES block:^(NSTimer *t) {
            if (ini_changed()) { BOOL was = enabled; load_settings(); if (was && !enabled) release_all(); }
            if (!tap && AXIsProcessTrusted()) {
                tap = CGEventTapCreate(kCGSessionEventTap, kCGHeadInsertEventTap, kCGEventTapOptionDefault, mask,
                                       tap_cb, NULL);
                if (tap) {
                    CFRunLoopSourceRef src = CFMachPortCreateRunLoopSource(NULL, tap, 0);
                    CFRunLoopAddSource(CFRunLoopGetMain(), src, kCFRunLoopCommonModes);
                    CFRelease(src);
                    CGEventTapEnable(tap, true);
                    logmsg("event tap on");
                } else logmsg("CGEventTapCreate failed");
            }
            write_status();
            if (!keep) {
                idle_checks = client_running() ? 0 : idle_checks + 1;
                if (idle_checks >= 3) { release_all(); logmsg("TA Forever is gone: quitting"); exit(0); }
            }
        }];
        write_status();
        [NSApp run];
    }
    return 0;
}
