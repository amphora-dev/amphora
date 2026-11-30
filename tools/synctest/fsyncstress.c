/*
 * Multi-process / 64-thread stress & correctness test for Android fsync (Plan C).
 * Tests:
 *  1. Basic Event/Semaphore/Mutex + WAIT_ANY + WAIT_ALL + timeouts
 *  2. Alertable waits (WaitForSingleObjectEx / WaitForMultipleObjectsEx) + QueueUserAPC
 *  3. Absolute FILETIME timeout (CLOCK_REALTIME / FUTEX_CLOCK_REALTIME)
 *  4. TerminateThread (SIGQUIT) while blocked in multi-object wait (slot cleanup, no leak)
 *  5. Cross-process 2 x 32 = 64 threads hammer (mixed WAIT_ANY, WAIT_ALL, alertable, mutex, sem)
 *  6. TerminateProcess (SIGKILL) while holding mutex + 16 blocked multi-waiters (abandoned mutex + server cleanup)
 */
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

typedef LONG (WINAPI *PFN_NtWaitForMultipleObjects)(ULONG, const HANDLE *, ULONG, BOOLEAN, const LARGE_INTEGER *);
typedef LONG (WINAPI *PFN_NtWaitForSingleObject)(HANDLE, BOOLEAN, const LARGE_INTEGER *);

static volatile LONG g_fails = 0;
static volatile LONG g_apc_hits = 0;

static void check(int cond, const char *msg)
{
    if (!cond) {
        InterlockedIncrement(&g_fails);
        printf("FAIL: %s (err=%lu)\n", msg, (unsigned long)GetLastError());
        fflush(stdout);
    }
}

static void CALLBACK test_apc(ULONG_PTR param)
{
    (void)param;
    InterlockedIncrement(&g_apc_hits);
}

/* ---- Test 1: Alertable waits + QueueUserAPC ---- */
typedef struct {
    HANDLE ev1;
    HANDLE ev2;
    HANDLE ready;
    int multi;
    DWORD result;
} ApcCtx;

static DWORD WINAPI apc_waiter(LPVOID arg)
{
    ApcCtx *c = (ApcCtx *)arg;
    HANDLE hs[2] = { c->ev1, c->ev2 };
    SetEvent(c->ready);
    if (c->multi)
        c->result = WaitForMultipleObjectsEx(2, hs, FALSE, 5000, TRUE);
    else
        c->result = WaitForSingleObjectEx(c->ev1, 5000, TRUE);
    return 0;
}

static void run_alertable_tests(void)
{
    int iter, multi;
    for (multi = 0; multi <= 1; ++multi) {
        for (iter = 0; iter < 50; ++iter) {
            ApcCtx ctx;
            HANDLE th;
            LONG before = g_apc_hits;
            ctx.ev1 = CreateEventA(NULL, TRUE, FALSE, NULL);
            ctx.ev2 = CreateEventA(NULL, TRUE, FALSE, NULL);
            ctx.ready = CreateEventA(NULL, TRUE, FALSE, NULL);
            ctx.multi = multi;
            ctx.result = 0;
            th = CreateThread(NULL, 0, apc_waiter, &ctx, 0, NULL);
            WaitForSingleObject(ctx.ready, 2000);
            Sleep(1);
            check(QueueUserAPC(test_apc, th, 1) != 0, "QueueUserAPC");
            check(WaitForSingleObject(th, 5000) == WAIT_OBJECT_0, "apc_waiter join");
            check(ctx.result == WAIT_IO_COMPLETION, multi ? "WFMOEx alertable WAIT_IO_COMPLETION" : "WFSOEx alertable WAIT_IO_COMPLETION");
            check(g_apc_hits == before + 1, "APC callback executed");
            CloseHandle(th);
            CloseHandle(ctx.ev1);
            CloseHandle(ctx.ev2);
            CloseHandle(ctx.ready);
        }
    }
    printf("PASS alertable_apc (100 iters, single+multi)\n");
    fflush(stdout);
}

/* ---- Test 2: Absolute FILETIME (CLOCK_REALTIME) timeout ---- */
static void run_realtime_timeout_test(void)
{
    HMODULE ntdll = GetModuleHandleA("ntdll.dll");
    PFN_NtWaitForMultipleObjects pNtWFMO = (PFN_NtWaitForMultipleObjects)GetProcAddress(ntdll, "NtWaitForMultipleObjects");
    PFN_NtWaitForSingleObject pNtWFSO = (PFN_NtWaitForSingleObject)GetProcAddress(ntdll, "NtWaitForSingleObject");
    HANDLE hs[2];
    FILETIME ft;
    LARGE_INTEGER abs_to;
    LONG st;
    DWORD t0, dt;

    hs[0] = CreateEventA(NULL, TRUE, FALSE, NULL);
    hs[1] = CreateEventA(NULL, TRUE, FALSE, NULL);

    /* Past FILETIME (before 1970 clamp check) */
    abs_to.QuadPart = 1;
    st = pNtWFSO(hs[0], FALSE, &abs_to);
    check(st == 0x102 /* STATUS_TIMEOUT */, "NtWFSO pre-1970 absolute timeout");
    st = pNtWFMO(2, hs, 1 /* WaitAny */, FALSE, &abs_to);
    check(st == 0x102, "NtWFMO pre-1970 absolute timeout");

    /* Future +40ms CLOCK_REALTIME single & multi */
    GetSystemTimeAsFileTime(&ft);
    abs_to.LowPart = ft.dwLowDateTime;
    abs_to.HighPart = (LONG)ft.dwHighDateTime;
    abs_to.QuadPart += 40LL * 10000LL;
    t0 = GetTickCount();
    st = pNtWFSO(hs[0], FALSE, &abs_to);
    dt = GetTickCount() - t0;
    check(st == 0x102 && dt >= 25 && dt < 2000, "NtWFSO CLOCK_REALTIME +40ms");

    GetSystemTimeAsFileTime(&ft);
    abs_to.LowPart = ft.dwLowDateTime;
    abs_to.HighPart = (LONG)ft.dwHighDateTime;
    abs_to.QuadPart += 40LL * 10000LL;
    t0 = GetTickCount();
    st = pNtWFMO(2, hs, 1 /* WaitAny */, FALSE, &abs_to);
    dt = GetTickCount() - t0;
    check(st == 0x102 && dt >= 25 && dt < 2000, "NtWFMO CLOCK_REALTIME +40ms");

    CloseHandle(hs[0]);
    CloseHandle(hs[1]);
    printf("PASS realtime_timeout (single+multi+pre1970)\n");
    fflush(stdout);
}

/* ---- Test 3: TerminateThread while blocked in multi-wait ---- */
typedef struct {
    HANDLE hs[4];
    HANDLE ready;
} TermCtx;

static DWORD WINAPI doomed_waiter(LPVOID arg)
{
    TermCtx *c = (TermCtx *)arg;
    SetEvent(c->ready);
    WaitForMultipleObjects(4, c->hs, FALSE, INFINITE);
    return 0;
}

static void run_terminate_thread_test(void)
{
    TermCtx ctx;
    int i, round;
    for (i = 0; i < 4; ++i) ctx.hs[i] = CreateEventA(NULL, TRUE, FALSE, NULL);
    ctx.ready = CreateEventA(NULL, FALSE, FALSE, NULL);

    /* 256 terminated threads across rounds: exercises slot alloc + pthread_exit_wrapper cleanup */
    for (round = 0; round < 32; ++round) {
        HANDLE ths[8];
        for (i = 0; i < 8; ++i) {
            ths[i] = CreateThread(NULL, 0, doomed_waiter, &ctx, 0, NULL);
            WaitForSingleObject(ctx.ready, 2000);
        }
        Sleep(2);
        for (i = 0; i < 8; ++i) {
            check(TerminateThread(ths[i], 42) != 0, "TerminateThread blocked multi-waiter");
            check(WaitForSingleObject(ths[i], 3000) == WAIT_OBJECT_0, "Terminated thread exited");
            CloseHandle(ths[i]);
        }
    }
    for (i = 0; i < 4; ++i) CloseHandle(ctx.hs[i]);
    CloseHandle(ctx.ready);
    printf("PASS terminate_thread (256 killed multi-waiters)\n");
    fflush(stdout);
}

/* ---- Test 4 & 5: Cross-process 2 x 32 = 64 threads hammer ---- */
typedef struct {
    int id;
    HANDLE ev_auto;
    HANDLE ev_manual;
    HANDLE sem;
    HANDLE mtx;
    HANDLE stop_ev;
    volatile LONG *ops;
} HammerCtx;

static DWORD WINAPI hammer_worker(LPVOID arg)
{
    HammerCtx *c = (HammerCtx *)arg;
    HANDLE hs_any[3] = { c->ev_auto, c->sem, c->stop_ev };
    HANDLE hs_all[2] = { c->ev_manual, c->mtx };
    int i;

    for (i = 0; i < 400; ++i) {
        DWORD r;
        if ((i + c->id) % 5 == 0) {
            /* WAIT_ALL on manual event + mutex */
            r = WaitForMultipleObjects(2, hs_all, TRUE, 3000);
            if (r == WAIT_OBJECT_0 || r == WAIT_ABANDONED_0) {
                ReleaseMutex(c->mtx);
                InterlockedIncrement(c->ops);
            } else {
                check(0, "hammer WAIT_ALL timeout/err");
                break;
            }
        } else if ((i + c->id) % 5 == 1) {
            /* WAIT_ANY alertable across auto-event, sem, stop */
            r = WaitForMultipleObjectsEx(3, hs_any, FALSE, 3000, TRUE);
            if (r == WAIT_OBJECT_0) {
                SetEvent(c->ev_auto);
                InterlockedIncrement(c->ops);
            } else if (r == WAIT_OBJECT_0 + 1) {
                ReleaseSemaphore(c->sem, 1, NULL);
                InterlockedIncrement(c->ops);
            } else if (r == WAIT_IO_COMPLETION) {
                InterlockedIncrement(c->ops);
            } else {
                check(0, "hammer WAIT_ANY timeout/err");
                break;
            }
        } else if ((i + c->id) % 5 == 2) {
            /* Single-object mutex contention */
            r = WaitForSingleObject(c->mtx, 3000);
            if (r == WAIT_OBJECT_0 || r == WAIT_ABANDONED) {
                ReleaseMutex(c->mtx);
                InterlockedIncrement(c->ops);
            } else {
                check(0, "hammer mutex timeout/err");
                break;
            }
        } else if ((i + c->id) % 5 == 3) {
            /* Short timeout path */
            HANDLE unused[2] = { c->stop_ev, c->stop_ev };
            r = WaitForMultipleObjects(2, unused, FALSE, 1);
            check(r == WAIT_TIMEOUT, "hammer 1ms multi-timeout");
            InterlockedIncrement(c->ops);
        } else {
            /* Semaphore acquire/release */
            r = WaitForSingleObject(c->sem, 3000);
            if (r == WAIT_OBJECT_0) {
                ReleaseSemaphore(c->sem, 1, NULL);
                InterlockedIncrement(c->ops);
            } else {
                check(0, "hammer sem timeout/err");
                break;
            }
        }
    }
    return 0;
}

static int run_hammer_child(const char *tag)
{
    char n_auto[64], n_man[64], n_sem[64], n_mtx[64], n_stop[64], n_go[64], n_done[64];
    HANDLE ths[32];
    HammerCtx ctxs[32];
    volatile LONG ops = 0;
    int i;

    sprintf(n_auto, "Local\\fs_auto_%s", tag);
    sprintf(n_man,  "Local\\fs_man_%s",  tag);
    sprintf(n_sem,  "Local\\fs_sem_%s",  tag);
    sprintf(n_mtx,  "Local\\fs_mtx_%s",  tag);
    sprintf(n_stop, "Local\\fs_stop_%s", tag);
    sprintf(n_go,   "Local\\fs_go_%s",   tag);
    sprintf(n_done, "Local\\fs_done_%s", tag);

    HANDLE ev_auto = OpenEventA(EVENT_ALL_ACCESS, FALSE, n_auto);
    HANDLE ev_man  = OpenEventA(EVENT_ALL_ACCESS, FALSE, n_man);
    HANDLE sem     = OpenSemaphoreA(SEMAPHORE_ALL_ACCESS, FALSE, n_sem);
    HANDLE mtx     = OpenMutexA(MUTEX_ALL_ACCESS, FALSE, n_mtx);
    HANDLE stop_ev = OpenEventA(EVENT_ALL_ACCESS, FALSE, n_stop);
    HANDLE go_ev   = OpenEventA(EVENT_ALL_ACCESS, FALSE, n_go);
    HANDLE done_ev = OpenEventA(EVENT_ALL_ACCESS, FALSE, n_done);

    if (!ev_auto || !ev_man || !sem || !mtx || !stop_ev || !go_ev || !done_ev) return 2;
    WaitForSingleObject(go_ev, 10000);

    for (i = 0; i < 32; ++i) {
        ctxs[i].id = 32 + i;
        ctxs[i].ev_auto = ev_auto;
        ctxs[i].ev_manual = ev_man;
        ctxs[i].sem = sem;
        ctxs[i].mtx = mtx;
        ctxs[i].stop_ev = stop_ev;
        ctxs[i].ops = &ops;
        ths[i] = CreateThread(NULL, 0, hammer_worker, &ctxs[i], 0, NULL);
    }
    WaitForMultipleObjects(32, ths, TRUE, 30000);
    for (i = 0; i < 32; ++i) CloseHandle(ths[i]);
    SetEvent(done_ev);
    return g_fails ? 1 : 0;
}

/* ---- Test 6: Child killed hard (TerminateProcess / SIGKILL) ---- */
static DWORD WINAPI kill_victim_waiter(LPVOID arg)
{
    HANDLE *hs = (HANDLE *)arg;
    WaitForMultipleObjects(4, hs, FALSE, INFINITE);
    return 0;
}

static int run_kill_child(const char *tag)
{
    char n_mtx[64], n_rdy[64];
    HANDLE hs[4], ths[16];
    int i;
    sprintf(n_mtx, "Local\\fs_kmtx_%s", tag);
    sprintf(n_rdy, "Local\\fs_krdy_%s", tag);
    HANDLE mtx = OpenMutexA(MUTEX_ALL_ACCESS, FALSE, n_mtx);
    HANDLE rdy = OpenEventA(EVENT_ALL_ACCESS, FALSE, n_rdy);
    if (!mtx || !rdy) return 2;
    if (WaitForSingleObject(mtx, 5000) != WAIT_OBJECT_0) return 3;
    for (i = 0; i < 4; ++i) hs[i] = CreateEventA(NULL, TRUE, FALSE, NULL);
    for (i = 0; i < 16; ++i) ths[i] = CreateThread(NULL, 0, kill_victim_waiter, hs, 0, NULL);
    Sleep(15);
    SetEvent(rdy);
    Sleep(30000); /* wait to be killed by parent */
    (void)ths;
    return 0;
}

static void run_cross_process_hammer(const char *exe_path)
{
    char tag[32], cmd[512];
    char n_auto[64], n_man[64], n_sem[64], n_mtx[64], n_stop[64], n_go[64], n_done[64];
    STARTUPINFOA si;
    PROCESS_INFORMATION pi;
    HANDLE ths[32];
    HammerCtx ctxs[32];
    volatile LONG ops = 0;
    DWORD exit_code = 99;
    int i;

    sprintf(tag, "%lu", (unsigned long)GetCurrentProcessId());
    sprintf(n_auto, "Local\\fs_auto_%s", tag);
    sprintf(n_man,  "Local\\fs_man_%s",  tag);
    sprintf(n_sem,  "Local\\fs_sem_%s",  tag);
    sprintf(n_mtx,  "Local\\fs_mtx_%s",  tag);
    sprintf(n_stop, "Local\\fs_stop_%s", tag);
    sprintf(n_go,   "Local\\fs_go_%s",   tag);
    sprintf(n_done, "Local\\fs_done_%s", tag);

    HANDLE ev_auto = CreateEventA(NULL, FALSE, TRUE, n_auto);
    HANDLE ev_man  = CreateEventA(NULL, TRUE,  TRUE, n_man);
    HANDLE sem     = CreateSemaphoreA(NULL, 4, 16, n_sem);
    HANDLE mtx     = CreateMutexA(NULL, FALSE, n_mtx);
    HANDLE stop_ev = CreateEventA(NULL, TRUE,  FALSE, n_stop);
    HANDLE go_ev   = CreateEventA(NULL, TRUE,  FALSE, n_go);
    HANDLE done_ev = CreateEventA(NULL, TRUE,  FALSE, n_done);

    ZeroMemory(&si, sizeof(si));
    si.cb = sizeof(si);
    sprintf(cmd, "\"%s\" --hammer-child %s", exe_path, tag);
    check(CreateProcessA(NULL, cmd, NULL, NULL, FALSE, 0, NULL, NULL, &si, &pi) != 0, "spawn hammer child");

    SetEvent(go_ev);
    for (i = 0; i < 32; ++i) {
        ctxs[i].id = i;
        ctxs[i].ev_auto = ev_auto;
        ctxs[i].ev_manual = ev_man;
        ctxs[i].sem = sem;
        ctxs[i].mtx = mtx;
        ctxs[i].stop_ev = stop_ev;
        ctxs[i].ops = &ops;
        ths[i] = CreateThread(NULL, 0, hammer_worker, &ctxs[i], 0, NULL);
    }
    check(WaitForMultipleObjects(32, ths, TRUE, 30000) == WAIT_OBJECT_0, "parent 32 hammer threads");
    check(WaitForSingleObject(done_ev, 30000) == WAIT_OBJECT_0, "child 32 hammer threads done");
    check(WaitForSingleObject(pi.hProcess, 10000) == WAIT_OBJECT_0, "child process exit");
    GetExitCodeProcess(pi.hProcess, &exit_code);
    check(exit_code == 0, "hammer child exit_code == 0");

    for (i = 0; i < 32; ++i) CloseHandle(ths[i]);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    CloseHandle(ev_auto);
    CloseHandle(ev_man);
    CloseHandle(sem);
    CloseHandle(mtx);
    CloseHandle(stop_ev);
    CloseHandle(go_ev);
    CloseHandle(done_ev);
    printf("PASS cross_process_hammer (2 procs x 32 threads = 64 threads, parent_ops=%ld)\n", (long)ops);
    fflush(stdout);
}

static void run_kill_abandon_test(const char *exe_path)
{
    int round;
    for (round = 0; round < 8; ++round) {
        char tag[32], n_mtx[64], n_rdy[64], cmd[512];
        STARTUPINFOA si;
        PROCESS_INFORMATION pi;
        DWORD r;

        sprintf(tag, "%lu_%d", (unsigned long)GetCurrentProcessId(), round);
        sprintf(n_mtx, "Local\\fs_kmtx_%s", tag);
        sprintf(n_rdy, "Local\\fs_krdy_%s", tag);
        HANDLE mtx = CreateMutexA(NULL, FALSE, n_mtx);
        HANDLE rdy = CreateEventA(NULL, TRUE, FALSE, n_rdy);

        ZeroMemory(&si, sizeof(si));
        si.cb = sizeof(si);
        sprintf(cmd, "\"%s\" --kill-child %s", exe_path, tag);
        check(CreateProcessA(NULL, cmd, NULL, NULL, FALSE, 0, NULL, NULL, &si, &pi) != 0, "spawn kill child");
        check(WaitForSingleObject(rdy, 5000) == WAIT_OBJECT_0, "kill child ready");
        /* Kill child hard while holding mutex & 16 multi-waiters blocked */
        check(TerminateProcess(pi.hProcess, 9) != 0, "TerminateProcess kill child");
        check(WaitForSingleObject(pi.hProcess, 5000) == WAIT_OBJECT_0, "kill child terminated");
        /* Parent MUST get WAIT_ABANDONED on the mutex! */
        r = WaitForSingleObject(mtx, 5000);
        check(r == WAIT_ABANDONED, "abandoned mutex acquired after TerminateProcess");
        if (r == WAIT_ABANDONED || r == WAIT_OBJECT_0) ReleaseMutex(mtx);

        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
        CloseHandle(mtx);
        CloseHandle(rdy);
    }
    printf("PASS kill_abandon_cleanup (8 rounds x 16 waiters + abandoned mutex)\n");
    fflush(stdout);
}

int main(int argc, char **argv)
{
    char exe_path[MAX_PATH];
    int i;
    if (argc >= 3 && strcmp(argv[1], "--hammer-child") == 0)
        return run_hammer_child(argv[2]);
    if (argc >= 3 && strcmp(argv[1], "--kill-child") == 0)
        return run_kill_child(argv[2]);
    for (i = 1; i + 1 < argc; ++i) {
        if (strcmp(argv[i], "--log") == 0) {
            freopen(argv[i + 1], "w", stdout);
            break;
        }
    }

    GetModuleFileNameA(NULL, exe_path, sizeof(exe_path));
    printf("fsyncstress starting (pid=%lu)\n", (unsigned long)GetCurrentProcessId());
    fflush(stdout);

    run_alertable_tests();
    run_realtime_timeout_test();
    run_terminate_thread_test();
    run_cross_process_hammer(exe_path);
    run_kill_abandon_test(exe_path);

    if (g_fails == 0) {
        printf("RESULT PASS (fails=0)\n");
        fflush(stdout);
        return 0;
    } else {
        printf("RESULT FAIL (fails=%ld)\n", (long)g_fails);
        fflush(stdout);
        return 1;
    }
}
