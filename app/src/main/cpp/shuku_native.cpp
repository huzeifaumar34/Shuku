// Shuku native engine. Step 1: ZIP central directory listing (no full-file reads).
// Next steps: libarchive/zstd/xz for 7z, TAR*, extraction and compression.
#include <jni.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace {

struct File {
    FILE* f;
    explicit File(const char* p) : f(std::fopen(p, "rb")) {}
    ~File() { if (f) std::fclose(f); }
};

inline uint16_t u16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
inline uint32_t u32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

// Reads the central directory and returns "name|usize|csize" per entry.
bool listZip(const char* path, std::vector<std::string>& out) {
    File file(path);
    if (!file.f) return false;
    if (std::fseek(file.f, 0, SEEK_END) != 0) return false;
    const long size = std::ftell(file.f);
    if (size < 22) return false;

    // End of central directory: search the last 64KB + 22 bytes.
    const long tail = size < 65557 ? size : 65557;
    std::vector<uint8_t> buf(static_cast<size_t>(tail));
    std::fseek(file.f, size - tail, SEEK_SET);
    if (std::fread(buf.data(), 1, buf.size(), file.f) != buf.size()) return false;

    long eocd = -1;
    for (long i = tail - 22; i >= 0; --i) {
        if (u32(&buf[static_cast<size_t>(i)]) == 0x06054b50) { eocd = i; break; }
    }
    if (eocd < 0) return false;

    const uint8_t* e = &buf[static_cast<size_t>(eocd)];
    const uint32_t count = u16(e + 10);
    const uint32_t cdSize = u32(e + 12);
    const uint32_t cdOffset = u32(e + 16);
    // ZIP64 (0xFFFFFFFF markers) is not supported yet.
    if (cdOffset == 0xFFFFFFFFu || cdSize == 0xFFFFFFFFu || count == 0xFFFFu) return false;
    if (static_cast<long>(cdOffset) + static_cast<long>(cdSize) > size) return false;

    std::vector<uint8_t> cd(cdSize);
    std::fseek(file.f, static_cast<long>(cdOffset), SEEK_SET);
    if (std::fread(cd.data(), 1, cd.size(), file.f) != cd.size()) return false;

    size_t pos = 0;
    out.reserve(count);
    for (uint32_t i = 0; i < count; ++i) {
        if (pos + 46 > cd.size() || u32(&cd[pos]) != 0x02014b50) return false;
        const uint32_t csize = u32(&cd[pos + 20]);
        const uint32_t usize = u32(&cd[pos + 24]);
        const uint16_t nlen = u16(&cd[pos + 28]);
        const uint16_t xlen = u16(&cd[pos + 30]);
        const uint16_t clen = u16(&cd[pos + 32]);
        if (pos + 46 + nlen > cd.size()) return false;
        std::string name(reinterpret_cast<const char*>(&cd[pos + 46]), nlen);
        for (char& c : name) if (c == '|') c = '?';
        out.push_back(name + "|" + std::to_string(usize) + "|" + std::to_string(csize));
        pos += 46u + nlen + xlen + clen;
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL Java_app_shuku_NativeBridge_version(JNIEnv* env, jobject) {
    return env->NewStringUTF("0.1.0-native");
}

JNIEXPORT jobjectArray JNICALL Java_app_shuku_NativeBridge_listZip(JNIEnv* env, jobject, jstring jpath) {
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    std::vector<std::string> entries;
    const bool ok = listZip(path, entries);
    env->ReleaseStringUTFChars(jpath, path);
    if (!ok) return nullptr;

    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(entries.size()), strCls, nullptr);
    for (size_t i = 0; i < entries.size(); ++i) {
        jstring s = env->NewStringUTF(entries[i].c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

}  // extern "C"
