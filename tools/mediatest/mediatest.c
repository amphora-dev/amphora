/*
 * mediatest.c — Windows Media Foundation (winedmo + winegstreamer) and
 * wmvcore (asfdemux + gst-libav) decoding test for Amphora (64-bit & 32-bit).
 *
 * Looks for sample clips next to the executable (or in a directory passed via
 * --dir <path>):
 *   - h264_aac.mp4 : MP4 (H.264 video + AAC audio) via IMFSourceReader
 *   - wmv_wma.wmv  : ASF/WMV (WMV2 video + WMAv2 audio) via IMFSourceReader
 *                    and wmvcore.dll WMCreateSyncReader
 *   - test.mp3     : MP3 audio via IMFSourceReader
 *
 * Exits 0 on full PASS, 1 on any failure.
 */
#define COBJMACROS
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <objbase.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mfreadwrite.h>
#include <mferror.h>
#include <wmsdkidl.h>
#include <math.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int g_pass = 0;
static int g_fail = 0;
static FILE *g_log = NULL;

static void log_line(const char *fmt, ...)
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

static void check(int ok, const char *name, const char *detail)
{
    if (ok)
    {
        g_pass++;
        log_line("PASS %-34s %s\n", name, detail ? detail : "");
    }
    else
    {
        g_fail++;
        log_line("FAIL %-34s %s\n", name, detail ? detail : "");
    }
}

static void join_path_w(wchar_t *dst, size_t cap, const wchar_t *dir, const wchar_t *file)
{
    _snwprintf(dst, cap, L"%ls\\%ls", dir, file);
    dst[cap - 1] = 0;
}

static void test_mf_source_reader(const wchar_t *dir, const wchar_t *filename,
        const char *tag, int expect_video, int expect_audio)
{
    wchar_t path[MAX_PATH];
    IMFSourceReader *reader = NULL;
    IMFMediaType *req_type = NULL;
    IMFMediaType *cur_type = NULL;
    HRESULT hr;
    char msg[256];

    join_path_w(path, MAX_PATH, dir, filename);

    hr = MFCreateSourceReaderFromURL(path, NULL, &reader);
    snprintf(msg, sizeof(msg), "hr=0x%08lx", (unsigned long)hr);
    {
        char label[64];
        snprintf(label, sizeof(label), "%s.open", tag);
        check(SUCCEEDED(hr) && reader != NULL, label, msg);
    }
    if (FAILED(hr) || !reader)
        return;

    if (expect_video)
    {
        UINT32 w = 0, h = 0;
        int frames = 0;
        uint8_t min_px = 255, max_px = 0;
        uint64_t nonzero_bytes = 0;

        hr = MFCreateMediaType(&req_type);
        if (SUCCEEDED(hr))
        {
            IMFMediaType_SetGUID(req_type, &MF_MT_MAJOR_TYPE, &MFMediaType_Video);
            IMFMediaType_SetGUID(req_type, &MF_MT_SUBTYPE, &MFVideoFormat_NV12);
            hr = IMFSourceReader_SetCurrentMediaType(reader, MF_SOURCE_READER_FIRST_VIDEO_STREAM, NULL, req_type);
            IMFMediaType_Release(req_type);
            req_type = NULL;
        }
        {
            char label[64];
            snprintf(label, sizeof(label), "%s.video.set_nv12", tag);
            snprintf(msg, sizeof(msg), "hr=0x%08lx", (unsigned long)hr);
            check(SUCCEEDED(hr), label, msg);
        }

        if (SUCCEEDED(hr))
        {
            if (SUCCEEDED(IMFSourceReader_GetCurrentMediaType(reader, MF_SOURCE_READER_FIRST_VIDEO_STREAM, &cur_type)))
            {
                UINT64 packed = 0;
                if (SUCCEEDED(IMFMediaType_GetUINT64(cur_type, &MF_MT_FRAME_SIZE, &packed)))
                {
                    w = (UINT32)(packed >> 32);
                    h = (UINT32)(packed & 0xffffffffu);
                }
                IMFMediaType_Release(cur_type);
                cur_type = NULL;
            }

            while (frames < 20)
            {
                DWORD flags = 0;
                LONGLONG ts = 0;
                IMFSample *sample = NULL;
                hr = IMFSourceReader_ReadSample(reader, MF_SOURCE_READER_FIRST_VIDEO_STREAM, 0, NULL, &flags, &ts, &sample);
                if (FAILED(hr))
                    break;
                if (flags & MF_SOURCE_READERF_ENDOFSTREAM)
                {
                    if (sample) IMFSample_Release(sample);
                    break;
                }
                if (sample)
                {
                    IMFMediaBuffer *buf = NULL;
                    if (SUCCEEDED(IMFSample_ConvertToContiguousBuffer(sample, &buf)) && buf)
                    {
                        BYTE *data = NULL;
                        DWORD len = 0;
                        if (SUCCEEDED(IMFMediaBuffer_Lock(buf, &data, NULL, &len)) && data && len > 0)
                        {
                            DWORD step = len > 4096 ? len / 4096 : 1;
                            for (DWORD i = 0; i < len; i += step)
                            {
                                uint8_t v = data[i];
                                if (v != 0) nonzero_bytes++;
                                if (v < min_px) min_px = v;
                                if (v > max_px) max_px = v;
                            }
                            IMFMediaBuffer_Unlock(buf);
                        }
                        IMFMediaBuffer_Release(buf);
                    }
                    IMFSample_Release(sample);
                    frames++;
                }
            }

            {
                char label[64];
                snprintf(label, sizeof(label), "%s.video.decode", tag);
                snprintf(msg, sizeof(msg), "%ux%u frames=%d range=[%u,%u] nz=%llu",
                        (unsigned)w, (unsigned)h, frames, (unsigned)min_px, (unsigned)max_px,
                        (unsigned long long)nonzero_bytes);
                check(w >= 64 && h >= 64 && frames >= 10 && nonzero_bytes > 0 && (max_px - min_px) >= 16,
                        label, msg);
            }
        }
    }

    if (expect_audio)
    {
        int buffers = 0;
        uint64_t total_samples = 0;
        double sum_sq = 0.0;
        UINT32 rate = 0, ch = 0, bits = 0;

        hr = MFCreateMediaType(&req_type);
        if (SUCCEEDED(hr))
        {
            IMFMediaType_SetGUID(req_type, &MF_MT_MAJOR_TYPE, &MFMediaType_Audio);
            IMFMediaType_SetGUID(req_type, &MF_MT_SUBTYPE, &MFAudioFormat_PCM);
            IMFMediaType_SetUINT32(req_type, &MF_MT_AUDIO_BITS_PER_SAMPLE, 16);
            hr = IMFSourceReader_SetCurrentMediaType(reader, MF_SOURCE_READER_FIRST_AUDIO_STREAM, NULL, req_type);
            IMFMediaType_Release(req_type);
            req_type = NULL;
        }
        {
            char label[64];
            snprintf(label, sizeof(label), "%s.audio.set_pcm", tag);
            snprintf(msg, sizeof(msg), "hr=0x%08lx", (unsigned long)hr);
            check(SUCCEEDED(hr), label, msg);
        }

        if (SUCCEEDED(hr))
        {
            if (SUCCEEDED(IMFSourceReader_GetCurrentMediaType(reader, MF_SOURCE_READER_FIRST_AUDIO_STREAM, &cur_type)))
            {
                IMFMediaType_GetUINT32(cur_type, &MF_MT_AUDIO_SAMPLES_PER_SECOND, &rate);
                IMFMediaType_GetUINT32(cur_type, &MF_MT_AUDIO_NUM_CHANNELS, &ch);
                IMFMediaType_GetUINT32(cur_type, &MF_MT_AUDIO_BITS_PER_SAMPLE, &bits);
                IMFMediaType_Release(cur_type);
                cur_type = NULL;
            }

            while (buffers < 40 && total_samples < 48000)
            {
                DWORD flags = 0;
                LONGLONG ts = 0;
                IMFSample *sample = NULL;
                hr = IMFSourceReader_ReadSample(reader, MF_SOURCE_READER_FIRST_AUDIO_STREAM, 0, NULL, &flags, &ts, &sample);
                if (FAILED(hr))
                    break;
                if (flags & MF_SOURCE_READERF_ENDOFSTREAM)
                {
                    if (sample) IMFSample_Release(sample);
                    break;
                }
                if (sample)
                {
                    IMFMediaBuffer *buf = NULL;
                    if (SUCCEEDED(IMFSample_ConvertToContiguousBuffer(sample, &buf)) && buf)
                    {
                        BYTE *data = NULL;
                        DWORD len = 0;
                        if (SUCCEEDED(IMFMediaBuffer_Lock(buf, &data, NULL, &len)) && data && len >= 2)
                        {
                            const int16_t *pcm = (const int16_t *)data;
                            DWORD count = len / 2;
                            for (DWORD i = 0; i < count; i++)
                            {
                                double s = (double)pcm[i];
                                sum_sq += s * s;
                            }
                            total_samples += count;
                            IMFMediaBuffer_Unlock(buf);
                        }
                        IMFMediaBuffer_Release(buf);
                    }
                    IMFSample_Release(sample);
                    buffers++;
                }
            }

            double rms = total_samples > 0 ? sqrt(sum_sq / (double)total_samples) : 0.0;
            {
                char label[64];
                snprintf(label, sizeof(label), "%s.audio.decode", tag);
                snprintf(msg, sizeof(msg), "%uHz %uch %ub buffers=%d samples=%llu rms=%.1f",
                        (unsigned)rate, (unsigned)ch, (unsigned)bits, buffers,
                        (unsigned long long)total_samples, rms);
                check(rate >= 8000 && ch >= 1 && total_samples >= 4000 && rms > 500.0, label, msg);
            }
        }
    }

    IMFSourceReader_Release(reader);
}

typedef HRESULT (WINAPI *PFN_WMCreateSyncReader)(IUnknown *, DWORD, IWMSyncReader **);

static void test_wmvcore_sync_reader(const wchar_t *dir, const wchar_t *filename)
{
    wchar_t path[MAX_PATH];
    HMODULE mod;
    PFN_WMCreateSyncReader pWMCreateSyncReader;
    IWMSyncReader *reader = NULL;
    DWORD outputs = 0;
    HRESULT hr;
    char msg[256];

    mod = LoadLibraryW(L"wmvcore.dll");
    pWMCreateSyncReader = mod ? (PFN_WMCreateSyncReader)GetProcAddress(mod, "WMCreateSyncReader") : NULL;
    check(pWMCreateSyncReader != NULL, "wmvcore.load", mod ? "WMCreateSyncReader ok" : "LoadLibrary failed");
    if (!pWMCreateSyncReader)
    {
        if (mod) FreeLibrary(mod);
        return;
    }

    hr = pWMCreateSyncReader(NULL, 0, &reader);
    snprintf(msg, sizeof(msg), "hr=0x%08lx", (unsigned long)hr);
    check(SUCCEEDED(hr) && reader != NULL, "wmvcore.create", msg);
    if (FAILED(hr) || !reader)
    {
        FreeLibrary(mod);
        return;
    }

    join_path_w(path, MAX_PATH, dir, filename);
    hr = IWMSyncReader_Open(reader, path);
    snprintf(msg, sizeof(msg), "hr=0x%08lx", (unsigned long)hr);
    check(SUCCEEDED(hr), "wmvcore.open", msg);
    if (SUCCEEDED(hr))
    {
        int samples = 0;
        uint64_t out_bytes[2] = {0, 0};
        hr = IWMSyncReader_GetOutputCount(reader, &outputs);
        snprintf(msg, sizeof(msg), "hr=0x%08lx outputs=%lu", (unsigned long)hr, (unsigned long)outputs);
        check(SUCCEEDED(hr) && outputs >= 2, "wmvcore.outputs", msg);

        while (samples < 40)
        {
            INSSBuffer *buf = NULL;
            QWORD sample_time = 0, sample_dur = 0;
            DWORD flags = 0, out_num = 0;
            WORD stream_num = 0;
            hr = IWMSyncReader_GetNextSample(reader, 0, &buf, &sample_time, &sample_dur, &flags, &out_num, &stream_num);
            if (FAILED(hr))
                break;
            if (buf)
            {
                BYTE *ptr = NULL;
                DWORD len = 0;
                if (SUCCEEDED(INSSBuffer_GetBufferAndLength(buf, &ptr, &len)) && ptr && len > 0)
                {
                    if (out_num < 2)
                        out_bytes[out_num] += len;
                }
                INSSBuffer_Release(buf);
                samples++;
            }
        }
        snprintf(msg, sizeof(msg), "samples=%d out0=%llu out1=%llu",
                samples, (unsigned long long)out_bytes[0], (unsigned long long)out_bytes[1]);
        check(samples >= 20 && out_bytes[0] > 4096 && out_bytes[1] > 4096, "wmvcore.decode", msg);
        IWMSyncReader_Close(reader);
    }
    IWMSyncReader_Release(reader);
    FreeLibrary(mod);
}

int main(int argc, char **argv)
{
    wchar_t dir[MAX_PATH];
    const char *dir_arg = NULL;
    const char *log_path = NULL;
    HRESULT com_hr, hr;
    int i;

    for (i = 1; i < argc; i++)
    {
        if (!strcmp(argv[i], "--log") && i + 1 < argc)
            log_path = argv[++i];
        else if (!strcmp(argv[i], "--dir") && i + 1 < argc)
            dir_arg = argv[++i];
    }

    if (log_path)
        g_log = fopen(log_path, "wb");

    log_line("mediatest (%u-bit)\n", (unsigned)(sizeof(void *) * 8));

    if (dir_arg)
    {
        MultiByteToWideChar(CP_UTF8, 0, dir_arg, -1, dir, MAX_PATH);
    }
    else
    {
        wchar_t *slash;
        GetModuleFileNameW(NULL, dir, MAX_PATH);
        slash = wcsrchr(dir, L'\\');
        if (slash) *slash = 0;
    }

    com_hr = CoInitializeEx(NULL, COINIT_MULTITHREADED);
    check(SUCCEEDED(com_hr), "com.init", "");

    hr = MFStartup(MF_VERSION, MFSTARTUP_FULL);
    {
        char msg[64];
        snprintf(msg, sizeof(msg), "hr=0x%08lx", (unsigned long)hr);
        check(SUCCEEDED(hr), "mf.startup", msg);
    }

    if (SUCCEEDED(hr))
    {
        test_mf_source_reader(dir, L"h264_aac.mp4", "mp4_h264_aac", 1, 1);
        test_mf_source_reader(dir, L"wmv_wma.wmv", "wmv_wmv2", 1, 0);
        test_mf_source_reader(dir, L"test.mp3", "mp3_audio", 0, 1);
        test_wmvcore_sync_reader(dir, L"wmv_wma.wmv");
        MFShutdown();
    }

    if (SUCCEEDED(com_hr))
        CoUninitialize();

    log_line("RESULT %s (pass=%d fail=%d)\n", g_fail == 0 ? "PASS" : "FAIL", g_pass, g_fail);
    if (g_log)
        fclose(g_log);
    return g_fail == 0 ? 0 : 1;
}
