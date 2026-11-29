/*
 * Amphora TLS / crypto test: exercises Wine bcrypt (AES-256-CBC via GnuTLS)
 * and WinHTTP HTTPS (schannel -> GnuTLS + crypt32 Android CA store).
 *
 * Cross-compile with llvm-mingw:
 *   x86_64-w64-mingw32-clang -O2 -Wall -o tlstest64.exe tlstest.c -lbcrypt -lwinhttp
 */
#include <windows.h>
#include <bcrypt.h>
#include <winhttp.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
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

static int test_bcrypt_aes(void)
{
    BCRYPT_ALG_HANDLE alg = NULL;
    BCRYPT_KEY_HANDLE key = NULL;
    static const BYTE raw_key[32] = {
        0x00,0x01,0x02,0x03,0x04,0x05,0x06,0x07,0x08,0x09,0x0a,0x0b,0x0c,0x0d,0x0e,0x0f,
        0x10,0x11,0x12,0x13,0x14,0x15,0x16,0x17,0x18,0x19,0x1a,0x1b,0x1c,0x1d,0x1e,0x1f
    };
    BYTE iv_enc[16] = {1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16};
    BYTE iv_dec[16];
    const char *plain = "Amphora GnuTLS AES-256-CBC roundtrip!";
    BYTE cipher[128], out[128];
    ULONG cipher_len = 0, out_len = 0;
    NTSTATUS st;
    int ok = 0;

    memcpy(iv_dec, iv_enc, sizeof(iv_enc));

    st = BCryptOpenAlgorithmProvider(&alg, BCRYPT_AES_ALGORITHM, NULL, 0);
    if (st != 0) { logf_line("FAIL bcrypt_aes: OpenAlgorithmProvider st=0x%08lx\n", (unsigned long)st); goto done; }

    st = BCryptSetProperty(alg, BCRYPT_CHAINING_MODE, (PUCHAR)BCRYPT_CHAIN_MODE_CBC,
                           sizeof(BCRYPT_CHAIN_MODE_CBC), 0);
    if (st != 0) { logf_line("FAIL bcrypt_aes: SetProperty(CBC) st=0x%08lx\n", (unsigned long)st); goto done; }

    st = BCryptGenerateSymmetricKey(alg, &key, NULL, 0, (PUCHAR)raw_key, sizeof(raw_key), 0);
    if (st != 0) { logf_line("FAIL bcrypt_aes: GenerateSymmetricKey st=0x%08lx\n", (unsigned long)st); goto done; }

    st = BCryptEncrypt(key, (PUCHAR)plain, (ULONG)strlen(plain), NULL,
                       iv_enc, sizeof(iv_enc), cipher, sizeof(cipher), &cipher_len, BCRYPT_BLOCK_PADDING);
    if (st != 0 || cipher_len == 0) { logf_line("FAIL bcrypt_aes: Encrypt st=0x%08lx len=%lu\n", (unsigned long)st, (unsigned long)cipher_len); goto done; }

    st = BCryptDecrypt(key, cipher, cipher_len, NULL,
                       iv_dec, sizeof(iv_dec), out, sizeof(out), &out_len, BCRYPT_BLOCK_PADDING);
    if (st != 0 || out_len != strlen(plain) || memcmp(out, plain, out_len) != 0)
    {
        logf_line("FAIL bcrypt_aes: Decrypt st=0x%08lx out_len=%lu\n", (unsigned long)st, (unsigned long)out_len);
        goto done;
    }

    logf_line("PASS bcrypt_aes: AES-256-CBC encrypt/decrypt (%lu -> %lu -> %lu bytes)\n",
              (unsigned long)strlen(plain), (unsigned long)cipher_len, (unsigned long)out_len);
    ok = 1;

done:
    if (key) BCryptDestroyKey(key);
    if (alg) BCryptCloseAlgorithmProvider(alg, 0);
    return ok;
}

static int test_winhttp_https(void)
{
    HINTERNET hSession = NULL, hConnect = NULL, hRequest = NULL;
    DWORD status = 0, status_size = sizeof(status);
    int ok = 0;

    hSession = WinHttpOpen(L"Amphora-TLSTest/1.0", WINHTTP_ACCESS_TYPE_NO_PROXY,
                           WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    if (!hSession) { logf_line("FAIL winhttp_https: WinHttpOpen err=%lu\n", GetLastError()); goto done; }

    WinHttpSetTimeouts(hSession, 5000, 5000, 5000, 5000);

    hConnect = WinHttpConnect(hSession, L"example.com", INTERNET_DEFAULT_HTTPS_PORT, 0);
    if (!hConnect) { logf_line("FAIL winhttp_https: WinHttpConnect err=%lu\n", GetLastError()); goto done; }

    hRequest = WinHttpOpenRequest(hConnect, L"HEAD", L"/", NULL, WINHTTP_NO_REFERER,
                                  WINHTTP_DEFAULT_ACCEPT_TYPES, WINHTTP_FLAG_SECURE);
    if (!hRequest) { logf_line("FAIL winhttp_https: WinHttpOpenRequest err=%lu\n", GetLastError()); goto done; }

    if (!WinHttpSendRequest(hRequest, WINHTTP_NO_ADDITIONAL_HEADERS, 0,
                            WINHTTP_NO_REQUEST_DATA, 0, 0, 0))
    {
        logf_line("FAIL winhttp_https: WinHttpSendRequest err=%lu\n", GetLastError());
        goto done;
    }

    if (!WinHttpReceiveResponse(hRequest, NULL))
    {
        logf_line("FAIL winhttp_https: WinHttpReceiveResponse err=%lu\n", GetLastError());
        goto done;
    }

    if (!WinHttpQueryHeaders(hRequest, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
                             WINHTTP_HEADER_NAME_BY_INDEX, &status, &status_size, WINHTTP_NO_HEADER_INDEX))
    {
        logf_line("FAIL winhttp_https: WinHttpQueryHeaders err=%lu\n", GetLastError());
        goto done;
    }

    if (status < 200 || status >= 400)
    {
        logf_line("FAIL winhttp_https: HTTP status=%lu\n", (unsigned long)status);
        goto done;
    }

    logf_line("PASS winhttp_https: https://example.com/ HTTP %lu (TLS verified)\n", (unsigned long)status);
    ok = 1;

done:
    if (hRequest) WinHttpCloseHandle(hRequest);
    if (hConnect) WinHttpCloseHandle(hConnect);
    if (hSession) WinHttpCloseHandle(hSession);
    return ok;
}

int main(int argc, char **argv)
{
    int offline = 0;
    for (int i = 1; i < argc; i++)
    {
        if (!strcmp(argv[i], "--log") && i + 1 < argc)
            g_log = fopen(argv[++i], "w");
        else if (!strcmp(argv[i], "--offline"))
            offline = 1;
    }

    int fails = 0;
    if (!test_bcrypt_aes()) fails++;
    if (!offline && !test_winhttp_https()) fails++;

    logf_line("RESULT %s (fails=%d)\n", fails == 0 ? "PASS" : "FAIL", fails);
    if (g_log) fclose(g_log);
    return fails == 0 ? 0 : 1;
}
