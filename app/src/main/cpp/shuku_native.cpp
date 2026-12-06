// Shuku native engine.
//  - listZip: reads only the ZIP central directory (no full-file reads).
//  - extractEntry: streaming extraction (stored/deflate) with CRC32 check, thread-safe (pread).
// Next steps: libarchive/zstd/xz for 7z, TAR*, ZIP64, compression.
#define _FILE_OFFSET_BITS 64  // 64-bit off_t/pread/lseek also on 32-bit ABIs (files > 2 GB)
#include <jni.h>
#include <fcntl.h>
#include <unistd.h>
#include <zlib.h>

#include <cerrno>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace {

enum Err : jint {
    OK = 0,
    ERR_OPEN = -1,
    ERR_HEADER = -2,
    ERR_UNSUPPORTED = -3,
    ERR_READ = -4,
    ERR_INFLATE = -5,
    ERR_WRITE = -6,
    ERR_CRC = -7,
};

struct Fd {
    int fd;
    explicit Fd(const char* p) : fd(::open(p, O_RDONLY | O_CLOEXEC)) {}
    ~Fd() { if (fd >= 0) ::close(fd); }
};

inline uint16_t u16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
inline uint32_t u32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

inline uint64_t u64(const uint8_t* p) {
    return static_cast<uint64_t>(u32(p)) | (static_cast<uint64_t>(u32(p + 4)) << 32);
}

bool preadFull(int fd, void* buf, size_t len, uint64_t off) {
    auto* p = static_cast<uint8_t*>(buf);
    while (len > 0) {
        ssize_t n = ::pread(fd, p, len, static_cast<off_t>(off));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        p += n; off += static_cast<uint64_t>(n); len -= static_cast<size_t>(n);
    }
    return true;
}

bool writeFull(int fd, const uint8_t* p, size_t len) {
    while (len > 0) {
        ssize_t n = ::write(fd, p, len);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        p += n; len -= static_cast<size_t>(n);
    }
    return true;
}

// Record per entry: "usize|csize|localOffset|method|crc32|flags|name" (name last, so '|' in it is harmless).
bool listZip(const char* path, std::vector<std::string>& out) {
    Fd file(path);
    if (file.fd < 0) return false;
    const off_t size = ::lseek(file.fd, 0, SEEK_END);
    if (size < 22) return false;

    // End of central directory: search the last 64KB + 22 bytes.
    const off_t tail = size < 65557 ? size : 65557;
    std::vector<uint8_t> buf(static_cast<size_t>(tail));
    if (!preadFull(file.fd, buf.data(), buf.size(), static_cast<uint64_t>(size - tail))) return false;

    long eocd = -1;
    for (long i = static_cast<long>(tail) - 22; i >= 0; --i) {
        if (u32(&buf[static_cast<size_t>(i)]) == 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) return false;

    const uint8_t* e = &buf[static_cast<size_t>(eocd)];
    uint64_t count = u16(e + 10);
    uint64_t cdSize = u32(e + 12);
    uint64_t cdOffset = u32(e + 16);
    if (cdOffset == 0xFFFFFFFFu || cdSize == 0xFFFFFFFFu || count == 0xFFFFu) {
        // ZIP64: the locator sits right before the EOCD and points to the ZIP64 EOCD record.
        if (eocd < 20 || u32(e - 20) != 0x07064b50) return false;
        uint8_t z[56];
        if (!preadFull(file.fd, z, sizeof z, u64(e - 20 + 8)) || u32(z) != 0x06064b50) return false;
        count = u64(z + 32);
        cdSize = u64(z + 40);
        cdOffset = u64(z + 48);
    }
    if (cdOffset > static_cast<uint64_t>(size) || cdSize > static_cast<uint64_t>(size) - cdOffset) return false;
    if (count > cdSize / 46 + 1) return false;  // sanity check

    std::vector<uint8_t> cd(cdSize);
    if (!preadFull(file.fd, cd.data(), cd.size(), cdOffset)) return false;

    size_t pos = 0;
    out.reserve(count);
    for (uint64_t i = 0; i < count; ++i) {
        if (pos + 46 > cd.size() || u32(&cd[pos]) != 0x02014b50) return false;
        const uint16_t flags = u16(&cd[pos + 8]);
        const uint16_t method = u16(&cd[pos + 10]);
        const uint32_t crc = u32(&cd[pos + 16]);
        uint64_t csize = u32(&cd[pos + 20]);
        uint64_t usize = u32(&cd[pos + 24]);
        const uint16_t nlen = u16(&cd[pos + 28]);
        const uint16_t xlen = u16(&cd[pos + 30]);
        const uint16_t clen = u16(&cd[pos + 32]);
        uint64_t lho = u32(&cd[pos + 42]);
        if (pos + 46u + nlen + xlen > cd.size()) return false;
        if (usize == 0xFFFFFFFFu || csize == 0xFFFFFFFFu || lho == 0xFFFFFFFFu) {
            // ZIP64 extended info (id 0x0001): 64-bit values only for fields stored as 0xFFFFFFFF, in this order.
            size_t xp = pos + 46u + nlen;
            const size_t xend = xp + xlen;
            while (xp + 4 <= xend) {
                const uint16_t id = u16(&cd[xp]);
                const uint16_t sz = u16(&cd[xp + 2]);
                const size_t fend = xp + 4u + sz;
                if (fend > xend) break;
                if (id == 0x0001) {
                    size_t fp = xp + 4;
                    if (usize == 0xFFFFFFFFu && fp + 8 <= fend) { usize = u64(&cd[fp]); fp += 8; }
                    if (csize == 0xFFFFFFFFu && fp + 8 <= fend) { csize = u64(&cd[fp]); fp += 8; }
                    if (lho == 0xFFFFFFFFu && fp + 8 <= fend) { lho = u64(&cd[fp]); }
                    break;
                }
                xp = fend;
            }
        }
        std::string rec = std::to_string(usize) + "|" + std::to_string(csize) + "|" + std::to_string(lho) + "|" +
                          std::to_string(method) + "|" + std::to_string(crc) + "|" + std::to_string(flags) + "|";
        rec.append(reinterpret_cast<const char*>(&cd[pos + 46]), nlen);
        out.push_back(std::move(rec));
        pos += 46u + nlen + xlen + clen;
    }
    return true;
}

jint extractEntry(const char* path, uint64_t offset, int method, uint64_t csize, uint64_t usize,
                  uint32_t expectedCrc, int flags, int outFd) {
    if (flags & 0x1) return ERR_UNSUPPORTED;           // encrypted (coming with AES support)
    if (method != 0 && method != 8) return ERR_UNSUPPORTED;

    Fd file(path);
    if (file.fd < 0) return ERR_OPEN;

    uint8_t lh[30];
    if (!preadFull(file.fd, lh, sizeof lh, offset) || u32(lh) != 0x04034b50) return ERR_HEADER;
    uint64_t pos = offset + 30u + u16(lh + 26) + u16(lh + 28);

    constexpr size_t kIn = 64 * 1024, kOut = 128 * 1024;
    std::vector<uint8_t> in(kIn), out(kOut);
    uLong crc = crc32(0L, Z_NULL, 0);
    uint64_t written = 0;

    if (method == 0) {
        uint64_t left = csize;
        while (left > 0) {
            const size_t n = left < kOut ? static_cast<size_t>(left) : kOut;
            if (!preadFull(file.fd, out.data(), n, pos)) return ERR_READ;
            crc = crc32(crc, out.data(), static_cast<uInt>(n));
            if (!writeFull(outFd, out.data(), n)) return ERR_WRITE;
            pos += n; left -= n; written += n;
        }
    } else {
        z_stream zs;
        std::memset(&zs, 0, sizeof zs);
        if (inflateInit2(&zs, -MAX_WBITS) != Z_OK) return ERR_INFLATE;
        uint64_t left = csize;
        int ret = Z_OK;
        while (ret != Z_STREAM_END) {
            if (zs.avail_in == 0) {
                if (left == 0) { inflateEnd(&zs); return ERR_INFLATE; }
                const size_t n = left < kIn ? static_cast<size_t>(left) : kIn;
                if (!preadFull(file.fd, in.data(), n, pos)) { inflateEnd(&zs); return ERR_READ; }
                pos += n; left -= n;
                zs.next_in = in.data();
                zs.avail_in = static_cast<uInt>(n);
            }
            zs.next_out = out.data();
            zs.avail_out = static_cast<uInt>(kOut);
            ret = inflate(&zs, Z_NO_FLUSH);
            if (ret != Z_OK && ret != Z_STREAM_END) { inflateEnd(&zs); return ERR_INFLATE; }
            const size_t produced = kOut - zs.avail_out;
            if (produced) {
                crc = crc32(crc, out.data(), static_cast<uInt>(produced));
                if (!writeFull(outFd, out.data(), produced)) { inflateEnd(&zs); return ERR_WRITE; }
                written += produced;
            }
        }
        inflateEnd(&zs);
    }
    if (written != usize) return ERR_INFLATE;
    if (static_cast<uint32_t>(crc) != expectedCrc) return ERR_CRC;
    return OK;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL Java_app_shuku_NativeBridge_version(JNIEnv* env, jobject) {
    return env->NewStringUTF("0.8.0-native");
}

// Returns each record as UTF-8 bytes (avoids NewStringUTF issues with 4-byte/invalid UTF-8 names).
JNIEXPORT jobjectArray JNICALL Java_app_shuku_NativeBridge_listZip(JNIEnv* env, jobject, jstring jpath) {
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    std::vector<std::string> entries;
    const bool ok = listZip(path, entries);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ok) return nullptr;

    jclass bytesCls = env->FindClass("[B");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(entries.size()), bytesCls, nullptr);
    for (size_t i = 0; i < entries.size(); ++i) {
        jbyteArray b = env->NewByteArray(static_cast<jsize>(entries[i].size()));
        env->SetByteArrayRegion(b, 0, static_cast<jsize>(entries[i].size()),
                                reinterpret_cast<const jbyte*>(entries[i].data()));
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), b);
        env->DeleteLocalRef(b);
    }
    return arr;
}

JNIEXPORT jint JNICALL Java_app_shuku_NativeBridge_extractEntry(
    JNIEnv* env, jobject, jstring jpath, jlong offset, jint method, jlong csize, jlong usize, jlong crc,
    jint flags, jint outFd) {
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    const jint r = extractEntry(path, static_cast<uint64_t>(offset), method, static_cast<uint64_t>(csize),
                                static_cast<uint64_t>(usize), static_cast<uint32_t>(crc), flags, outFd);
    env->ReleaseStringUTFChars(jpath, path);
    return r;
}

}  // extern "C"
