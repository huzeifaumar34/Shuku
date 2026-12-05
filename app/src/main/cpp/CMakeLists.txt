cmake_minimum_required(VERSION 3.22.1)
project(shuku_native C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 7z decoder from the LZMA SDK (public domain).
set(LZMA_SRC
    lzma/7zAlloc.c lzma/7zArcIn.c lzma/7zBuf.c lzma/7zBuf2.c lzma/7zCrc.c lzma/7zCrcOpt.c
    lzma/7zDec.c lzma/7zStream.c lzma/Bcj2.c lzma/Bra.c lzma/Bra86.c lzma/BraIA64.c
    lzma/CpuArch.c lzma/Delta.c lzma/Lzma2Dec.c lzma/LzmaDec.c lzma/Ppmd7.c lzma/Ppmd7Dec.c)
set_source_files_properties(${LZMA_SRC} PROPERTIES COMPILE_OPTIONS "-w;-O3")
set_source_files_properties(${LZMA_SRC} PROPERTIES COMPILE_DEFINITIONS "Z7_PPMD_SUPPORT;Z7_EXTRACT_ONLY")

add_library(shuku_native SHARED shuku_native.cpp shuku_7z.c ${LZMA_SRC})
target_compile_options(shuku_native PRIVATE -ffunction-sections -fdata-sections)
target_compile_options(shuku_native PRIVATE $<$<COMPILE_LANGUAGE:CXX>:-Wall -Wextra>)
target_link_options(shuku_native PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
target_link_libraries(shuku_native z log)
