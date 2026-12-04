/*
 * ArchiveTune (2026)
 * Minimal self-contained ABI header for lexiforest/curl-impersonate (v2.3.x / libcurl 8.x).
 * Loaded dynamically at runtime via dlopen / LoadLibraryW so the bridge compiles cleanly
 * without system libcurl-dev headers or platform-specific import libraries.
 */
#pragma once

#include <stddef.h>
#include <stdint.h>

typedef void CURL;
typedef int CURLcode;
typedef struct curl_slist curl_slist_t;

typedef size_t (*curl_write_callback_fn)(void *contents, size_t size, size_t nmemb, void *userp);

/* Option type bases (stable libcurl ABI) */
#define AT_CURLOPTTYPE_LONG          0
#define AT_CURLOPTTYPE_OBJECTPOINT   10000
#define AT_CURLOPTTYPE_FUNCTIONPOINT 20000
#define AT_CURLOPTTYPE_OFF_T         30000

/* Object/string options */
#define AT_CURLOPT_WRITEDATA         (AT_CURLOPTTYPE_OBJECTPOINT + 1)
#define AT_CURLOPT_URL               (AT_CURLOPTTYPE_OBJECTPOINT + 2)
#define AT_CURLOPT_POSTFIELDS        (AT_CURLOPTTYPE_OBJECTPOINT + 15)
#define AT_CURLOPT_HTTPHEADER        (AT_CURLOPTTYPE_OBJECTPOINT + 23)
#define AT_CURLOPT_HEADERDATA        (AT_CURLOPTTYPE_OBJECTPOINT + 29)
#define AT_CURLOPT_COOKIEFILE        (AT_CURLOPTTYPE_OBJECTPOINT + 31)
#define AT_CURLOPT_CAINFO            (AT_CURLOPTTYPE_OBJECTPOINT + 65)
#define AT_CURLOPT_COOKIEJAR         (AT_CURLOPTTYPE_OBJECTPOINT + 82)
#define AT_CURLOPT_CAPATH            (AT_CURLOPTTYPE_OBJECTPOINT + 97)
#define AT_CURLOPT_ACCEPT_ENCODING   (AT_CURLOPTTYPE_OBJECTPOINT + 102)
#define AT_CURLOPT_CUSTOMREQUEST     (AT_CURLOPTTYPE_OBJECTPOINT + 189)

/* Callback options */
#define AT_CURLOPT_WRITEFUNCTION     (AT_CURLOPTTYPE_FUNCTIONPOINT + 11)
#define AT_CURLOPT_HEADERFUNCTION    (AT_CURLOPTTYPE_FUNCTIONPOINT + 79)

/* Long/values options */
#define AT_CURLOPT_NOBODY            (AT_CURLOPTTYPE_LONG + 44)
#define AT_CURLOPT_POST              (AT_CURLOPTTYPE_LONG + 47)
#define AT_CURLOPT_FOLLOWLOCATION    (AT_CURLOPTTYPE_LONG + 52)
#define AT_CURLOPT_POSTFIELDSIZE     (AT_CURLOPTTYPE_LONG + 60)
#define AT_CURLOPT_SSL_VERIFYPEER    (AT_CURLOPTTYPE_LONG + 64)
#define AT_CURLOPT_MAXREDIRS         (AT_CURLOPTTYPE_LONG + 68)
#define AT_CURLOPT_HTTPGET           (AT_CURLOPTTYPE_LONG + 80)
#define AT_CURLOPT_SSL_VERIFYHOST    (AT_CURLOPTTYPE_LONG + 81)
#define AT_CURLOPT_NOSIGNAL          (AT_CURLOPTTYPE_LONG + 99)
#define AT_CURLOPT_TIMEOUT_MS        (AT_CURLOPTTYPE_LONG + 155)
#define AT_CURLOPT_CONNECTTIMEOUT_MS (AT_CURLOPTTYPE_LONG + 156)
#define AT_CURLOPT_SSL_OPTIONS       (AT_CURLOPTTYPE_LONG + 216)

/* SSL options flags */
#define AT_CURLSSLOPT_NATIVE_CA      (1L << 4)

/* Info constants */
#define AT_CURLINFO_STRING           0x100000
#define AT_CURLINFO_LONG             0x200000
#define AT_CURLINFO_EFFECTIVE_URL    (AT_CURLINFO_STRING + 1)
#define AT_CURLINFO_RESPONSE_CODE    (AT_CURLINFO_LONG + 2)

/* Global init */
#define AT_CURL_GLOBAL_ALL           3L

/* Function pointer table resolved dynamically from libcurl-impersonate */
typedef CURLcode     (*fn_curl_global_init)(long flags);
typedef CURL*        (*fn_curl_easy_init)(void);
typedef void         (*fn_curl_easy_cleanup)(CURL *curl);
typedef void         (*fn_curl_easy_reset)(CURL *curl);
typedef CURLcode     (*fn_curl_easy_setopt)(CURL *curl, int option, ...);
typedef CURLcode     (*fn_curl_easy_perform)(CURL *curl);
typedef CURLcode     (*fn_curl_easy_getinfo)(CURL *curl, int info, ...);
typedef const char*  (*fn_curl_easy_strerror)(CURLcode code);
typedef CURLcode     (*fn_curl_easy_impersonate)(CURL *curl, const char *target, int default_headers);
typedef curl_slist_t* (*fn_curl_slist_append)(curl_slist_t *list, const char *str);
typedef void         (*fn_curl_slist_free_all)(curl_slist_t *list);
typedef char*        (*fn_curl_version)(void);
