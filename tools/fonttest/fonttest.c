/*
 * Amphora font & locale test:
 * - Verifies ANSI codepage matches expected locale (e.g. --expect-acp 936 for zh_CN)
 * - Verifies bundled Liberation + static NotoSansCJK-Regular.ttc exist in C:\windows\Fonts
 * - Verifies GDI resolves core Latin + CJK font replacements with non-missing glyph indices
 */
#include <windows.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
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

static void check_file(const char *label, const WCHAR *path)
{
    DWORD attr = GetFileAttributesW(path);
    if (attr == INVALID_FILE_ATTRIBUTES || (attr & FILE_ATTRIBUTE_DIRECTORY))
    {
        g_fails++;
        logf_line("FAIL %s: missing (err=%lu)\n", label, (unsigned long)GetLastError());
    }
    else
    {
        logf_line("PASS %s: present\n", label);
    }
}

static void check_font_glyphs(HDC hdc, const WCHAR *req_face, const char *label, const WCHAR *sample)
{
    LOGFONTW lf;
    memset(&lf, 0, sizeof(lf));
    lf.lfHeight = -24;
    lf.lfWeight = FW_NORMAL;
    lf.lfCharSet = DEFAULT_CHARSET;
    wcsncpy(lf.lfFaceName, req_face, LF_FACESIZE - 1);

    HFONT font = CreateFontIndirectW(&lf);
    if (!font)
    {
        g_fails++;
        logf_line("FAIL %s: CreateFontIndirectW failed\n", label);
        return;
    }

    HGDIOBJ old = SelectObject(hdc, font);
    WCHAR actual[LF_FACESIZE] = {0};
    GetTextFaceW(hdc, LF_FACESIZE, actual);

    int len = (int)wcslen(sample);
    WORD indices[64] = {0};
    DWORD n = GetGlyphIndicesW(hdc, sample, len, indices, GGI_MARK_NONEXISTING_GLYPHS);
    SIZE sz = {0, 0};
    GetTextExtentPoint32W(hdc, sample, len, &sz);

    SelectObject(hdc, old);
    DeleteObject(font);

    int missing = 0;
    if (n == GDI_ERROR)
    {
        missing = len;
    }
    else
    {
        for (int i = 0; i < len; i++)
        {
            if (indices[i] == 0xFFFF || indices[i] == 0) missing++;
        }
    }

    char actual_utf8[128] = {0};
    WideCharToMultiByte(CP_UTF8, 0, actual, -1, actual_utf8, sizeof(actual_utf8) - 1, NULL, NULL);

    if (actual[0] == 0 || missing > 0 || sz.cx <= 0 || sz.cy <= 0)
    {
        g_fails++;
        logf_line("FAIL %s: resolved='%s' missing=%d/%d extent=%ldx%ld\n",
                  label, actual_utf8, missing, len, (long)sz.cx, (long)sz.cy);
    }
    else
    {
        logf_line("PASS %s: resolved='%s' glyphs=%d/%d extent=%ldx%ld\n",
                  label, actual_utf8, len - missing, len, (long)sz.cx, (long)sz.cy);
    }
}

int main(int argc, char **argv)
{
    UINT expect_acp = 0;
    for (int i = 1; i < argc; i++)
    {
        if (!strcmp(argv[i], "--log") && i + 1 < argc)
            g_log = fopen(argv[++i], "w");
        else if (!strcmp(argv[i], "--expect-acp") && i + 1 < argc)
            expect_acp = (UINT)atoi(argv[++i]);
    }

    UINT acp = GetACP();
    if (expect_acp != 0 && acp != expect_acp)
    {
        g_fails++;
        logf_line("FAIL acp: got %u expected %u\n", acp, expect_acp);
    }
    else
    {
        logf_line("PASS acp: %u\n", acp);
    }

    check_file("font_cjk_ttc", L"C:\\windows\\Fonts\\NotoSansCJK-Regular.ttc");
    check_file("font_arial", L"C:\\windows\\Fonts\\arial.ttf");
    check_file("font_georgia", L"C:\\windows\\Fonts\\georgia.ttf");

    HDC hdc = CreateCompatibleDC(NULL);
    if (!hdc)
    {
        g_fails++;
        logf_line("FAIL hdc: CreateCompatibleDC failed\n");
    }
    else
    {
        /* Latin core replacements */
        check_font_glyphs(hdc, L"Arial", "face_arial", L"Amphora 12345");
        check_font_glyphs(hdc, L"Georgia", "face_georgia", L"Amphora Serif");
        /* CJK SC / TC / JP / KR glyphs via static NotoSansCJK-Regular.ttc */
        static const WCHAR cjk_sc[] = { 0x7b80, 0x4f53, 0x4e2d, 0x6587, 0x6e38, 0x620f, 0 }; /* 简体中文游戏 */
        static const WCHAR cjk_jp[] = { 0x65e5, 0x672c, 0x8a9e, 0x30c6, 0x30b9, 0x30c8, 0 }; /* 日本語テスト */
        static const WCHAR cjk_kr[] = { 0xd55c, 0xad6d, 0xc5b4, 0xd14c, 0xc2a4, 0xd2b8, 0 }; /* 한국어테스트 */
        check_font_glyphs(hdc, L"Microsoft YaHei", "face_yahei_sc", cjk_sc);
        check_font_glyphs(hdc, L"SimSun", "face_simsun_sc", cjk_sc);
        check_font_glyphs(hdc, L"Meiryo", "face_meiryo_jp", cjk_jp);
        check_font_glyphs(hdc, L"Malgun Gothic", "face_malgun_kr", cjk_kr);
        DeleteDC(hdc);
    }

    logf_line("RESULT %s (fails=%d)\n", g_fails == 0 ? "PASS" : "FAIL", g_fails);
    if (g_log) fclose(g_log);
    return g_fails == 0 ? 0 : 1;
}
