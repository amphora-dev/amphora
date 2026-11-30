/*
 * Wine dnsapi + iphlpapi DNS + ws2_32 getaddrinfo verification program
 * (64-bit ARM64EC and 32-bit WoW64).
 *
 * Usage: dnstest64.exe [--offline] [--log <path>]
 */
#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <windns.h>
#include <iphlpapi.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int g_fails = 0;

static void check(int cond, const char *name, const char *detail)
{
    if (cond) {
        printf("PASS %s: %s\n", name, detail);
    } else {
        g_fails++;
        printf("FAIL %s: %s\n", name, detail);
    }
    fflush(stdout);
}

static void format_ipv4(DWORD ip_net, char *out, size_t cap)
{
    const unsigned char *b = (const unsigned char *)&ip_net;
    snprintf(out, cap, "%u.%u.%u.%u", b[0], b[1], b[2], b[3]);
}

int main(int argc, char **argv)
{
    int offline = 0;
    const char *log_path = NULL;
    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--offline") == 0) {
            offline = 1;
        } else if (strcmp(argv[i], "--log") == 0 && i + 1 < argc) {
            log_path = argv[++i];
        }
    }
    if (log_path) {
        FILE *f = freopen(log_path, "w", stdout);
        (void)f;
    }

    printf("dnstest starting (ptr=%zu, offline=%d)\n", sizeof(void *) * 8, offline);
    fflush(stdout);

    /* 1. DnsQueryConfig(DnsConfigDnsServerList) */
    DWORD first_v4 = 0;
    {
        DWORD len = 0;
        DNS_STATUS st = DnsQueryConfig(DnsConfigDnsServerList, 0, NULL, NULL, NULL, &len);
        char msg[256];
        if (st == ERROR_SUCCESS && len >= sizeof(DWORD)) {
            IP4_ARRAY *arr = (IP4_ARRAY *)calloc(1, len);
            st = DnsQueryConfig(DnsConfigDnsServerList, 0, NULL, NULL, arr, &len);
            if (st == ERROR_SUCCESS && arr->AddrCount > 0 && arr->AddrArray[0] != 0) {
                char ip[32];
                first_v4 = arr->AddrArray[0];
                format_ipv4(first_v4, ip, sizeof(ip));
                snprintf(msg, sizeof(msg), "count=%lu first=%s", (unsigned long)arr->AddrCount, ip);
                check(1, "dns_config_v4", msg);
            } else {
                snprintf(msg, sizeof(msg), "st=%ld count=%lu", (long)st, arr ? (unsigned long)arr->AddrCount : 0UL);
                check(0, "dns_config_v4", msg);
            }
            free(arr);
        } else {
            snprintf(msg, sizeof(msg), "size query st=%ld len=%lu", (long)st, (unsigned long)len);
            check(0, "dns_config_v4", msg);
        }
    }

    /* 2. DnsQueryConfig(DnsConfigHostName_A) */
    {
        char host[256] = "";
        DWORD len = sizeof(host);
        DNS_STATUS st = DnsQueryConfig(DnsConfigHostName_A, 0, NULL, NULL, host, &len);
        char msg[280];
        snprintf(msg, sizeof(msg), "st=%ld host='%s'", (long)st, host);
        check(st == ERROR_SUCCESS && host[0] != '\0', "dns_config_hostname", msg);
    }

    /* 3. iphlpapi GetNetworkParams() */
    {
        ULONG sz = 0;
        DWORD err = GetNetworkParams(NULL, &sz);
        char msg[256];
        if (err == ERROR_BUFFER_OVERFLOW && sz >= sizeof(FIXED_INFO)) {
            FIXED_INFO *fi = (FIXED_INFO *)calloc(1, sz);
            err = GetNetworkParams(fi, &sz);
            const char *dns = fi->DnsServerList.IpAddress.String;
            snprintf(msg, sizeof(msg), "err=%lu first='%s'", (unsigned long)err, dns);
            check(err == ERROR_SUCCESS && dns[0] != '\0', "iphlpapi_network_params", msg);
            free(fi);
        } else {
            snprintf(msg, sizeof(msg), "size query err=%lu sz=%lu", (unsigned long)err, (unsigned long)sz);
            check(0, "iphlpapi_network_params", msg);
        }
    }

    /* 4. iphlpapi GetAdaptersAddresses() */
    {
        ULONG sz = 16384;
        IP_ADAPTER_ADDRESSES *buf = (IP_ADAPTER_ADDRESSES *)calloc(1, sz);
        ULONG err = GetAdaptersAddresses(AF_UNSPEC, 0, NULL, buf, &sz);
        if (err == ERROR_BUFFER_OVERFLOW) {
            free(buf);
            buf = (IP_ADAPTER_ADDRESSES *)calloc(1, sz);
            err = GetAdaptersAddresses(AF_UNSPEC, 0, NULL, buf, &sz);
        }
        int adapters = 0, with_dns = 0;
        if (err == ERROR_SUCCESS) {
            for (IP_ADAPTER_ADDRESSES *a = buf; a; a = a->Next) {
                adapters++;
                if (a->FirstDnsServerAddress) with_dns++;
            }
        }
        char msg[128];
        snprintf(msg, sizeof(msg), "err=%lu adapters=%d with_dns=%d", (unsigned long)err, adapters, with_dns);
        check(err == ERROR_SUCCESS && with_dns > 0, "iphlpapi_adapters_dns", msg);
        free(buf);
    }

    if (!offline) {
        /* 5. DnsQuery_A UDP A record */
        {
            DNS_RECORDA *rec = NULL;
            DNS_STATUS st = DnsQuery_A("example.com", DNS_TYPE_A, DNS_QUERY_STANDARD, NULL, &rec, NULL);
            int found = 0;
            char ip[32] = "";
            if (st == ERROR_SUCCESS && rec) {
                for (DNS_RECORDA *r = rec; r; r = r->pNext) {
                    if (r->wType == DNS_TYPE_A && r->Data.A.IpAddress != 0) {
                        format_ipv4(r->Data.A.IpAddress, ip, sizeof(ip));
                        found++;
                        break;
                    }
                }
                DnsRecordListFree(rec, DnsFreeRecordList);
            }
            char msg[128];
            snprintf(msg, sizeof(msg), "st=%ld found=%d ip=%s", (long)st, found, ip);
            check(st == ERROR_SUCCESS && found > 0, "dns_query_a_udp", msg);
        }

        /* 5b. DnsQuery_W UDP A record (UTF-16 path) */
        {
            DNS_RECORDW *rec = NULL;
            DNS_STATUS st = DnsQuery_W(L"example.com", DNS_TYPE_A, DNS_QUERY_STANDARD, NULL, (PDNS_RECORD *)&rec, NULL);
            int found = 0;
            if (st == ERROR_SUCCESS && rec) {
                for (DNS_RECORDW *r = rec; r; r = r->pNext) {
                    if (r->wType == DNS_TYPE_A && r->Data.A.IpAddress != 0) found++;
                }
                DnsRecordListFree(rec, DnsFreeRecordList);
            }
            char msg[128];
            snprintf(msg, sizeof(msg), "st=%ld found=%d", (long)st, found);
            check(st == ERROR_SUCCESS && found > 0, "dns_query_w_udp", msg);
        }

        /* 6. DnsQuery_A NS record (non-A wire parsing) */
        {
            DNS_RECORDA *rec = NULL;
            DNS_STATUS st = DnsQuery_A("example.com", DNS_TYPE_NS, DNS_QUERY_STANDARD, NULL, &rec, NULL);
            int found = 0;
            char ns[128] = "";
            if (st == ERROR_SUCCESS && rec) {
                for (DNS_RECORDA *r = rec; r; r = r->pNext) {
                    if (r->wType == DNS_TYPE_NS && r->Data.NS.pNameHost) {
                        snprintf(ns, sizeof(ns), "%s", r->Data.NS.pNameHost);
                        found++;
                        break;
                    }
                }
                DnsRecordListFree(rec, DnsFreeRecordList);
            }
            char msg[256];
            snprintf(msg, sizeof(msg), "st=%ld found=%d ns=%s", (long)st, found, ns);
            check(st == ERROR_SUCCESS && found > 0, "dns_query_ns", msg);
        }

        /* 7. DnsQuery_A TCP-only A record */
        {
            DNS_RECORDA *rec = NULL;
            DNS_STATUS st = DnsQuery_A("example.com", DNS_TYPE_A, DNS_QUERY_USE_TCP_ONLY, NULL, &rec, NULL);
            int found = 0;
            char ip[32] = "";
            if (st == ERROR_SUCCESS && rec) {
                for (DNS_RECORDA *r = rec; r; r = r->pNext) {
                    if (r->wType == DNS_TYPE_A && r->Data.A.IpAddress != 0) {
                        format_ipv4(r->Data.A.IpAddress, ip, sizeof(ip));
                        found++;
                        break;
                    }
                }
                DnsRecordListFree(rec, DnsFreeRecordList);
            }
            char msg[128];
            snprintf(msg, sizeof(msg), "st=%ld found=%d ip=%s", (long)st, found, ip);
            check(st == ERROR_SUCCESS && found > 0, "dns_query_a_tcp", msg);
        }

        /* 8. DnsQuery_A NXDOMAIN -> DNS_ERROR_RCODE_NAME_ERROR (9003) */
        {
            DNS_RECORDA *rec = NULL;
            DNS_STATUS st = DnsQuery_A(
                "does-not-exist-amphora-test.invalid",
                DNS_TYPE_A,
                DNS_QUERY_STANDARD | DNS_QUERY_NO_NETBT,
                NULL,
                &rec,
                NULL);
            if (rec) DnsRecordListFree(rec, DnsFreeRecordList);
            char msg[128];
            snprintf(msg, sizeof(msg), "st=%ld (want %ld)", (long)st, (long)DNS_ERROR_RCODE_NAME_ERROR);
            check(st == DNS_ERROR_RCODE_NAME_ERROR, "dns_query_nxdomain", msg);
        }

        /* 9. DnsQuery_A explicit IP4_ARRAY server list */
        if (first_v4 != 0) {
            IP4_ARRAY srv;
            srv.AddrCount = 1;
            srv.AddrArray[0] = first_v4;
            DNS_RECORDA *rec = NULL;
            DNS_STATUS st = DnsQuery_A("example.com", DNS_TYPE_A, DNS_QUERY_STANDARD, &srv, &rec, NULL);
            int found = 0;
            if (st == ERROR_SUCCESS && rec) {
                for (DNS_RECORDA *r = rec; r; r = r->pNext) {
                    if (r->wType == DNS_TYPE_A && r->Data.A.IpAddress != 0) found++;
                }
                DnsRecordListFree(rec, DnsFreeRecordList);
            }
            char msg[128];
            snprintf(msg, sizeof(msg), "st=%ld found=%d", (long)st, found);
            check(st == ERROR_SUCCESS && found > 0, "dns_query_explicit_server", msg);
        }

        /* 10. ws2_32 getaddrinfo without AI_CANONNAME: check ai_canonname */
        {
            WSADATA wsa;
            WSAStartup(MAKEWORD(2, 2), &wsa);
            struct addrinfo hints, *res = NULL;
            memset(&hints, 0, sizeof(hints));
            hints.ai_family = AF_INET;
            hints.ai_socktype = SOCK_STREAM;
            int rc = getaddrinfo("example.com", "80", &hints, &res);
            const char *canon = (rc == 0 && res && res->ai_canonname) ? res->ai_canonname : "(null)";
            char msg[256];
            snprintf(msg, sizeof(msg), "rc=%d ai_canonname=%s", rc, canon);
            check(rc == 0 && res != NULL && res->ai_canonname == NULL, "ws2_getaddrinfo_no_canonname", msg);
            if (res) freeaddrinfo(res);
            WSACleanup();
        }
    }

    printf("RESULT %s (fails=%d)\n", g_fails == 0 ? "PASS" : "FAIL", g_fails);
    fflush(stdout);
    return g_fails ? 1 : 0;
}
