cmake_minimum_required(VERSION 3.22.1)
project(nikonsnap_hevc LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 11)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(NUMERIC_VERSION "0x01001500")
set(PACKAGE_VERSION "1.0.15")
configure_file(
    "${CMAKE_CURRENT_SOURCE_DIR}/libde265/libde265/de265-version.h.in"
    "${CMAKE_CURRENT_BINARY_DIR}/generated/libde265/de265-version.h"
    @ONLY
)

set(DE265_SOURCES
    libde265/libde265/alloc_pool.cc
    libde265/libde265/bitstream.cc
    libde265/libde265/cabac.cc
    libde265/libde265/configparam.cc
    libde265/libde265/contextmodel.cc
    libde265/libde265/de265.cc
    libde265/libde265/deblock.cc
    libde265/libde265/decctx.cc
    libde265/libde265/dpb.cc
    libde265/libde265/fallback-dct.cc
    libde265/libde265/fallback-motion.cc
    libde265/libde265/fallback.cc
    libde265/libde265/image-io.cc
    libde265/libde265/image.cc
    libde265/libde265/intrapred.cc
    libde265/libde265/md5.cc
    libde265/libde265/motion.cc
    libde265/libde265/nal-parser.cc
    libde265/libde265/nal.cc
    libde265/libde265/pps.cc
    libde265/libde265/quality.cc
    libde265/libde265/refpic.cc
    libde265/libde265/sao.cc
    libde265/libde265/scan.cc
    libde265/libde265/sei.cc
    libde265/libde265/slice.cc
    libde265/libde265/sps.cc
    libde265/libde265/threads.cc
    libde265/libde265/transform.cc
    libde265/libde265/util.cc
    libde265/libde265/visualize.cc
    libde265/libde265/vps.cc
    libde265/libde265/vui.cc
)

add_library(de265 STATIC ${DE265_SOURCES})
target_compile_definitions(de265 PRIVATE
    LIBDE265_STATIC_BUILD=1
    HAVE_MALLOC_H=1
    HAVE_POSIX_MEMALIGN=1
    NDEBUG=1
)
target_compile_options(de265 PRIVATE -O3 -fvisibility=hidden -Wno-deprecated-declarations)
target_include_directories(de265 PUBLIC
    "${CMAKE_CURRENT_SOURCE_DIR}/libde265"
    "${CMAKE_CURRENT_SOURCE_DIR}/libde265/libde265"
    "${CMAKE_CURRENT_BINARY_DIR}/generated"
)

add_library(nikonsnap_hevc SHARED libde265_jni.cpp)
target_compile_definitions(nikonsnap_hevc PRIVATE LIBDE265_STATIC_BUILD=1)
target_compile_options(nikonsnap_hevc PRIVATE -O3 -fvisibility=hidden)
target_link_libraries(nikonsnap_hevc PRIVATE de265 log)
