cmake_minimum_required(VERSION 3.22.1)

project("dualdex_calc" C)

# MIT-only calculator library shared with the Play target: QuickJS-NG plus the
# first-party engine wrapper. tools/ci/check_champions_play_clean.py enforces
# this exact source list, the linked libraries and the commands used here.
set(NATIVE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native")

add_library(
    dualdex_calc
    SHARED
    calc_jni.c
    "${NATIVE_ROOT}/src/js_calc_engine.c"
    "${NATIVE_ROOT}/quickjs/quickjs.c"
    "${NATIVE_ROOT}/quickjs/libregexp.c"
    "${NATIVE_ROOT}/quickjs/libunicode.c"
    "${NATIVE_ROOT}/quickjs/dtoa.c"
)

target_include_directories(
    dualdex_calc
    PRIVATE
    "${NATIVE_ROOT}/include"
    "${NATIVE_ROOT}/quickjs"
)

target_compile_definitions(
    dualdex_calc
    PRIVATE
    _GNU_SOURCE
    CONFIG_VERSION="2024-01-13"
    CONFIG_BIGNUM
)

target_compile_options(dualdex_calc PRIVATE -fno-strict-aliasing)

find_library(log-lib log)

target_link_libraries(dualdex_calc ${log-lib} dl m)

# Devices with 16 KB pages refuse libraries whose segments are aligned to 4 KB.
target_link_options(dualdex_calc PRIVATE "-Wl,-z,max-page-size=16384")
