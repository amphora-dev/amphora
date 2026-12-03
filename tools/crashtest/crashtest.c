/*
 * Unhandled-exception crash probe for Wine + FEX (ARM64EC / WoW64). Build twice:
 *   x86_64-w64-mingw32-gcc -O2 -o crash64.exe crashtest.c
 *   i686-w64-mingw32-gcc   -O2 -o crash32.exe crashtest.c
 *
 * Writes `CRASH_ARMED` to `--log <path>` (if given), then triggers an unhandled
 * STATUS_ACCESS_VIOLATION so device tests can verify both that Wine logs the
 * crash under default WINEDEBUG and that `winedbg --auto` exits cleanly without
 * hanging the session.
 */
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <windows.h>

static volatile uintptr_t bad_addr = 0x10;

int main(int argc, char **argv)
{
    const char *log_path = NULL;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--log") == 0 && i + 1 < argc) log_path = argv[++i];
    }

    /* Bypass MinGW CRT's default SIGSEGV handler so Wine's UnhandledExceptionFilter runs. */
    SetUnhandledExceptionFilter(NULL);

    if (log_path) {
        FILE *f = fopen(log_path, "wb");
        if (f) {
            fprintf(f, "CRASH_ARMED arch=%s pid=%lu\n",
                    sizeof(void *) == 8 ? "x64" : "x86",
                    (unsigned long)GetCurrentProcessId());
            fflush(f);
            fclose(f);
        }
    }

    /* Deliberate unhandled access violation: must not be caught by SEH/VEH. */
    *(volatile int *)bad_addr = 0x42;
    return 0;
}
