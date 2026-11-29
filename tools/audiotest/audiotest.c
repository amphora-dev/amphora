/*
 * Amphora audio test: exercises WASAPI (shared polling, shared event-driven,
 * exclusive 16-bit PCM, ISimpleAudioVolume) and DirectSound (44.1 kHz s16).
 *
 * Cross-compile with llvm-mingw:
 *   x86_64-w64-mingw32-clang -O2 -o audiotest64.exe audiotest.c -lole32 -ldsound -luuid -lm
 *   i686-w64-mingw32-clang   -O2 -o audiotest32.exe audiotest.c -lole32 -ldsound -luuid -lm
 */
#define COBJMACROS
#define INITGUID
#include <windows.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <audiopolicy.h>
#include <dsound.h>
#include <mmsystem.h>
#include <math.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static FILE *g_log = NULL;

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

static void fill_sine_f32(float *dst, UINT32 frames, UINT32 channels, UINT32 rate, double *phase, double freq, float amp)
{
    const double step = 2.0 * 3.14159265358979323846 * freq / (double)rate;
    for (UINT32 i = 0; i < frames; i++)
    {
        float v = (float)(sin(*phase) * amp);
        *phase += step;
        for (UINT32 c = 0; c < channels; c++)
            dst[i * channels + c] = v;
    }
}

static void fill_sine_s16(int16_t *dst, UINT32 frames, UINT32 channels, UINT32 rate, double *phase, double freq, float amp)
{
    const double step = 2.0 * 3.14159265358979323846 * freq / (double)rate;
    for (UINT32 i = 0; i < frames; i++)
    {
        int16_t v = (int16_t)(sin(*phase) * 32767.0 * amp);
        *phase += step;
        for (UINT32 c = 0; c < channels; c++)
            dst[i * channels + c] = v;
    }
}

static int test_wasapi_shared(IMMDevice *dev, BOOL event_driven, double seconds, double tone_hz)
{
    const char *label = event_driven ? "wasapi_shared_event" : "wasapi_shared_poll";
    IAudioClient *client = NULL;
    IAudioRenderClient *render = NULL;
    IAudioClock *clock = NULL;
    ISimpleAudioVolume *vol = NULL;
    WAVEFORMATEX *mix = NULL;
    HANDLE ev = NULL;
    UINT32 buf_frames = 0;
    UINT64 freq = 0, pos0 = 0, pos1 = 0, prev_pos = 0;
    REFERENCE_TIME def_period = 0, min_period = 0;
    DWORD flags = event_driven ? AUDCLNT_STREAMFLAGS_EVENTCALLBACK : 0;
    HRESULT hr;
    int ok = 0;

    hr = IMMDevice_Activate(dev, &IID_IAudioClient, CLSCTX_ALL, NULL, (void **)&client);
    if (FAILED(hr)) { logf_line("FAIL %s: Activate hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetMixFormat(client, &mix);
    if (FAILED(hr)) { logf_line("FAIL %s: GetMixFormat hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetDevicePeriod(client, &def_period, &min_period);
    if (FAILED(hr)) { logf_line("FAIL %s: GetDevicePeriod hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    logf_line("INFO %s: mix rate=%lu ch=%u bits=%u tag=0x%x def=%lldus min=%lldus\n",
              label, (unsigned long)mix->nSamplesPerSec, (unsigned)mix->nChannels,
              (unsigned)mix->wBitsPerSample, (unsigned)mix->wFormatTag,
              (long long)(def_period / 10), (long long)(min_period / 10));

    hr = IAudioClient_Initialize(client, AUDCLNT_SHAREMODE_SHARED, flags, 1000000 /* 100ms */, 0, mix, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: Initialize hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    if (event_driven)
    {
        ev = CreateEventW(NULL, FALSE, FALSE, NULL);
        hr = IAudioClient_SetEventHandle(client, ev);
        if (FAILED(hr)) { logf_line("FAIL %s: SetEventHandle hr=0x%08lx\n", label, (unsigned long)hr); goto done; }
    }

    hr = IAudioClient_GetBufferSize(client, &buf_frames);
    if (FAILED(hr) || buf_frames == 0) { logf_line("FAIL %s: GetBufferSize=%u hr=0x%08lx\n", label, buf_frames, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetService(client, &IID_IAudioRenderClient, (void **)&render);
    if (FAILED(hr)) { logf_line("FAIL %s: GetService(Render) hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetService(client, &IID_IAudioClock, (void **)&clock);
    if (FAILED(hr)) { logf_line("FAIL %s: GetService(Clock) hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClock_GetFrequency(clock, &freq);
    if (FAILED(hr) || freq == 0) { logf_line("FAIL %s: GetFrequency=%llu hr=0x%08lx\n", label, (unsigned long long)freq, (unsigned long)hr); goto done; }

    if (SUCCEEDED(IAudioClient_GetService(client, &IID_ISimpleAudioVolume, (void **)&vol)))
    {
        ISimpleAudioVolume_SetMasterVolume(vol, 0.25f, NULL);
    }

    /* Pre-fill buffer before Start */
    double phase = 0.0;
    BYTE *data = NULL;
    hr = IAudioRenderClient_GetBuffer(render, buf_frames, &data);
    if (FAILED(hr)) { logf_line("FAIL %s: prefill GetBuffer hr=0x%08lx\n", label, (unsigned long)hr); goto done; }
    if (mix->wBitsPerSample == 32)
        fill_sine_f32((float *)data, buf_frames, mix->nChannels, mix->nSamplesPerSec, &phase, tone_hz, 0.15f);
    else
        memset(data, 0, buf_frames * mix->nBlockAlign);
    hr = IAudioRenderClient_ReleaseBuffer(render, buf_frames, 0);
    if (FAILED(hr)) { logf_line("FAIL %s: prefill ReleaseBuffer hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    IAudioClock_GetPosition(clock, &pos0, NULL);
    prev_pos = pos0;

    hr = IAudioClient_Start(client);
    if (FAILED(hr)) { logf_line("FAIL %s: Start hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    DWORD start_ms = GetTickCount();
    DWORD target_ms = (DWORD)(seconds * 1000.0);
    int events_fired = 0;
    int mono_violations = 0;
    UINT64 total_written = buf_frames;

    while ((GetTickCount() - start_ms) < target_ms)
    {
        if (event_driven)
        {
            DWORD w = WaitForSingleObject(ev, 200);
            if (w == WAIT_OBJECT_0) events_fired++;
        }
        else
        {
            Sleep(10);
        }

        UINT32 pad = 0;
        hr = IAudioClient_GetCurrentPadding(client, &pad);
        if (FAILED(hr)) { logf_line("FAIL %s: GetCurrentPadding hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

        UINT32 avail = (pad < buf_frames) ? (buf_frames - pad) : 0;
        if (avail > 0)
        {
            hr = IAudioRenderClient_GetBuffer(render, avail, &data);
            if (SUCCEEDED(hr) && data)
            {
                if (mix->wBitsPerSample == 32)
                    fill_sine_f32((float *)data, avail, mix->nChannels, mix->nSamplesPerSec, &phase, tone_hz, 0.15f);
                else
                    memset(data, 0, avail * mix->nBlockAlign);
                IAudioRenderClient_ReleaseBuffer(render, avail, 0);
                total_written += avail;
            }
        }

        UINT64 cur = 0;
        if (SUCCEEDED(IAudioClock_GetPosition(clock, &cur, NULL)))
        {
            if (cur < prev_pos) mono_violations++;
            prev_pos = cur;
        }
    }

    IAudioClock_GetPosition(clock, &pos1, NULL);
    IAudioClient_Stop(client);
    hr = IAudioClient_Reset(client);
    if (FAILED(hr))
    {
        logf_line("FAIL %s: Reset hr=0x%08lx\n", label, (unsigned long)hr);
        goto done;
    }
    {
        UINT32 pad_after_reset = 99999;
        hr = IAudioClient_GetCurrentPadding(client, &pad_after_reset);
        if (FAILED(hr) || pad_after_reset != 0)
        {
            logf_line("FAIL %s: padding after Reset=%u hr=0x%08lx\n", label, pad_after_reset, (unsigned long)hr);
            goto done;
        }
    }

    double played_sec = (double)(pos1 - pos0) / (double)freq;
    if (mono_violations > 0)
    {
        logf_line("FAIL %s: non-monotonic position (%d violations)\n", label, mono_violations);
        goto done;
    }
    if (event_driven && events_fired < 5)
    {
        logf_line("FAIL %s: too few event callbacks (%d)\n", label, events_fired);
        goto done;
    }
    if (played_sec < seconds * 0.35)
    {
        logf_line("FAIL %s: position barely moved (played=%.3fs expected~%.2fs written=%llu)\n",
                  label, played_sec, seconds, (unsigned long long)total_written);
        goto done;
    }

    logf_line("PASS %s: played=%.3fs written=%llu events=%d buf=%u\n",
              label, played_sec, (unsigned long long)total_written, events_fired, buf_frames);
    ok = 1;

done:
    if (vol) ISimpleAudioVolume_Release(vol);
    if (clock) IAudioClock_Release(clock);
    if (render) IAudioRenderClient_Release(render);
    if (client) IAudioClient_Release(client);
    if (mix) CoTaskMemFree(mix);
    if (ev) CloseHandle(ev);
    return ok;
}

static int test_wasapi_exclusive_s16(IMMDevice *dev, double seconds)
{
    const char *label = "wasapi_exclusive_s16";
    IAudioClient *client = NULL;
    IAudioRenderClient *render = NULL;
    IAudioClock *clock = NULL;
    WAVEFORMATEX fmt;
    UINT32 buf_frames = 0;
    UINT64 freq = 0, pos0 = 0, pos1 = 0;
    HRESULT hr;
    int ok = 0;

    memset(&fmt, 0, sizeof(fmt));
    fmt.wFormatTag = WAVE_FORMAT_PCM;
    fmt.nChannels = 2;
    fmt.nSamplesPerSec = 48000;
    fmt.wBitsPerSample = 16;
    fmt.nBlockAlign = fmt.nChannels * (fmt.wBitsPerSample / 8);
    fmt.nAvgBytesPerSec = fmt.nSamplesPerSec * fmt.nBlockAlign;

    hr = IMMDevice_Activate(dev, &IID_IAudioClient, CLSCTX_ALL, NULL, (void **)&client);
    if (FAILED(hr)) { logf_line("FAIL %s: Activate hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_IsFormatSupported(client, AUDCLNT_SHAREMODE_EXCLUSIVE, &fmt, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: IsFormatSupported hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_Initialize(client, AUDCLNT_SHAREMODE_EXCLUSIVE, 0, 400000 /* 40ms */, 100000 /* 10ms */, &fmt, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: Initialize hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetBufferSize(client, &buf_frames);
    if (FAILED(hr) || buf_frames == 0) { logf_line("FAIL %s: GetBufferSize=%u\n", label, buf_frames); goto done; }

    hr = IAudioClient_GetService(client, &IID_IAudioRenderClient, (void **)&render);
    if (FAILED(hr)) { logf_line("FAIL %s: GetService(Render) hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetService(client, &IID_IAudioClock, (void **)&clock);
    if (FAILED(hr)) { logf_line("FAIL %s: GetService(Clock) hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    IAudioClock_GetFrequency(clock, &freq);
    IAudioClock_GetPosition(clock, &pos0, NULL);

    double phase = 0.0;
    BYTE *data = NULL;
    if (SUCCEEDED(IAudioRenderClient_GetBuffer(render, buf_frames, &data)))
    {
        fill_sine_s16((int16_t *)data, buf_frames, fmt.nChannels, fmt.nSamplesPerSec, &phase, 523.25, 0.12f);
        IAudioRenderClient_ReleaseBuffer(render, buf_frames, 0);
    }

    hr = IAudioClient_Start(client);
    if (FAILED(hr)) { logf_line("FAIL %s: Start hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    DWORD start_ms = GetTickCount();
    DWORD target_ms = (DWORD)(seconds * 1000.0);
    while ((GetTickCount() - start_ms) < target_ms)
    {
        Sleep(10);
        UINT32 pad = 0;
        if (SUCCEEDED(IAudioClient_GetCurrentPadding(client, &pad)) && pad < buf_frames)
        {
            UINT32 avail = buf_frames - pad;
            if (SUCCEEDED(IAudioRenderClient_GetBuffer(render, avail, &data)) && data)
            {
                fill_sine_s16((int16_t *)data, avail, fmt.nChannels, fmt.nSamplesPerSec, &phase, 523.25, 0.12f);
                IAudioRenderClient_ReleaseBuffer(render, avail, 0);
            }
        }
    }

    IAudioClock_GetPosition(clock, &pos1, NULL);
    IAudioClient_Stop(client);
    hr = IAudioClient_Reset(client);
    if (FAILED(hr))
    {
        logf_line("FAIL %s: Reset hr=0x%08lx\n", label, (unsigned long)hr);
        goto done;
    }
    {
        UINT32 pad_after_reset = 99999;
        hr = IAudioClient_GetCurrentPadding(client, &pad_after_reset);
        if (FAILED(hr) || pad_after_reset != 0)
        {
            logf_line("FAIL %s: padding after Reset=%u hr=0x%08lx\n", label, pad_after_reset, (unsigned long)hr);
            goto done;
        }
    }

    double played_sec = freq ? (double)(pos1 - pos0) / (double)freq : 0.0;
    if (played_sec < seconds * 0.35)
    {
        logf_line("FAIL %s: played=%.3fs expected~%.2fs\n", label, played_sec, seconds);
        goto done;
    }

    logf_line("PASS %s: played=%.3fs buf=%u freq=%llu\n", label, played_sec, buf_frames, (unsigned long long)freq);
    ok = 1;

done:
    if (clock) IAudioClock_Release(clock);
    if (render) IAudioRenderClient_Release(render);
    if (client) IAudioClient_Release(client);
    return ok;
}

static int test_wasapi_exclusive_pcm_bits(IMMDevice *dev, WORD bits, double seconds)
{
    char label[48];
    snprintf(label, sizeof(label), "wasapi_exclusive_pcm%u", (unsigned)bits);
    IAudioClient *client = NULL;
    IAudioRenderClient *render = NULL;
    IAudioClock *clock = NULL;
    WAVEFORMATEX fmt;
    UINT32 buf_frames = 0;
    UINT64 freq = 0, pos0 = 0, pos1 = 0;
    HRESULT hr;
    int ok = 0;

    memset(&fmt, 0, sizeof(fmt));
    fmt.wFormatTag = WAVE_FORMAT_PCM;
    fmt.nChannels = 2;
    fmt.nSamplesPerSec = 48000;
    fmt.wBitsPerSample = bits;
    fmt.nBlockAlign = fmt.nChannels * (bits / 8);
    fmt.nAvgBytesPerSec = fmt.nSamplesPerSec * fmt.nBlockAlign;

    hr = IMMDevice_Activate(dev, &IID_IAudioClient, CLSCTX_ALL, NULL, (void **)&client);
    if (FAILED(hr)) { logf_line("FAIL %s: Activate hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_IsFormatSupported(client, AUDCLNT_SHAREMODE_EXCLUSIVE, &fmt, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: IsFormatSupported hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_Initialize(client, AUDCLNT_SHAREMODE_EXCLUSIVE, 0, 400000, 100000, &fmt, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: Initialize hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetBufferSize(client, &buf_frames);
    if (FAILED(hr) || buf_frames == 0) { logf_line("FAIL %s: GetBufferSize=%u\n", label, buf_frames); goto done; }

    hr = IAudioClient_GetService(client, &IID_IAudioRenderClient, (void **)&render);
    if (FAILED(hr)) { logf_line("FAIL %s: GetService(Render) hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IAudioClient_GetService(client, &IID_IAudioClock, (void **)&clock);
    if (FAILED(hr)) { logf_line("FAIL %s: GetService(Clock) hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    IAudioClock_GetFrequency(clock, &freq);
    IAudioClock_GetPosition(clock, &pos0, NULL);

    BYTE *data = NULL;
    if (SUCCEEDED(IAudioRenderClient_GetBuffer(render, buf_frames, &data)) && data)
    {
        memset(data, bits == 8 ? 0x80 : 0x00, buf_frames * fmt.nBlockAlign);
        IAudioRenderClient_ReleaseBuffer(render, buf_frames, 0);
    }

    hr = IAudioClient_Start(client);
    if (FAILED(hr)) { logf_line("FAIL %s: Start hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    DWORD start_ms = GetTickCount();
    DWORD target_ms = (DWORD)(seconds * 1000.0);
    while ((GetTickCount() - start_ms) < target_ms)
    {
        Sleep(10);
        UINT32 pad = 0;
        if (SUCCEEDED(IAudioClient_GetCurrentPadding(client, &pad)) && pad < buf_frames)
        {
            UINT32 avail = buf_frames - pad;
            if (SUCCEEDED(IAudioRenderClient_GetBuffer(render, avail, &data)) && data)
            {
                memset(data, bits == 8 ? 0x80 : 0x00, avail * fmt.nBlockAlign);
                IAudioRenderClient_ReleaseBuffer(render, avail, 0);
            }
        }
    }

    IAudioClock_GetPosition(clock, &pos1, NULL);
    IAudioClient_Stop(client);
    hr = IAudioClient_Reset(client);
    if (FAILED(hr)) { logf_line("FAIL %s: Reset hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    double played_sec = freq ? (double)(pos1 - pos0) / (double)freq : 0.0;
    if (played_sec < seconds * 0.25)
    {
        logf_line("FAIL %s: played=%.3fs expected~%.2fs\n", label, played_sec, seconds);
        goto done;
    }

    logf_line("PASS %s: played=%.3fs buf=%u\n", label, played_sec, buf_frames);
    ok = 1;

done:
    if (clock) IAudioClock_Release(clock);
    if (render) IAudioRenderClient_Release(render);
    if (client) IAudioClient_Release(client);
    return ok;
}

static int test_dsound_44100(double seconds)
{
    const char *label = "dsound_44100_s16";
    IDirectSound8 *ds = NULL;
    IDirectSoundBuffer *buf = NULL;
    WAVEFORMATEX fmt;
    DSBUFFERDESC desc;
    HRESULT hr;
    int ok = 0;

    hr = DirectSoundCreate8(NULL, &ds, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: DirectSoundCreate8 hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    hr = IDirectSound8_SetCooperativeLevel(ds, GetDesktopWindow(), DSSCL_NORMAL);
    if (FAILED(hr)) { logf_line("FAIL %s: SetCooperativeLevel hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    memset(&fmt, 0, sizeof(fmt));
    fmt.wFormatTag = WAVE_FORMAT_PCM;
    fmt.nChannels = 2;
    fmt.nSamplesPerSec = 44100;
    fmt.wBitsPerSample = 16;
    fmt.nBlockAlign = 4;
    fmt.nAvgBytesPerSec = 44100 * 4;

    DWORD buf_bytes = fmt.nAvgBytesPerSec; /* 1s looping buffer */
    memset(&desc, 0, sizeof(desc));
    desc.dwSize = sizeof(desc);
    desc.dwFlags = DSBCAPS_GLOBALFOCUS | DSBCAPS_CTRLVOLUME;
    desc.dwBufferBytes = buf_bytes;
    desc.lpwfxFormat = &fmt;

    hr = IDirectSound8_CreateSoundBuffer(ds, &desc, &buf, NULL);
    if (FAILED(hr)) { logf_line("FAIL %s: CreateSoundBuffer hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    void *ptr1 = NULL, *ptr2 = NULL;
    DWORD len1 = 0, len2 = 0;
    hr = IDirectSoundBuffer_Lock(buf, 0, buf_bytes, &ptr1, &len1, &ptr2, &len2, 0);
    if (FAILED(hr)) { logf_line("FAIL %s: Lock hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    double phase = 0.0;
    fill_sine_s16((int16_t *)ptr1, len1 / 4, 2, 44100, &phase, 659.25, 0.12f);
    IDirectSoundBuffer_Unlock(buf, ptr1, len1, ptr2, len2);

    DWORD play0 = 0, play1 = 0;
    IDirectSoundBuffer_GetCurrentPosition(buf, &play0, NULL);

    hr = IDirectSoundBuffer_Play(buf, 0, 0, DSBPLAY_LOOPING);
    if (FAILED(hr)) { logf_line("FAIL %s: Play hr=0x%08lx\n", label, (unsigned long)hr); goto done; }

    Sleep((DWORD)(seconds * 1000.0));
    IDirectSoundBuffer_GetCurrentPosition(buf, &play1, NULL);
    IDirectSoundBuffer_Stop(buf);

    DWORD delta = (play1 >= play0) ? (play1 - play0) : (buf_bytes - play0 + play1);
    double played_sec = (double)delta / (double)fmt.nAvgBytesPerSec;
    if (played_sec < seconds * 0.30)
    {
        logf_line("FAIL %s: play cursor moved too little (played=%.3fs delta=%lu)\n",
                  label, played_sec, (unsigned long)delta);
        goto done;
    }

    logf_line("PASS %s: played=%.3fs delta=%lu bytes\n", label, played_sec, (unsigned long)delta);
    ok = 1;

done:
    if (buf) IDirectSoundBuffer_Release(buf);
    if (ds) IDirectSound8_Release(ds);
    return ok;
}

static int test_winmm_devices(void)
{
    UINT wave_out = waveOutGetNumDevs();
    UINT midi_out = midiOutGetNumDevs();
    UINT midi_in = midiInGetNumDevs();
    UINT aux_devs = auxGetNumDevs();
    if (wave_out == 0)
    {
        logf_line("FAIL winmm_devices: waveOutGetNumDevs=0\n");
        return 0;
    }
    logf_line("PASS winmm_devices: waveOut=%u midiOut=%u midiIn=%u aux=%u\n",
              wave_out, midi_out, midi_in, aux_devs);
    return 1;
}

int main(int argc, char **argv)
{
    const char *log_path = NULL;
    double seconds = 0.45;
    double tone_hz = 440.0;
    BOOL hold_only = FALSE;

    for (int i = 1; i < argc; i++)
    {
        if (!strcmp(argv[i], "--log") && i + 1 < argc)
            log_path = argv[++i];
        else if (!strcmp(argv[i], "--seconds") && i + 1 < argc)
            seconds = atof(argv[++i]);
        else if (!strcmp(argv[i], "--tone") && i + 1 < argc)
            tone_hz = atof(argv[++i]);
        else if (!strcmp(argv[i], "--hold"))
            hold_only = TRUE;
    }

    if (log_path)
        g_log = fopen(log_path, "w");

    logf_line("audiotest arch=%s seconds=%.2f\n", sizeof(void *) == 8 ? "x86_64" : "i386", seconds);

    HRESULT hr = CoInitializeEx(NULL, COINIT_MULTITHREADED);
    if (FAILED(hr))
    {
        logf_line("FAIL init: CoInitializeEx hr=0x%08lx\n", (unsigned long)hr);
        if (g_log) fclose(g_log);
        return 1;
    }

    IMMDeviceEnumerator *enumerator = NULL;
    IMMDevice *dev = NULL;
    int fails = 0;

    hr = CoCreateInstance(&CLSID_MMDeviceEnumerator, NULL, CLSCTX_ALL,
                          &IID_IMMDeviceEnumerator, (void **)&enumerator);
    if (FAILED(hr))
    {
        logf_line("FAIL enum: CoCreateInstance hr=0x%08lx\n", (unsigned long)hr);
        fails++;
        goto done;
    }

    hr = IMMDeviceEnumerator_GetDefaultAudioEndpoint(enumerator, eRender, eConsole, &dev);
    if (FAILED(hr))
    {
        logf_line("FAIL enum: GetDefaultAudioEndpoint hr=0x%08lx\n", (unsigned long)hr);
        fails++;
        goto done;
    }

    logf_line("PASS enum: default render endpoint acquired\n");

    if (hold_only)
    {
        if (!test_wasapi_shared(dev, TRUE, seconds, tone_hz)) fails++;
    }
    else
    {
        if (!test_wasapi_shared(dev, FALSE, seconds, 440.0)) fails++;
        if (!test_wasapi_shared(dev, TRUE, seconds, 493.88)) fails++;
        if (!test_wasapi_exclusive_s16(dev, seconds)) fails++;
        if (!test_wasapi_exclusive_pcm_bits(dev, 8, 0.20)) fails++;
        if (!test_wasapi_exclusive_pcm_bits(dev, 24, 0.20)) fails++;
        if (!test_wasapi_exclusive_pcm_bits(dev, 32, 0.20)) fails++;
        if (!test_dsound_44100(seconds)) fails++;
        if (!test_winmm_devices()) fails++;
    }

done:
    if (dev) IMMDevice_Release(dev);
    if (enumerator) IMMDeviceEnumerator_Release(enumerator);
    CoUninitialize();

    logf_line("RESULT %s (fails=%d)\n", fails == 0 ? "PASS" : "FAIL", fails);
    if (g_log) fclose(g_log);
    return fails == 0 ? 0 : 1;
}
