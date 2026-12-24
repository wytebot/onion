cmake_minimum_required(VERSION 3.22.1)
project(onion_audio LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)   # from the com.google.oboe:oboe AAR (prefab)
add_subdirectory(vocal_rt)

set(ONION_SOURCES jni.cpp engine.cpp offline.cpp mixer.cpp wav.cpp fx.cpp vocal.cpp denoise.cpp mp3.cpp)

# Optional MP3 encoder. LAME is not bundled in this source tree. Put an unpacked LAME 3.100 source tree at
# app/src/main/cpp/third_party/lame (with include/lame.h and libmp3lame/*.c). If it is missing, the build still
# succeeds and the app hides the MP3 export option (Mp3Encoder.available is false).
set(ONION_LAME_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/lame")
if(EXISTS "${ONION_LAME_DIR}/include/lame.h" AND EXISTS "${ONION_LAME_DIR}/libmp3lame/lame.c")
    file(GLOB ONION_LAME_SOURCES "${ONION_LAME_DIR}/libmp3lame/*.c")
    add_library(onion_lame STATIC ${ONION_LAME_SOURCES})
    target_include_directories(onion_lame PUBLIC "${ONION_LAME_DIR}/include")
    target_include_directories(onion_lame PRIVATE "${ONION_LAME_DIR}/libmp3lame")
    target_compile_definitions(onion_lame PRIVATE HAVE_MPGLIB=0 STDC_HEADERS=1 HAVE_STRING_H=1 HAVE_STDLIB_H=1 HAVE_MEMCPY=1)
    target_compile_options(onion_lame PRIVATE -O3 -w)
    set(ONION_LAME_LINK onion_lame)
    set(ONION_HAVE_LAME_DEF ONION_HAVE_LAME=1)
    message(STATUS "onion_audio: LAME found, MP3 export enabled")
else()
    set(ONION_LAME_LINK "")
    set(ONION_HAVE_LAME_DEF "")
    message(STATUS "onion_audio: LAME not found, MP3 export disabled")
endif()

add_library(onion_audio SHARED ${ONION_SOURCES})
target_compile_options(onion_audio PRIVATE -O3 -Wall -Wextra -Wno-unused-parameter)
if(ONION_HAVE_LAME_DEF)
    target_compile_definitions(onion_audio PRIVATE ${ONION_HAVE_LAME_DEF})
endif()
target_link_libraries(onion_audio ${ONION_LAME_LINK} oboe::oboe android log)
