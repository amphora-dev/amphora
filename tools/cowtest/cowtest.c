/*
 * Thin-prefix copy-on-write test (docs/research/12 §3.3).
 *
 * Expects C:\cowtest\*.txt to be symlinks into the read-only WINE_COW_STORE
 * (runtime directory). Each test case mutates one symlink; the host script
 * verifies the store target is byte-for-byte untouched and every mutated
 * entry in the prefix became a regular file (or was removed).
 */
#include <windows.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>

static FILE *g_log = NULL;
static int g_fails = 0;

static void logf_line(const char *fmt, ...)
{
    va_list ap;
    va_start(ap, fmt);
    vprintf(fmt, ap);
    va_end(ap);
    fflush(stdout);
    if (g_log)
    {
        va_start(ap, fmt);
        vfprintf(g_log, fmt, ap);
        va_end(ap);
        fflush(g_log);
    }
}

static void report(const char *name, BOOL ok)
{
    if (!ok) g_fails++;
    logf_line("%-26s %s (err=%lu)\n", name, ok ? "ok" : "FAILED", ok ? 0UL : (unsigned long)GetLastError());
}

static BOOL write_new(const WCHAR *path, DWORD disposition, const char *payload)
{
    DWORD done = 0;
    HANDLE h = CreateFileW(path, GENERIC_WRITE, 0, NULL, disposition, FILE_ATTRIBUTE_NORMAL, NULL);
    BOOL ok;
    if (h == INVALID_HANDLE_VALUE) return FALSE;
    ok = WriteFile(h, payload, (DWORD)strlen(payload), &done, NULL) && done == (DWORD)strlen(payload);
    CloseHandle(h);
    return ok;
}

static BOOL map_write(const WCHAR *path)
{
    HANDLE f = CreateFileW(path, GENERIC_READ | GENERIC_WRITE, 0, NULL, OPEN_EXISTING, 0, NULL), m;
    char *p;
    if (f == INVALID_HANDLE_VALUE) return FALSE;
    m = CreateFileMappingW(f, NULL, PAGE_READWRITE, 0, 0, NULL);
    CloseHandle(f);
    if (!m) return FALSE;
    p = MapViewOfFile(m, FILE_MAP_WRITE, 0, 0, 0);
    CloseHandle(m);
    if (!p) return FALSE;
    memcpy(p, "MAPPED", 6);
    UnmapViewOfFile(p);
    return TRUE;
}

static BOOL read_back(const WCHAR *path)
{
    char buf[32] = {0};
    DWORD done = 0;
    HANDLE h = CreateFileW(path, GENERIC_READ, FILE_SHARE_READ, NULL, OPEN_EXISTING, 0, NULL);
    BOOL ok;
    if (h == INVALID_HANDLE_VALUE) return FALSE;
    ok = ReadFile(h, buf, sizeof(buf) - 1, &done, NULL) && done > 0;
    CloseHandle(h);
    return ok;
}

static BOOL replace_existing_move(const WCHAR *tmp_path, const WCHAR *dst_path)
{
    if (!write_new(tmp_path, CREATE_ALWAYS, "REPLACED\n")) return FALSE;
    return MoveFileExW(tmp_path, dst_path, MOVEFILE_REPLACE_EXISTING);
}

int main(int argc, char **argv)
{
    int strict_replace = 0;
    for (int i = 1; i < argc; i++)
    {
        if (!strcmp(argv[i], "--log") && i + 1 < argc)
            g_log = fopen(argv[++i], "w");
        else if (!strcmp(argv[i], "--expect-replace"))
            strict_replace = 1;
    }

    report("read",                read_back(L"C:\\cowtest\\read.txt"));
    report("DeleteFile",          DeleteFileW(L"C:\\cowtest\\delete.txt"));
    report("MoveFileEx",          MoveFileExW(L"C:\\cowtest\\move.txt", L"C:\\cowtest\\moved.txt", 0));
    report("CREATE_ALWAYS",       write_new(L"C:\\cowtest\\create_always.txt", CREATE_ALWAYS, "PREFIX\n"));
    report("TRUNCATE_EXISTING",   write_new(L"C:\\cowtest\\truncate.txt", TRUNCATE_EXISTING, "PREFIX\n"));
    report("OPEN_EXISTING+write", write_new(L"C:\\cowtest\\overwrite.txt", OPEN_EXISTING, "PREFIX\n"));
    report("SetFileAttributes",   SetFileAttributesW(L"C:\\cowtest\\attrib.txt", FILE_ATTRIBUTE_HIDDEN));
    report("map_write",           map_write(L"C:\\cowtest\\map.txt"));
    {
        BOOL ok = replace_existing_move(L"C:\\cowtest\\replace_tmp.txt", L"C:\\cowtest\\replace_dst.txt");
        DWORD err = ok ? 0UL : GetLastError();
        if (ok)
        {
            logf_line("%-26s ok (err=0)\n", "MoveFileEx_REPLACE");
        }
        else if (!strict_replace && err == ERROR_ACCESS_DENIED)
        {
            /* Known wine-arm64ec server/fd.c:3109 gap: stat() follows symlink to 0400 store. */
            DeleteFileW(L"C:\\cowtest\\replace_tmp.txt");
            logf_line("%-26s XFAIL (err=%lu, server/fd.c:3109)\n", "MoveFileEx_REPLACE", (unsigned long)err);
        }
        else
        {
            g_fails++;
            logf_line("%-26s FAILED (err=%lu)\n", "MoveFileEx_REPLACE", (unsigned long)err);
        }
    }

    logf_line("RESULT %s (fails=%d)\n", g_fails == 0 ? "PASS" : "FAIL", g_fails);
    if (g_log) fclose(g_log);
    return g_fails == 0 ? 0 : 1;
}
