cmake_minimum_required(VERSION 3.22.1)
project(yt2txt_tinyasr C)

set(TINYASR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/tinyasr")
set(TINYASR_PREBUILT "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/libtinyasr.a")

if(NOT EXISTS "${TINYASR_PREBUILT}")
    message(FATAL_ERROR "Missing prebuilt TinyASR static library: ${TINYASR_PREBUILT}. Run scripts/build-native.sh first.")
endif()

add_library(tinyasr STATIC IMPORTED)
set_target_properties(tinyasr PROPERTIES
    IMPORTED_LOCATION "${TINYASR_PREBUILT}"
)

add_library(yt2txt_tinyasr SHARED
    tinyasr_jni.c
)

target_include_directories(yt2txt_tinyasr PRIVATE
    "${TINYASR_ROOT}/include"
)

target_compile_options(yt2txt_tinyasr PRIVATE
    -O2
    -Wall
    -Wextra
)

target_link_options(yt2txt_tinyasr PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,-z,common-page-size=16384
    -Wl,--gc-sections
)

find_library(log-lib log)

target_link_libraries(yt2txt_tinyasr
    tinyasr
    ${log-lib}
    m
    dl
)
