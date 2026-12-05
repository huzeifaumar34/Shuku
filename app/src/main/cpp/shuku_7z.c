// 7z reading for Shuku, on top of the LZMA SDK decoder (public domain).
// Session API: open7z -> list7z / extract7zEntry (sequential, one thread) -> close7z.
// SzArEx_Extract decodes a whole solid block into memory and caches it across consecutive files,
// so entries should be extracted in index order. Allocations above kMaxAlloc fail (ERR_MEM)
// instead of getting the app killed on low-RAM phones.
#define _FILE_OFFSET_BITS 64
#include <jni.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>

#include "lzma/7z.h"
#include "lzma/7zAlloc.h"
#include "lzma/7zCrc.h"

#define ERR_UNSUPPORTED (-3)
#define ERR_WRITE (-6)
#define ERR_CRC (-7)
#define ERR_MEM (-8)
#define ERR_OTHER (-9)

static const size_t kInputBufSize = (size_t)1 << 18;
static const size_t kMaxAlloc = (size_t)768 << 20;  // 768 MB for one solid block

typedef struct {
    ISeekInStream vt;  // must stay first
    int fd;
    uint64_t pos;
    uint64_t size;
} FdStream;

static SRes FdRead(ISeekInStreamPtr p, void *buf, size_t *size) {
    FdStream *s = (FdStream *)p;
    size_t want = *size, got = 0;
    uint8_t *out = (uint8_t *)buf;
    while (got < want) {
        ssize_t n = pread(s->fd, out + got, want - got, (off_t)(s->pos + got));
        if (n < 0 && errno == EINTR) continue;
        if (n < 0) return SZ_ERROR_READ;
        if (n == 0) break;
        got += (size_t)n;
    }
    s->pos += got;
    *size = got;
    return SZ_OK;
}

static SRes FdSeek(ISeekInStreamPtr p, Int64 *pos, ESzSeek origin) {
    FdStream *s = (FdStream *)p;
    int64_t np;
    switch (origin) {
        case SZ_SEEK_SET: np = *pos; break;
        case SZ_SEEK_CUR: np = (int64_t)s->pos + *pos; break;
        case SZ_SEEK_END: np = (int64_t)s->size + *pos; break;
        default: return SZ_ERROR_PARAM;
    }
    if (np < 0) return SZ_ERROR_PARAM;
    s->pos = (uint64_t)np;
    *pos = np;
    return SZ_OK;
}

static void *LimitedAlloc(ISzAllocPtr p, size_t size) {
    (void)p;
    if (size > kMaxAlloc) return NULL;
    return size ? malloc(size) : NULL;
}
static void LimitedFree(ISzAllocPtr p, void *a) { (void)p; free(a); }

typedef struct {
    FdStream in;
    CLookToRead2 look;
    CSzArEx db;
    ISzAlloc alloc;      // limited
    ISzAlloc allocTemp;  // standard
    UInt32 blockIndex;
    Byte *outBuf;
    size_t outBufSize;
    int ok;
} Sz;

static jint mapErr(SRes r) {
    switch (r) {
        case SZ_OK: return 0;
        case SZ_ERROR_CRC: return ERR_CRC;
        case SZ_ERROR_UNSUPPORTED: return ERR_UNSUPPORTED;
        case SZ_ERROR_MEM: return ERR_MEM;
        default: return ERR_OTHER;
    }
}

static void szClose(Sz *s) {
    if (!s) return;
    if (s->ok) SzArEx_Free(&s->db, &s->alloc);
    if (s->outBuf) ISzAlloc_Free(&s->alloc, s->outBuf);
    if (s->look.buf) ISzAlloc_Free(&s->alloc, s->look.buf);
    if (s->in.fd >= 0) close(s->in.fd);
    free(s);
}

JNIEXPORT jlong JNICALL Java_app_shuku_NativeBridge_open7z(JNIEnv *env, jobject thiz, jstring jpath) {
    (void)thiz;
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    Sz *s = (Sz *)calloc(1, sizeof(Sz));
    if (!s) { (*env)->ReleaseStringUTFChars(env, jpath, path); return 0; }
    s->in.fd = open(path, O_RDONLY | O_CLOEXEC);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (s->in.fd < 0) { free(s); return 0; }
    off_t end = lseek(s->in.fd, 0, SEEK_END);
    if (end < 0) { szClose(s); return 0; }
    s->in.size = (uint64_t)end;
    s->in.pos = 0;
    s->in.vt.Read = FdRead;
    s->in.vt.Seek = FdSeek;

    s->alloc.Alloc = LimitedAlloc;
    s->alloc.Free = LimitedFree;
    s->allocTemp.Alloc = SzAllocTemp;
    s->allocTemp.Free = SzFreeTemp;

    LookToRead2_CreateVTable(&s->look, False);
    s->look.buf = (Byte *)ISzAlloc_Alloc(&s->alloc, kInputBufSize);
    if (!s->look.buf) { szClose(s); return 0; }
    s->look.bufSize = kInputBufSize;
    s->look.realStream = &s->in.vt;
    LookToRead2_INIT(&s->look)

    CrcGenerateTable();
    SzArEx_Init(&s->db);
    if (SzArEx_Open(&s->db, &s->look.vt, &s->alloc, &s->allocTemp) != SZ_OK) {
        SzArEx_Free(&s->db, &s->alloc);
        s->ok = 0;
        szClose(s);
        return 0;
    }
    s->ok = 1;
    s->blockIndex = 0xFFFFFFFF;
    return (jlong)(intptr_t)s;
}

JNIEXPORT void JNICALL Java_app_shuku_NativeBridge_close7z(JNIEnv *env, jobject thiz, jlong h) {
    (void)env; (void)thiz;
    szClose((Sz *)(intptr_t)h);
}

// UTF-16 (with surrogate pairs) -> UTF-8. Returns the number of bytes written.
static size_t utf16to8(const UInt16 *src, size_t n, char *dst) {
    size_t o = 0;
    for (size_t i = 0; i < n; i++) {
        uint32_t c = src[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < n && src[i + 1] >= 0xDC00 && src[i + 1] < 0xE000) {
            c = 0x10000 + ((c - 0xD800) << 10) + (src[i + 1] - 0xDC00);
            i++;
        }
        if (c < 0x80) dst[o++] = (char)c;
        else if (c < 0x800) { dst[o++] = (char)(0xC0 | (c >> 6)); dst[o++] = (char)(0x80 | (c & 0x3F)); }
        else if (c < 0x10000) {
            dst[o++] = (char)(0xE0 | (c >> 12)); dst[o++] = (char)(0x80 | ((c >> 6) & 0x3F)); dst[o++] = (char)(0x80 | (c & 0x3F));
        } else {
            dst[o++] = (char)(0xF0 | (c >> 18)); dst[o++] = (char)(0x80 | ((c >> 12) & 0x3F));
            dst[o++] = (char)(0x80 | ((c >> 6) & 0x3F)); dst[o++] = (char)(0x80 | (c & 0x3F));
        }
    }
    return o;
}

// Records: "usize|csize|index|method|crc|flags|name" (same shape as ZIP; method 100 = 7z, csize unknown = 0).
JNIEXPORT jobjectArray JNICALL Java_app_shuku_NativeBridge_list7z(JNIEnv *env, jobject thiz, jlong h) {
    (void)thiz;
    Sz *s = (Sz *)(intptr_t)h;
    if (!s || !s->ok) return NULL;
    const UInt32 n = s->db.NumFiles;
    jclass bytesCls = (*env)->FindClass(env, "[B");
    jobjectArray arr = (*env)->NewObjectArray(env, (jsize)n, bytesCls, NULL);
    if (!arr) return NULL;
    UInt16 *wname = NULL;
    size_t wcap = 0;
    char *rec = NULL;
    size_t rcap = 0;
    for (UInt32 i = 0; i < n; i++) {
        size_t len = SzArEx_GetFileNameUtf16(&s->db, i, NULL);  // includes the terminator
        if (len > wcap) {
            free(wname);
            wcap = len + 64;
            wname = (UInt16 *)malloc(wcap * sizeof(UInt16));
        }
        if (len * 4 + 128 > rcap) {
            free(rec);
            rcap = len * 4 + 256;
            rec = (char *)malloc(rcap);
        }
        if (!wname || !rec) { free(wname); free(rec); return NULL; }
        SzArEx_GetFileNameUtf16(&s->db, i, wname);
        const int isDir = SzArEx_IsDir(&s->db, i) ? 1 : 0;
        const uint64_t usize = isDir ? 0 : SzArEx_GetFileSize(&s->db, i);
        const uint32_t crc = SzBitWithVals_Check(&s->db.CRCs, i) ? s->db.CRCs.Vals[i] : 0;
        int w = snprintf(rec, rcap, "%llu|0|%u|100|%u|0|", (unsigned long long)usize, (unsigned)i, (unsigned)crc);
        size_t nb = utf16to8(wname, len > 0 ? len - 1 : 0, rec + w);
        size_t total = (size_t)w + nb;
        if (isDir && (nb == 0 || rec[total - 1] != '/')) rec[total++] = '/';
        jbyteArray b = (*env)->NewByteArray(env, (jsize)total);
        (*env)->SetByteArrayRegion(env, b, 0, (jsize)total, (const jbyte *)rec);
        (*env)->SetObjectArrayElement(env, arr, (jsize)i, b);
        (*env)->DeleteLocalRef(env, b);
    }
    free(wname);
    free(rec);
    return arr;
}

JNIEXPORT jint JNICALL Java_app_shuku_NativeBridge_extract7zEntry(JNIEnv *env, jobject thiz, jlong h, jlong index, jint outFd) {
    (void)env; (void)thiz;
    Sz *s = (Sz *)(intptr_t)h;
    if (!s || !s->ok || index < 0 || (uint64_t)index >= s->db.NumFiles) return ERR_OTHER;
    size_t offset = 0, processed = 0;
    SRes r = SzArEx_Extract(&s->db, &s->look.vt, (UInt32)index, &s->blockIndex, &s->outBuf, &s->outBufSize,
                            &offset, &processed, &s->alloc, &s->allocTemp);
    if (r != SZ_OK) return mapErr(r);
    const uint8_t *p = (const uint8_t *)s->outBuf + offset;
    while (processed > 0) {
        ssize_t n = write(outFd, p, processed);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return ERR_WRITE;
        p += n;
        processed -= (size_t)n;
    }
    return 0;
}
