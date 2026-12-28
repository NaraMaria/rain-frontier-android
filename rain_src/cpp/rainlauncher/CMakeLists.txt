cmake_minimum_required(VERSION 3.22.1)
project(rainlauncher C)

set(NODE_LIB "${CMAKE_CURRENT_SOURCE_DIR}/../../jniLibs/arm64-v8a/libnode.so")

add_library(rainlauncher SHARED
    rain_launcher_jni.c
    m4_exe_extract.c
    lzma/7zArcIn.c
    lzma/7zBuf.c
    lzma/7zCrc.c
    lzma/7zCrcOpt.c
    lzma/7zDec.c
    lzma/7zStream.c
    lzma/Bcj2.c
    lzma/Bra.c
    lzma/Bra86.c
    lzma/CpuArch.c
    lzma/Delta.c
    lzma/Lzma2Dec.c
    lzma/LzmaDec.c
)
target_include_directories(rainlauncher PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}")
target_compile_options(rainlauncher PRIVATE -O2 -Wall -Wno-unused-parameter)
target_link_options(rainlauncher PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(rainlauncher
    "${NODE_LIB}"
    log
)
