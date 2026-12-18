cmake_minimum_required(VERSION 3.22.1)
project(onion_audio LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(oboe REQUIRED CONFIG)   # from the com.google.oboe:oboe AAR (prefab)

add_library(onion_audio SHARED jni.cpp engine.cpp mixer.cpp wav.cpp fx.cpp vocal.cpp)
target_compile_options(onion_audio PRIVATE -O3 -Wall -Wextra -Wno-unused-parameter)
target_link_libraries(onion_audio oboe::oboe android log)
