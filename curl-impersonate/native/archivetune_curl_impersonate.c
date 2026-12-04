/*
 * ArchiveTune (2026)
 * Portable flat-C bridge for lexiforest/curl-impersonate (Linux x64 / Windows x64).
 *
 * Designed specifically for JNA NativeLibrary + Function.invoke under GraalVM Native Image:
 *   - No JNA Structure/Union or Callback trampolines.
 *   - Dynamically loads libcurl-impersonate from an explicit path and verifies
 *     curl_easy_impersonate is exported (never silently falls back to system libcurl).
 *   - Per-session CURL* handle and lock (concurrent sessions execute in parallel).
 *   - Enforces TLS verification and a hard response-size ceiling.
 */
#define _CRT_SECURE_NO_WARNINGS
#include "curl_impersonate_abi.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(_WIN32)
  #define WIN32_LEAN_AND_MEAN
  #include <windows.h>
  #define AT_EXPORT __declspec(dllexport)
  typedef HMODULE at_dl_handle;
  typedef CRITICAL_SECTION at_mutex_t;
  static void at_mutex_init(at_mutex_t *m) { InitializeCriticalSection(m); }
  static void at_mutex_destroy(at_mutex_t *m) { DeleteCriticalSection(m); }
  static void at_mutex_lock(at_mutex_t *m) { EnterCriticalSection(m); }
  static void at_mutex_unlock(at_mutex_t *m) { LeaveCriticalSection(m); }
#else
  #include <dlfcn.h>
  #include <pthread.h>
  #include <sys/stat.h>
  #define AT_EXPORT __attribute__((visibility("default")))
  typedef void* at_dl_handle;
  typedef pthread_mutex_t at_mutex_t;
  static void at_mutex_init(at_mutex_t *m) { pthread_mutex_init(m, NULL); }
  static void at_mutex_destroy(at_mutex_t *m) { pthread_mutex_destroy(m); }
  static void at_mutex_lock(at_mutex_t *m) { pthread_mutex_lock(m); }
  static void at_mutex_unlock(at_mutex_t *m) { pthread_mutex_unlock(m); }
#endif

#define AT_CURL_ABI_VERSION 1
#define AT_ERR_NONE         0
#define AT_ERR_INVALID_ARG -1
#define AT_ERR_NOT_INIT    -2
#define AT_ERR_IMPERSONATE -3
#define AT_ERR_TOO_LARGE   -4
#define AT_ERR_PERFORM     -5
#define AT_ERR_OOM         -6

typedef struct {
    int initialized;
    at_dl_handle dl;
    fn_curl_global_init      global_init;
    fn_curl_easy_init        easy_init;
    fn_curl_easy_cleanup     easy_cleanup;
    fn_curl_easy_reset       easy_reset;
    fn_curl_easy_setopt      easy_setopt;
    fn_curl_easy_perform     easy_perform;
    fn_curl_easy_getinfo     easy_getinfo;
    fn_curl_easy_strerror    easy_strerror;
    fn_curl_easy_impersonate easy_impersonate;
    fn_curl_slist_append     slist_append;
    fn_curl_slist_free_all   slist_free_all;
    fn_curl_version          version;
} AtCurlApi;

static AtCurlApi g_api = {0};

#if defined(_WIN32)
static INIT_ONCE g_init_lock_once = INIT_ONCE_STATIC_INIT;
static at_mutex_t g_init_mutex;
static BOOL CALLBACK init_global_mutex_cb(PINIT_ONCE once, PVOID param, PVOID *ctx) {
    (void)once; (void)param; (void)ctx;
    at_mutex_init(&g_init_mutex);
    return TRUE;
}
static void lock_global_init(void) {
    InitOnceExecuteOnce(&g_init_lock_once, init_global_mutex_cb, NULL, NULL);
    at_mutex_lock(&g_init_mutex);
}
static void unlock_global_init(void) {
    at_mutex_unlock(&g_init_mutex);
}
#else
static pthread_mutex_t g_init_mutex = PTHREAD_MUTEX_INITIALIZER;
static void lock_global_init(void) { pthread_mutex_lock(&g_init_mutex); }
static void unlock_global_init(void) { pthread_mutex_unlock(&g_init_mutex); }
#endif

typedef struct {
    uint8_t *data;
    size_t len;
    size_t cap;
    size_t max_bytes;
    int overflowed;
    int oom;
} AtBuffer;

static void buf_reset(AtBuffer *b, size_t max_bytes) {
    b->len = 0;
    b->max_bytes = max_bytes;
    b->overflowed = 0;
    b->oom = 0;
    if (b->data && b->cap > 0) {
        b->data[0] = '\0';
    }
}

static void buf_free(AtBuffer *b) {
    free(b->data);
    b->data = NULL;
    b->len = 0;
    b->cap = 0;
}

static int buf_append(AtBuffer *b, const void *src, size_t n) {
    if (n == 0) return 1;
    if (b->max_bytes > 0 && (n > b->max_bytes || b->len > b->max_bytes - n)) {
        b->overflowed = 1;
        return 0;
    }
    size_t needed = b->len + n + 1;
    if (needed > b->cap) {
        size_t new_cap = b->cap == 0 ? 4096 : b->cap * 2;
        while (new_cap < needed) {
            if (new_cap > (SIZE_MAX / 2)) {
                new_cap = needed;
                break;
            }
            new_cap *= 2;
        }
        uint8_t *grown = (uint8_t *)realloc(b->data, new_cap);
        if (!grown) {
            b->oom = 1;
            return 0;
        }
        b->data = grown;
        b->cap = new_cap;
    }
    memcpy(b->data + b->len, src, n);
    b->len += n;
    b->data[b->len] = '\0';
    return 1;
}

typedef struct {
    at_mutex_t lock;
    CURL *easy;
    char *cookie_file;
    char *ca_bundle_path;
    int32_t last_status;
    AtBuffer body;
    AtBuffer headers;
    char final_url[4096];
    char last_error[512];
} AtCurlSession;

static char *dup_str_or_null(const char *s) {
    if (!s || s[0] == '\0') return NULL;
    size_t n = strlen(s);
    char *out = (char *)malloc(n + 1);
    if (!out) return NULL;
    memcpy(out, s, n + 1);
    return out;
}

static void set_str(char *dst, size_t dst_size, const char *src) {
    if (!dst || dst_size == 0) return;
    if (!src) {
        dst[0] = '\0';
        return;
    }
    snprintf(dst, dst_size, "%s", src);
}

static size_t write_cb(void *contents, size_t size, size_t nmemb, void *userp) {
    AtBuffer *buf = (AtBuffer *)userp;
    if (!buf || !contents) return 0;
    if (size > 0 && nmemb > SIZE_MAX / size) return 0;
    size_t total = size * nmemb;
    if (!buf_append(buf, contents, total)) {
        return 0; /* triggers CURLE_WRITE_ERROR */
    }
    return total;
}

static size_t header_cb(void *contents, size_t size, size_t nmemb, void *userp) {
    AtBuffer *buf = (AtBuffer *)userp;
    if (!buf || !contents) return 0;
    if (size > 0 && nmemb > SIZE_MAX / size) return 0;
    size_t total = size * nmemb;
    const char *line = (const char *)contents;
    /* When redirects occur, reset accumulated headers on each new HTTP status line
     * so callers receive only the final response's headers. */
    if (total >= 5 && memcmp(line, "HTTP/", 5) == 0) {
        buf_reset(buf, buf->max_bytes);
    }
    if (!buf_append(buf, contents, total)) {
        return 0;
    }
    return total;
}

#if !defined(_WIN32)
static const char *detect_linux_ca_bundle(void) {
    static const char *candidates[] = {
        "/etc/ssl/certs/ca-certificates.crt",
        "/etc/pki/tls/certs/ca-bundle.crt",
        "/etc/ssl/ca-bundle.pem",
        "/etc/pki/ca-trust/extracted/pem/tls-ca-bundle.pem",
        "/etc/ssl/cert.pem",
        NULL
    };
    struct stat st;
    for (int i = 0; candidates[i] != NULL; i++) {
        if (stat(candidates[i], &st) == 0 && S_ISREG(st.st_mode)) {
            return candidates[i];
        }
    }
    return NULL;
}
#endif

static void *load_sym(at_dl_handle dl, const char *name, char *err_buf, int32_t err_buf_len) {
#if defined(_WIN32)
    void *sym = (void *)GetProcAddress(dl, name);
    if (!sym) {
        snprintf(err_buf, (size_t)err_buf_len, "Missing symbol '%s' in libcurl-impersonate", name);
    }
    return sym;
#else
    dlerror();
    void *sym = dlsym(dl, name);
    if (!sym) {
        const char *e = dlerror();
        snprintf(err_buf, (size_t)err_buf_len, "Missing symbol '%s': %s", name, e ? e : "unknown");
    }
    return sym;
#endif
}

AT_EXPORT int32_t at_curl_abi_version(void) {
    return AT_CURL_ABI_VERSION;
}

AT_EXPORT int32_t at_curl_init(const char *libcurl_path, char *err_buf, int32_t err_buf_len) {
    if (err_buf && err_buf_len > 0) err_buf[0] = '\0';
    if (!libcurl_path || libcurl_path[0] == '\0') {
        set_str(err_buf, err_buf_len > 0 ? (size_t)err_buf_len : 0, "libcurl_path is required");
        return AT_ERR_INVALID_ARG;
    }

    lock_global_init();
    if (g_api.initialized) {
        unlock_global_init();
        return AT_ERR_NONE;
    }

    at_dl_handle dl = NULL;
#if defined(_WIN32)
    int wlen = MultiByteToWideChar(CP_UTF8, 0, libcurl_path, -1, NULL, 0);
    if (wlen <= 0) {
        set_str(err_buf, (size_t)err_buf_len, "Failed to decode UTF-8 libcurl_path");
        unlock_global_init();
        return AT_ERR_INVALID_ARG;
    }
    wchar_t *wpath = (wchar_t *)malloc((size_t)wlen * sizeof(wchar_t));
    if (!wpath) {
        set_str(err_buf, (size_t)err_buf_len, "Out of memory");
        unlock_global_init();
        return AT_ERR_OOM;
    }
    MultiByteToWideChar(CP_UTF8, 0, libcurl_path, -1, wpath, wlen);
    dl = LoadLibraryExW(wpath, NULL, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (!dl) {
        dl = LoadLibraryW(wpath);
    }
    free(wpath);
    if (!dl) {
        DWORD code = GetLastError();
        if (err_buf && err_buf_len > 0) {
            snprintf(err_buf, (size_t)err_buf_len, "LoadLibraryW failed for '%s' (Win32 error %lu)", libcurl_path, (unsigned long)code);
        }
        unlock_global_init();
        return AT_ERR_NOT_INIT;
    }
#else
    dl = dlopen(libcurl_path, RTLD_NOW | RTLD_LOCAL);
    if (!dl) {
        const char *e = dlerror();
        if (err_buf && err_buf_len > 0) {
            snprintf(err_buf, (size_t)err_buf_len, "dlopen failed for '%s': %s", libcurl_path, e ? e : "unknown");
        }
        unlock_global_init();
        return AT_ERR_NOT_INIT;
    }
#endif

    AtCurlApi tmp = {0};
    tmp.dl = dl;
    char local_err[512] = {0};

    #define RESOLVE(field, symname, type) \
        tmp.field = (type)load_sym(dl, symname, local_err, (int32_t)sizeof(local_err)); \
        if (!tmp.field) goto fail;

    RESOLVE(global_init,      "curl_global_init",      fn_curl_global_init);
    RESOLVE(easy_init,        "curl_easy_init",        fn_curl_easy_init);
    RESOLVE(easy_cleanup,     "curl_easy_cleanup",     fn_curl_easy_cleanup);
    RESOLVE(easy_reset,       "curl_easy_reset",       fn_curl_easy_reset);
    RESOLVE(easy_setopt,      "curl_easy_setopt",      fn_curl_easy_setopt);
    RESOLVE(easy_perform,     "curl_easy_perform",     fn_curl_easy_perform);
    RESOLVE(easy_getinfo,     "curl_easy_getinfo",     fn_curl_easy_getinfo);
    RESOLVE(easy_strerror,    "curl_easy_strerror",    fn_curl_easy_strerror);
    RESOLVE(easy_impersonate, "curl_easy_impersonate", fn_curl_easy_impersonate);
    RESOLVE(slist_append,     "curl_slist_append",     fn_curl_slist_append);
    RESOLVE(slist_free_all,   "curl_slist_free_all",   fn_curl_slist_free_all);
    RESOLVE(version,          "curl_version",          fn_curl_version);
    #undef RESOLVE

    CURLcode gc = tmp.global_init(AT_CURL_GLOBAL_ALL);
    if (gc != 0) {
        snprintf(local_err, sizeof(local_err), "curl_global_init failed (code %d)", gc);
        goto fail;
    }

    tmp.initialized = 1;
    g_api = tmp;
    unlock_global_init();
    return AT_ERR_NONE;

fail:
    set_str(err_buf, err_buf_len > 0 ? (size_t)err_buf_len : 0, local_err);
#if defined(_WIN32)
    FreeLibrary(dl);
#else
    dlclose(dl);
#endif
    unlock_global_init();
    return AT_ERR_NOT_INIT;
}

AT_EXPORT const char *at_curl_version(void) {
    if (!g_api.initialized || !g_api.version) return "";
    const char *v = g_api.version();
    return v ? v : "";
}

AT_EXPORT void *at_curl_session_create(const char *cookie_file, const char *ca_bundle_path) {
    if (!g_api.initialized) return NULL;
    AtCurlSession *s = (AtCurlSession *)calloc(1, sizeof(AtCurlSession));
    if (!s) return NULL;
    at_mutex_init(&s->lock);
    s->easy = g_api.easy_init();
    if (!s->easy) {
        at_mutex_destroy(&s->lock);
        free(s);
        return NULL;
    }
    s->cookie_file = dup_str_or_null(cookie_file);
    s->ca_bundle_path = dup_str_or_null(ca_bundle_path);
    return s;
}

AT_EXPORT void at_curl_session_destroy(void *session_ptr) {
    if (!session_ptr) return;
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    at_mutex_lock(&s->lock);
    if (s->easy && g_api.easy_cleanup) {
        g_api.easy_cleanup(s->easy);
        s->easy = NULL;
    }
    buf_free(&s->body);
    buf_free(&s->headers);
    free(s->cookie_file);
    free(s->ca_bundle_path);
    at_mutex_unlock(&s->lock);
    at_mutex_destroy(&s->lock);
    free(s);
}

AT_EXPORT int32_t at_curl_session_perform(
    void *session_ptr,
    const char *method,
    const char *url,
    const char *impersonate,
    int32_t default_headers,
    const char *headers_blob,
    const uint8_t *req_body,
    int32_t req_body_len,
    int32_t connect_timeout_ms,
    int32_t timeout_ms,
    int32_t follow_redirects,
    int32_t max_redirects,
    int32_t max_response_bytes,
    int32_t verify_ssl
) {
    if (!g_api.initialized) return AT_ERR_NOT_INIT;
    if (!session_ptr || !url || url[0] == '\0') return AT_ERR_INVALID_ARG;

    AtCurlSession *s = (AtCurlSession *)session_ptr;
    at_mutex_lock(&s->lock);

    s->last_status = 0;
    s->final_url[0] = '\0';
    s->last_error[0] = '\0';
    buf_reset(&s->body, max_response_bytes > 0 ? (size_t)max_response_bytes : (size_t)(4 * 1024 * 1024));
    buf_reset(&s->headers, 256 * 1024);

    CURL *curl = s->easy;
    g_api.easy_reset(curl);
    g_api.easy_setopt(curl, AT_CURLOPT_NOSIGNAL, 1L);

    if (impersonate && impersonate[0] != '\0') {
        CURLcode imp = g_api.easy_impersonate(curl, impersonate, default_headers ? 1 : 0);
        if (imp != 0) {
            snprintf(s->last_error, sizeof(s->last_error),
                     "curl_easy_impersonate('%s') failed: %s",
                     impersonate, g_api.easy_strerror(imp));
            at_mutex_unlock(&s->lock);
            return AT_ERR_IMPERSONATE;
        }
    }

    /* Automatic gzip / deflate / br / zstd decoding */
    g_api.easy_setopt(curl, AT_CURLOPT_ACCEPT_ENCODING, "");

    /* TLS verification */
    if (verify_ssl) {
        g_api.easy_setopt(curl, AT_CURLOPT_SSL_VERIFYPEER, 1L);
        g_api.easy_setopt(curl, AT_CURLOPT_SSL_VERIFYHOST, 2L);
        if (s->ca_bundle_path) {
            g_api.easy_setopt(curl, AT_CURLOPT_CAINFO, s->ca_bundle_path);
        } else {
#if defined(_WIN32)
            g_api.easy_setopt(curl, AT_CURLOPT_SSL_OPTIONS, AT_CURLSSLOPT_NATIVE_CA);
#else
            const char *sys_ca = detect_linux_ca_bundle();
            if (sys_ca) {
                g_api.easy_setopt(curl, AT_CURLOPT_CAINFO, sys_ca);
            }
#endif
        }
    } else {
        g_api.easy_setopt(curl, AT_CURLOPT_SSL_VERIFYPEER, 0L);
        g_api.easy_setopt(curl, AT_CURLOPT_SSL_VERIFYHOST, 0L);
    }

    g_api.easy_setopt(curl, AT_CURLOPT_URL, url);
    g_api.easy_setopt(curl, AT_CURLOPT_FOLLOWLOCATION, follow_redirects ? 1L : 0L);
    if (follow_redirects && max_redirects > 0) {
        g_api.easy_setopt(curl, AT_CURLOPT_MAXREDIRS, (long)max_redirects);
    }
    if (connect_timeout_ms > 0) {
        g_api.easy_setopt(curl, AT_CURLOPT_CONNECTTIMEOUT_MS, (long)connect_timeout_ms);
    }
    if (timeout_ms > 0) {
        g_api.easy_setopt(curl, AT_CURLOPT_TIMEOUT_MS, (long)timeout_ms);
    }
    if (s->cookie_file) {
        g_api.easy_setopt(curl, AT_CURLOPT_COOKIEFILE, s->cookie_file);
        g_api.easy_setopt(curl, AT_CURLOPT_COOKIEJAR, s->cookie_file);
    }

    g_api.easy_setopt(curl, AT_CURLOPT_WRITEFUNCTION, (curl_write_callback_fn)write_cb);
    g_api.easy_setopt(curl, AT_CURLOPT_WRITEDATA, &s->body);
    g_api.easy_setopt(curl, AT_CURLOPT_HEADERFUNCTION, (curl_write_callback_fn)header_cb);
    g_api.easy_setopt(curl, AT_CURLOPT_HEADERDATA, &s->headers);

    /* Custom headers (newline-separated "Key: Value") */
    curl_slist_t *slist = NULL;
    if (headers_blob && headers_blob[0] != '\0') {
        const char *p = headers_blob;
        while (*p != '\0') {
            const char *nl = strchr(p, '\n');
            size_t len = nl ? (size_t)(nl - p) : strlen(p);
            while (len > 0 && (p[len - 1] == '\r' || p[len - 1] == '\n')) len--;
            if (len > 0) {
                char *line = (char *)malloc(len + 1);
                if (line) {
                    memcpy(line, p, len);
                    line[len] = '\0';
                    slist = g_api.slist_append(slist, line);
                    free(line);
                }
            }
            if (!nl) break;
            p = nl + 1;
        }
    }
    if (slist) {
        g_api.easy_setopt(curl, AT_CURLOPT_HTTPHEADER, slist);
    }

    /* HTTP method and request body */
    const char *m = (method && method[0] != '\0') ? method : "GET";
    if (strcmp(m, "GET") == 0) {
        g_api.easy_setopt(curl, AT_CURLOPT_HTTPGET, 1L);
    } else if (strcmp(m, "POST") == 0) {
        g_api.easy_setopt(curl, AT_CURLOPT_POST, 1L);
        if (req_body && req_body_len > 0) {
            g_api.easy_setopt(curl, AT_CURLOPT_POSTFIELDS, req_body);
            g_api.easy_setopt(curl, AT_CURLOPT_POSTFIELDSIZE, (long)req_body_len);
        } else {
            g_api.easy_setopt(curl, AT_CURLOPT_POSTFIELDS, "");
            g_api.easy_setopt(curl, AT_CURLOPT_POSTFIELDSIZE, 0L);
        }
    } else if (strcmp(m, "HEAD") == 0) {
        g_api.easy_setopt(curl, AT_CURLOPT_NOBODY, 1L);
    } else {
        g_api.easy_setopt(curl, AT_CURLOPT_CUSTOMREQUEST, m);
        if (req_body && req_body_len > 0) {
            g_api.easy_setopt(curl, AT_CURLOPT_POSTFIELDS, req_body);
            g_api.easy_setopt(curl, AT_CURLOPT_POSTFIELDSIZE, (long)req_body_len);
        }
    }

    CURLcode res = g_api.easy_perform(curl);
    if (slist) {
        g_api.slist_free_all(slist);
    }

    if (res != 0) {
        if (s->body.overflowed || s->headers.overflowed) {
            snprintf(s->last_error, sizeof(s->last_error),
                     "Response exceeded max_response_bytes (%d)", max_response_bytes);
            at_mutex_unlock(&s->lock);
            return AT_ERR_TOO_LARGE;
        }
        if (s->body.oom || s->headers.oom) {
            set_str(s->last_error, sizeof(s->last_error), "Out of memory buffering response");
            at_mutex_unlock(&s->lock);
            return AT_ERR_OOM;
        }
        snprintf(s->last_error, sizeof(s->last_error),
                 "curl_easy_perform failed (%d): %s", res, g_api.easy_strerror(res));
        at_mutex_unlock(&s->lock);
        return AT_ERR_PERFORM;
    }

    long http_code = 0;
    g_api.easy_getinfo(curl, AT_CURLINFO_RESPONSE_CODE, &http_code);
    s->last_status = (int32_t)http_code;

    char *eff_url = NULL;
    if (g_api.easy_getinfo(curl, AT_CURLINFO_EFFECTIVE_URL, &eff_url) == 0 && eff_url) {
        set_str(s->final_url, sizeof(s->final_url), eff_url);
    }

    at_mutex_unlock(&s->lock);
    return AT_ERR_NONE;
}

AT_EXPORT int32_t at_curl_response_status(void *session_ptr) {
    if (!session_ptr) return 0;
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    at_mutex_lock(&s->lock);
    int32_t code = s->last_status;
    at_mutex_unlock(&s->lock);
    return code;
}

AT_EXPORT int32_t at_curl_response_body_len(void *session_ptr) {
    if (!session_ptr) return 0;
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    at_mutex_lock(&s->lock);
    int32_t n = (int32_t)s->body.len;
    at_mutex_unlock(&s->lock);
    return n;
}

AT_EXPORT int32_t at_curl_response_copy_body(void *session_ptr, uint8_t *dst, int32_t dst_len) {
    if (!session_ptr || !dst || dst_len <= 0) return 0;
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    at_mutex_lock(&s->lock);
    size_t to_copy = s->body.len < (size_t)dst_len ? s->body.len : (size_t)dst_len;
    if (to_copy > 0 && s->body.data) {
        memcpy(dst, s->body.data, to_copy);
    }
    at_mutex_unlock(&s->lock);
    return (int32_t)to_copy;
}

AT_EXPORT const char *at_curl_response_headers(void *session_ptr) {
    if (!session_ptr) return "";
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    return (s->headers.data && s->headers.len > 0) ? (const char *)s->headers.data : "";
}

AT_EXPORT const char *at_curl_response_final_url(void *session_ptr) {
    if (!session_ptr) return "";
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    return s->final_url;
}

AT_EXPORT const char *at_curl_session_last_error(void *session_ptr) {
    if (!session_ptr) return "";
    AtCurlSession *s = (AtCurlSession *)session_ptr;
    return s->last_error;
}
