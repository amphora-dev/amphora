#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>

static double now_ms(void) {
    LARGE_INTEGER f, c;
    QueryPerformanceFrequency(&f);
    QueryPerformanceCounter(&c);
    return (double)c.QuadPart * 1000.0 / (double)f.QuadPart;
}

typedef struct {
    HANDLE ev_a;
    HANDLE ev_b;
    int iters;
} pingpong_ctx;

static DWORD WINAPI pingpong_worker(LPVOID arg) {
    pingpong_ctx *c = (pingpong_ctx *)arg;
    for (int i = 0; i < c->iters; i++) {
        WaitForSingleObject(c->ev_a, INFINITE);
        SetEvent(c->ev_b);
    }
    return 0;
}

typedef struct {
    HANDLE start_ev;
    HANDLE done_ev;
    int iters;
} job_ctx;

static DWORD WINAPI job_worker(LPVOID arg) {
    job_ctx *c = (job_ctx *)arg;
    for (int i = 0; i < c->iters; i++) {
        WaitForSingleObject(c->start_ev, INFINITE);
        SetEvent(c->done_ev);
    }
    return 0;
}

typedef struct {
    HANDLE mtx;
    int iters;
    volatile LONG *counter;
} mtx_ctx;

static DWORD WINAPI mtx_worker(LPVOID arg) {
    mtx_ctx *c = (mtx_ctx *)arg;
    for (int i = 0; i < c->iters; i++) {
        WaitForSingleObject(c->mtx, INFINITE);
        (*c->counter)++;
        ReleaseMutex(c->mtx);
    }
    return 0;
}

typedef struct {
    CRITICAL_SECTION *cs;
    int iters;
    volatile LONG *counter;
} cs_ctx;

static DWORD WINAPI cs_worker(LPVOID arg) {
    cs_ctx *c = (cs_ctx *)arg;
    for (int i = 0; i < c->iters; i++) {
        EnterCriticalSection(c->cs);
        (*c->counter)++;
        LeaveCriticalSection(c->cs);
    }
    return 0;
}

int main(int argc, char **argv) {
    FILE *out = stdout;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--log") == 0 && i + 1 < argc) {
            out = fopen(argv[++i], "w");
            if (!out) out = stdout;
        }
    }

    /* 1. Single-thread WaitForSingleObject(0) poll */
    {
        HANDLE ev = CreateEventA(NULL, TRUE, TRUE, NULL);
        const int N = 10000;
        double t0 = now_ms();
        for (int i = 0; i < N; i++) WaitForSingleObject(ev, 0);
        double dt = now_ms() - t0;
        fprintf(out, "poll_wfso_0ms: %d ops in %.2f ms (%.2f us/op, %.0f ops/s)\n",
                N, dt, (dt * 1000.0) / N, N / (dt / 1000.0));
        fflush(out);
        CloseHandle(ev);
    }

    /* 2. 2-thread Event ping-pong (each iter = 2 SetEvent + 2 Wait) */
    {
        pingpong_ctx ctx;
        ctx.ev_a = CreateEventA(NULL, FALSE, FALSE, NULL);
        ctx.ev_b = CreateEventA(NULL, FALSE, FALSE, NULL);
        ctx.iters = 2000;
        HANDLE th = CreateThread(NULL, 0, pingpong_worker, &ctx, 0, NULL);
        double t0 = now_ms();
        for (int i = 0; i < ctx.iters; i++) {
            SetEvent(ctx.ev_a);
            WaitForSingleObject(ctx.ev_b, INFINITE);
        }
        WaitForSingleObject(th, INFINITE);
        double dt = now_ms() - t0;
        fprintf(out, "event_pingpong_2t: %d roundtrips in %.2f ms (%.2f us/rt, %.0f rt/s)\n",
                ctx.iters, dt, (dt * 1000.0) / ctx.iters, ctx.iters / (dt / 1000.0));
        fflush(out);
        CloseHandle(th);
        CloseHandle(ctx.ev_a);
        CloseHandle(ctx.ev_b);
    }

    /* 3. 4-worker job barrier (4x SetEvent + WaitForMultipleObjects all 4) */
    {
        const int W = 4;
        const int ITERS = 1000;
        HANDLE start[4], done[4], th[4];
        job_ctx ctx[4];
        for (int w = 0; w < W; w++) {
            start[w] = CreateEventA(NULL, FALSE, FALSE, NULL);
            done[w] = CreateEventA(NULL, FALSE, FALSE, NULL);
            ctx[w].start_ev = start[w];
            ctx[w].done_ev = done[w];
            ctx[w].iters = ITERS;
            th[w] = CreateThread(NULL, 0, job_worker, &ctx[w], 0, NULL);
        }
        double t0 = now_ms();
        for (int i = 0; i < ITERS; i++) {
            for (int w = 0; w < W; w++) SetEvent(start[w]);
            WaitForMultipleObjects(W, done, TRUE, INFINITE);
        }
        WaitForMultipleObjects(W, th, TRUE, INFINITE);
        double dt = now_ms() - t0;
        fprintf(out, "job_barrier_4w: %d barriers in %.2f ms (%.2f us/barrier, %.0f barriers/s)\n",
                ITERS, dt, (dt * 1000.0) / ITERS, ITERS / (dt / 1000.0));
        fflush(out);
        for (int w = 0; w < W; w++) {
            CloseHandle(th[w]);
            CloseHandle(start[w]);
            CloseHandle(done[w]);
        }
    }

    /* 4. 4-thread contended Kernel Mutex */
    {
        const int W = 4;
        const int ITERS = 1000;
        HANDLE mtx = CreateMutexA(NULL, FALSE, NULL);
        volatile LONG counter = 0;
        mtx_ctx ctx = { mtx, ITERS, &counter };
        HANDLE th[4];
        double t0 = now_ms();
        for (int w = 0; w < W; w++) th[w] = CreateThread(NULL, 0, mtx_worker, &ctx, 0, NULL);
        WaitForMultipleObjects(W, th, TRUE, INFINITE);
        double dt = now_ms() - t0;
        fprintf(out, "kernel_mutex_4t: %ld ops in %.2f ms (%.2f us/op, %.0f ops/s)\n",
                (long)counter, dt, (dt * 1000.0) / counter, counter / (dt / 1000.0));
        fflush(out);
        for (int w = 0; w < W; w++) CloseHandle(th[w]);
        CloseHandle(mtx);
    }

    /* 5. 4-thread contended CRITICAL_SECTION */
    {
        const int W = 4;
        const int ITERS = 10000;
        CRITICAL_SECTION cs;
        InitializeCriticalSection(&cs);
        volatile LONG counter = 0;
        cs_ctx ctx = { &cs, ITERS, &counter };
        HANDLE th[4];
        double t0 = now_ms();
        for (int w = 0; w < W; w++) th[w] = CreateThread(NULL, 0, cs_worker, &ctx, 0, NULL);
        WaitForMultipleObjects(W, th, TRUE, INFINITE);
        double dt = now_ms() - t0;
        fprintf(out, "critsec_4t: %ld ops in %.2f ms (%.2f us/op, %.0f ops/s)\n",
                (long)counter, dt, (dt * 1000.0) / counter, counter / (dt / 1000.0));
        fflush(out);
        for (int w = 0; w < W; w++) CloseHandle(th[w]);
        DeleteCriticalSection(&cs);
    }

    fprintf(out, "RESULT PASS\n");
    fflush(out);
    if (out != stdout) fclose(out);
    return 0;
}
