/*
 * End-to-end Windows input verification for Amphora (XInput, DirectInput 8,
 * rumble haptics, hotplug, ClipCursor pointer capture, and RawInput WM_INPUT).
 *
 * Driven deterministically by tools/device/smoke.sh via DebugInputReceiver;
 * each phase flushes a PHASE_* marker to --log so the driver never sleeps.
 */
#define WIN32_LEAN_AND_MEAN
#define DIRECTINPUT_VERSION 0x0800
#include <windows.h>
#include <xinput.h>
#include <dinput.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>

typedef DWORD (WINAPI *PFN_XInputGetState)(DWORD, XINPUT_STATE *);
typedef DWORD (WINAPI *PFN_XInputSetState)(DWORD, XINPUT_VIBRATION *);

static FILE *g_log;
static int g_fails;
static LONG g_raw_dx;
static LONG g_raw_dy;
static int g_raw_events;
static int g_raw_abs_events;

static void log_line(const char *fmt, ...)
{
    va_list ap;
    char buf[512];
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    fprintf(stdout, "%s\n", buf);
    fflush(stdout);
    if (g_log)
    {
        fprintf(g_log, "%s\n", buf);
        fflush(g_log);
    }
}

static void check(int cond, const char *name, const char *detail)
{
    if (cond)
    {
        log_line("PASS %s (%s)", name, detail);
    }
    else
    {
        g_fails++;
        log_line("FAIL %s (%s)", name, detail);
    }
}

static void pump_messages(DWORD max_ms)
{
    DWORD start = GetTickCount();
    MSG msg;
    for (;;)
    {
        while (PeekMessageA(&msg, NULL, 0, 0, PM_REMOVE))
        {
            TranslateMessage(&msg);
            DispatchMessageA(&msg);
        }
        if (GetTickCount() - start >= max_ms) break;
        MsgWaitForMultipleObjects(0, NULL, FALSE, 15, QS_ALLINPUT);
    }
}

static LRESULT CALLBACK test_wndproc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp)
{
    if (msg == WM_INPUT)
    {
        RAWINPUT raw;
        UINT sz = sizeof(raw);
        if (GetRawInputData((HRAWINPUT)lp, RID_INPUT, &raw, &sz, sizeof(RAWINPUTHEADER)) != (UINT)-1)
        {
            if (raw.header.dwType == RIM_TYPEMOUSE)
            {
                if (raw.data.mouse.usFlags & MOUSE_MOVE_ABSOLUTE)
                {
                    g_raw_abs_events++;
                }
                else
                {
                    g_raw_dx += raw.data.mouse.lLastX;
                    g_raw_dy += raw.data.mouse.lLastY;
                    g_raw_events++;
                }
            }
        }
        return 0;
    }
    return DefWindowProcA(hwnd, msg, wp, lp);
}

struct di_enum_ctx
{
    int found;
    GUID guid;
    char name[MAX_PATH];
};

static BOOL CALLBACK enum_joysticks_cb(const DIDEVICEINSTANCEA *inst, VOID *ref)
{
    struct di_enum_ctx *ctx = (struct di_enum_ctx *)ref;
    ctx->found = 1;
    ctx->guid = inst->guidInstance;
    lstrcpynA(ctx->name, inst->tszProductName, sizeof(ctx->name));
    return DIENUM_STOP;
}

static int iabs_val(int v)
{
    return v < 0 ? -v : v;
}

int main(int argc, char **argv)
{
    const char *log_path = NULL;
    HMODULE xinput_mod = NULL;
    PFN_XInputGetState pGetState = NULL;
    PFN_XInputSetState pSetState = NULL;
    WNDCLASSA wc;
    HWND hwnd;
    RAWINPUTDEVICE rid;
    DWORD slot = 0xffffffffu;
    DWORD t0;
    XINPUT_STATE st;
    IDirectInput8A *di = NULL;
    IDirectInputDevice8A *di_dev = NULL;
    struct di_enum_ctx di_ctx;
    int got_state = 0;
    int i;
    char detail[256];

    memset(&di_ctx, 0, sizeof(di_ctx));

    for (i = 1; i < argc; i++)
    {
        if (strcmp(argv[i], "--log") == 0 && i + 1 < argc)
            log_path = argv[++i];
    }
    if (log_path)
    {
        g_log = fopen(log_path, "w");
    }

    log_line("inputtest start (%u-bit)", (unsigned)(sizeof(void *) * 8));

    memset(&wc, 0, sizeof(wc));
    wc.lpfnWndProc = test_wndproc;
    wc.hInstance = GetModuleHandleA(NULL);
    wc.lpszClassName = "AmphoraInputTestWnd";
    wc.hCursor = LoadCursorA(NULL, IDC_ARROW);
    RegisterClassA(&wc);

    hwnd = CreateWindowExA(0, wc.lpszClassName, "Amphora Input Test",
                           WS_OVERLAPPEDWINDOW | WS_VISIBLE,
                           100, 100, 400, 300, NULL, NULL, wc.hInstance, NULL);
    ShowWindow(hwnd, SW_SHOW);
    SetForegroundWindow(hwnd);
    SetFocus(hwnd);
    pump_messages(100);

    memset(&rid, 0, sizeof(rid));
    rid.usUsagePage = 0x01; /* HID_USAGE_PAGE_GENERIC */
    rid.usUsage = 0x02;     /* HID_USAGE_GENERIC_MOUSE */
    rid.dwFlags = RIDEV_INPUTSINK;
    rid.hwndTarget = hwnd;
    check(RegisterRawInputDevices(&rid, 1, sizeof(rid)) != 0, "rawinput_register", "RIM_TYPEMOUSE");

    xinput_mod = LoadLibraryA("xinput1_4.dll");
    if (!xinput_mod) xinput_mod = LoadLibraryA("xinput1_3.dll");
    if (xinput_mod)
    {
        pGetState = (PFN_XInputGetState)GetProcAddress(xinput_mod, "XInputGetState");
        pSetState = (PFN_XInputSetState)GetProcAddress(xinput_mod, "XInputSetState");
    }
    check(pGetState && pSetState, "xinput_load", xinput_mod ? "loaded" : "missing");
    if (!pGetState || !pSetState) goto finish;

    /* Phase 1: wait for virtual/physical gamepad hotplug */
    log_line("PHASE_READY_GAMEPAD");
    t0 = GetTickCount();
    while (GetTickCount() - t0 < 15000 && slot == 0xffffffffu)
    {
        DWORD u;
        for (u = 0; u < 4; u++)
        {
            memset(&st, 0, sizeof(st));
            if (pGetState(u, &st) == ERROR_SUCCESS)
            {
                slot = u;
                break;
            }
        }
        if (slot == 0xffffffffu) pump_messages(30);
    }
    snprintf(detail, sizeof(detail), "slot=%lu", (unsigned long)slot);
    check(slot != 0xffffffffu, "xinput_connect", detail);
    if (slot == 0xffffffffu) goto finish;

    /* Acquire DirectInput 8 before signalling readiness so it receives the live HID report stream. */
    if (SUCCEEDED(DirectInput8Create(GetModuleHandleA(NULL), DIRECTINPUT_VERSION,
                                     &IID_IDirectInput8A, (void **)&di, NULL)) && di)
    {
        IDirectInput8_EnumDevices(di, DI8DEVCLASS_GAMECTRL, enum_joysticks_cb, &di_ctx, DIEDFL_ATTACHEDONLY);
        if (di_ctx.found &&
            SUCCEEDED(IDirectInput8_CreateDevice(di, &di_ctx.guid, &di_dev, NULL)) && di_dev)
        {
            IDirectInputDevice8_SetDataFormat(di_dev, &c_dfDIJoystick2);
            IDirectInputDevice8_SetCooperativeLevel(di_dev, hwnd, DISCL_BACKGROUND | DISCL_NONEXCLUSIVE);
            IDirectInputDevice8_Acquire(di_dev);
        }
    }
    log_line("PHASE_GAMEPAD_CONNECTED slot=%lu", (unsigned long)slot);

    /* Phase 2: wait for injected gamepad state on XInput */
    {
        const WORD want_btns = XINPUT_GAMEPAD_A | XINPUT_GAMEPAD_RIGHT_SHOULDER |
                               XINPUT_GAMEPAD_START | XINPUT_GAMEPAD_DPAD_UP |
                               XINPUT_GAMEPAD_DPAD_RIGHT;
        t0 = GetTickCount();
        memset(&st, 0, sizeof(st));
        while (GetTickCount() - t0 < 10000)
        {
            if (pGetState(slot, &st) == ERROR_SUCCESS &&
                st.Gamepad.wButtons == want_btns &&
                iabs_val(st.Gamepad.sThumbLX - 16384) <= 128 &&
                iabs_val(st.Gamepad.sThumbLY - 32767) <= 128 &&
                iabs_val(st.Gamepad.sThumbRX - (-16384)) <= 128 &&
                iabs_val(st.Gamepad.sThumbRY - (-32768)) <= 128 &&
                iabs_val((int)st.Gamepad.bLeftTrigger - 128) <= 6 &&
                iabs_val((int)st.Gamepad.bRightTrigger - 200) <= 6)
            {
                got_state = 1;
                break;
            }
            pump_messages(20);
        }
        snprintf(detail, sizeof(detail),
                 "btns=%#x lx=%d ly=%d rx=%d ry=%d lt=%u rt=%u",
                 st.Gamepad.wButtons, st.Gamepad.sThumbLX, st.Gamepad.sThumbLY,
                 st.Gamepad.sThumbRX, st.Gamepad.sThumbRY,
                 st.Gamepad.bLeftTrigger, st.Gamepad.bRightTrigger);
        check(got_state, "xinput_state", detail);
    }

    /* Phase 3: rumble output report */
    {
        XINPUT_VIBRATION vib;
        DWORD r1, r2;
        vib.wLeftMotorSpeed = 40000;
        vib.wRightMotorSpeed = 20000;
        r1 = pSetState(slot, &vib);
        pump_messages(80);
        vib.wLeftMotorSpeed = 0;
        vib.wRightMotorSpeed = 0;
        r2 = pSetState(slot, &vib);
        pump_messages(40);
        snprintf(detail, sizeof(detail), "start=%lu stop=%lu", (unsigned long)r1, (unsigned long)r2);
        check(r1 == ERROR_SUCCESS && r2 == ERROR_SUCCESS, "xinput_rumble", detail);
    }

    /* Phase 4: DirectInput 8 live state verification */
    {
        DIJOYSTATE2 js;
        int di_ok = 0;

        memset(&js, 0, sizeof(js));
        if (di_dev)
        {
            t0 = GetTickCount();
            while (GetTickCount() - t0 < 5000)
            {
                IDirectInputDevice8_Poll(di_dev);
                if (SUCCEEDED(IDirectInputDevice8_GetDeviceState(di_dev, sizeof(js), &js)) &&
                    ((js.rgbButtons[0] & 0x80) != 0) &&
                    (js.rgdwPOV[0] == 4500) &&
                    (js.lX > 40000))
                {
                    di_ok = 1;
                    break;
                }
                pump_messages(20);
            }
            IDirectInputDevice8_Unacquire(di_dev);
            IDirectInputDevice8_Release(di_dev);
            di_dev = NULL;
        }
        if (di)
        {
            IDirectInput8_Release(di);
            di = NULL;
        }
        snprintf(detail, sizeof(detail), "found=%d name=%s btn0=%u pov=%lu lx=%ld",
                 di_ctx.found, di_ctx.name, (unsigned)(js.rgbButtons[0] & 0x80),
                 (unsigned long)js.rgdwPOV[0], (long)js.lX);
        check(di_ok, "dinput8_state", detail);
    }

    /* Phase 5: ClipCursor + hidden cursor -> pointer capture + RawInput relative mouse */
    {
        RECT rc;
        GetWindowRect(hwnd, &rc);
        SetCursor(NULL);
        ShowCursor(FALSE);
        ClipCursor(&rc);
        pump_messages(100);
        log_line("PHASE_READY_MOUSE");

        t0 = GetTickCount();
        while (GetTickCount() - t0 < 10000)
        {
            if (g_raw_events > 0 && g_raw_dx == 42 && g_raw_dy == -17) break;
            pump_messages(20);
        }
        snprintf(detail, sizeof(detail), "events=%d abs=%d dx=%ld dy=%ld",
                 g_raw_events, g_raw_abs_events, (long)g_raw_dx, (long)g_raw_dy);
        check(g_raw_events > 0 && g_raw_dx == 42 && g_raw_dy == -17, "rawinput_mouse", detail);

        ClipCursor(NULL);
        ShowCursor(TRUE);
        SetCursor(LoadCursorA(NULL, IDC_ARROW));
        pump_messages(100);
    }

    /* Phase 6: wait for gamepad hotplug removal */
    log_line("PHASE_READY_DISCONNECT");
    {
        int removed = 0;
        t0 = GetTickCount();
        while (GetTickCount() - t0 < 10000)
        {
            memset(&st, 0, sizeof(st));
            if (pGetState(slot, &st) == ERROR_DEVICE_NOT_CONNECTED)
            {
                removed = 1;
                break;
            }
            pump_messages(30);
        }
        check(removed, "xinput_disconnect", removed ? "disconnected" : "still connected");
    }

finish:
    log_line("RESULT %s (fails=%d)", g_fails == 0 ? "PASS" : "FAIL", g_fails);
    if (g_log) fclose(g_log);
    if (hwnd) DestroyWindow(hwnd);
    if (xinput_mod) FreeLibrary(xinput_mod);
    return g_fails == 0 ? 0 : 1;
}
