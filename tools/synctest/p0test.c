/*
 * Reproducer & verification suite for the 4 P0 Wine ARM64EC/Android fixes:
 *  1. NtDelayExecution(TRUE, ...) returns STATUS_SUCCESS (not STATUS_TIMEOUT 0x102) under fsync
 *  2. virtual_free_teb ARM64EC emulator stack leak (300 threads -> VirtualQuery private regions delta)
 *  3. 39-bit VA: fixed VirtualAlloc > 512 GiB (0x20000000000) succeeds & parent/child DLL base match
 *  4. ARM64 VEH debug registers (Dr0..Dr7) are zeroed (no uninitialized stack garbage)
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef LONG (WINAPI *PFN_NtDelayExecution)(BOOLEAN, const LARGE_INTEGER *);

static volatile LONG g_fails = 0;

static void report_check(int cond, const char *name, const char *detail)
{
    if (cond) {
        printf("PASS %s: %s\n", name, detail);
    } else {
        InterlockedIncrement(&g_fails);
        printf("FAIL %s: %s\n", name, detail);
    }
    fflush(stdout);
}

/* 1. NtDelayExecution(TRUE) */
static void test_delay_execution(void)
{
    HMODULE ntdll = GetModuleHandleA("ntdll.dll");
    PFN_NtDelayExecution pNtDelay = (PFN_NtDelayExecution)GetProcAddress(ntdll, "NtDelayExecution");
    LARGE_INTEGER zero = {0}, one_ms;
    LONG st1, st2;
    char buf[128];

    one_ms.QuadPart = -10000;
    st1 = pNtDelay(TRUE, &zero);
    st2 = pNtDelay(TRUE, &one_ms);
    sprintf(buf, "yield=0x%lx sleep=0x%lx", (unsigned long)st1, (unsigned long)st2);
    report_check((st1 == 0 || st1 == 0x40000024) && st2 == 0, "p0_delay_exec", buf);
}

/* 2. ARM64EC thread emulator stack leak */
static DWORD WINAPI nop_thread(LPVOID arg) { (void)arg; return 0; }

static int count_private_regions(SIZE_T *out_bytes)
{
    MEMORY_BASIC_INFORMATION mbi;
    unsigned char *addr = NULL;
    int count = 0;
    SIZE_T bytes = 0;

    while (VirtualQuery(addr, &mbi, sizeof(mbi)) == sizeof(mbi)) {
        if (mbi.State != MEM_FREE && mbi.Type == MEM_PRIVATE) {
            count++;
            bytes += mbi.RegionSize;
        }
        if ((SIZE_T)mbi.BaseAddress + mbi.RegionSize <= (SIZE_T)addr) break;
        addr = (unsigned char *)mbi.BaseAddress + mbi.RegionSize;
    }
    *out_bytes = bytes;
    return count;
}

static void test_teb_stack_leak(void)
{
    SIZE_T b0 = 0, b1 = 0;
    int r0, r1, i;
    char buf[160];

    /* Warm up 4 threads first (prev_teb keeps 1 deferred TEB) */
    for (i = 0; i < 4; ++i) {
        HANDLE t = CreateThread(NULL, 0, nop_thread, NULL, 0, NULL);
        WaitForSingleObject(t, 5000);
        CloseHandle(t);
    }
    r0 = count_private_regions(&b0);

    for (i = 0; i < 300; ++i) {
        HANDLE t = CreateThread(NULL, 0, nop_thread, NULL, 0, NULL);
        WaitForSingleObject(t, 5000);
        CloseHandle(t);
    }
    r1 = count_private_regions(&b1);

    sprintf(buf, "regions %d -> %d (delta=%d), private_bytes %llu -> %llu (delta=%lld KiB)",
            r0, r1, r1 - r0,
            (unsigned long long)b0, (unsigned long long)b1,
            (long long)((long long)b1 - (long long)b0) / 1024LL);
    /* Without fix, 300 threads leak ~300+ regions and ~75+ MiB! */
    report_check((r1 - r0) < 20 && ((long long)b1 - (long long)b0) < 4LL * 1024 * 1024,
                 "p0_teb_stack_leak", buf);
}

/* 3. 39-bit VA high fixed alloc + parent/child kernel32 base match */
static void test_39bit_va(const char *exe_path)
{
    void *p = VirtualAlloc((void *)0x20000000000ULL, 0x10000, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE);
    char buf[200];
    HMODULE k32 = GetModuleHandleA("kernel32.dll");
    HMODULE ntdll = GetModuleHandleA("ntdll.dll");
    unsigned long long k32_addr = (unsigned long long)(ULONG_PTR)k32;
    unsigned long long ntdll_addr = (unsigned long long)(ULONG_PTR)ntdll;

    sprintf(buf, "alloc=%p err=%lu", p, (unsigned long)GetLastError());
    report_check(p != NULL, "p0_va_high_alloc", buf);
    if (p) {
        *(volatile unsigned int *)p = 0x12345678;
        VirtualFree(p, 0, MEM_RELEASE);
    }

    /* Check child process kernel32/ntdll base match */
    {
        char cmd[512], out_path[] = "Z:/data/user/0/app.amphora/cache/p0_child.txt";
        STARTUPINFOA si;
        PROCESS_INFORMATION pi;
        unsigned long long ck32 = 0, cntdll = 0;
        FILE *f;

        DeleteFileA(out_path);
        ZeroMemory(&si, sizeof(si));
        si.cb = sizeof(si);
        sprintf(cmd, "\"%s\" --child %s", exe_path, out_path);
        if (CreateProcessA(NULL, cmd, NULL, NULL, FALSE, 0, NULL, NULL, &si, &pi)) {
            WaitForSingleObject(pi.hProcess, 10000);
            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
        }
        f = fopen(out_path, "r");
        if (f) {
            fscanf(f, "%llx %llx", &ck32, &cntdll);
            fclose(f);
        }
        sprintf(buf, "parent k32=%#llx ntdll=%#llx | child k32=%#llx ntdll=%#llx",
                k32_addr, ntdll_addr, ck32, cntdll);
        report_check(ck32 == k32_addr && cntdll == ntdll_addr &&
                     k32_addr >= 0x5000000000ULL && k32_addr < 0x6000000000ULL,
                     "p0_va_image_pool", buf);
    }
}

/* 4. Debug registers zeroed in VEH */
static volatile void *g_guard_page = NULL;
static volatile ULONG64 g_dr_or = 0xdeadbeefULL;
static volatile int g_veh_hits = 0;

static LONG CALLBACK test_veh(PEXCEPTION_POINTERS ep)
{
    if (ep->ExceptionRecord->ExceptionCode == EXCEPTION_ACCESS_VIOLATION &&
        g_guard_page &&
        (ULONG_PTR)ep->ExceptionRecord->ExceptionInformation[1] == (ULONG_PTR)g_guard_page)
    {
        DWORD old_prot = 0;
        PCONTEXT ctx = ep->ContextRecord;
        g_dr_or = ctx->Dr0 | ctx->Dr1 | ctx->Dr2 | ctx->Dr3 | ctx->Dr6 | ctx->Dr7;
        g_veh_hits++;
        VirtualProtect((LPVOID)g_guard_page, 4096, PAGE_READWRITE, &old_prot);
        return EXCEPTION_CONTINUE_EXECUTION;
    }
    return EXCEPTION_CONTINUE_SEARCH;
}

static void test_veh_debug_regs(void)
{
    PVOID h = AddVectoredExceptionHandler(1, test_veh);
    volatile unsigned char *pg = (volatile unsigned char *)VirtualAlloc(NULL, 4096, MEM_RESERVE | MEM_COMMIT, PAGE_NOACCESS);
    char buf[128];

    g_guard_page = (void *)pg;
    g_dr_or = 0xdeadbeefULL;
    g_veh_hits = 0;
    *pg = 0x5A; /* triggers VEH, clears PAGE_NOACCESS, continues */
    RemoveVectoredExceptionHandler(h);
    VirtualFree((void *)pg, 0, MEM_RELEASE);

    sprintf(buf, "veh_hits=%d dr_or=%#llx", g_veh_hits, (unsigned long long)g_dr_or);
    report_check(g_veh_hits == 1 && g_dr_or == 0, "p0_veh_debug_regs", buf);
}

int main(int argc, char **argv)
{
    char exe_path[MAX_PATH];
    int i;

    if (argc >= 3 && strcmp(argv[1], "--child") == 0) {
        FILE *f = fopen(argv[2], "w");
        if (f) {
            fprintf(f, "%llx %llx\n",
                    (unsigned long long)(ULONG_PTR)GetModuleHandleA("kernel32.dll"),
                    (unsigned long long)(ULONG_PTR)GetModuleHandleA("ntdll.dll"));
            fclose(f);
        }
        return 0;
    }

    for (i = 1; i + 1 < argc; ++i) {
        if (strcmp(argv[i], "--log") == 0) {
            freopen(argv[i + 1], "w", stdout);
            break;
        }
    }

    GetModuleFileNameA(NULL, exe_path, sizeof(exe_path));
    test_delay_execution();
    test_teb_stack_leak();
    test_39bit_va(exe_path);
    test_veh_debug_regs();

    printf("RESULT %s (fails=%ld)\n", g_fails == 0 ? "PASS" : "FAIL", (long)g_fails);
    fflush(stdout);
    return g_fails ? 1 : 0;
}
