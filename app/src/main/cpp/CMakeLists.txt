cmake_minimum_required(VERSION 3.18.1)
project(aidj_aaudio LANGUAGES CXX)

add_library(aidj_aaudio SHARED aaudio_engine.cpp)
target_compile_features(aidj_aaudio PRIVATE cxx_std_17)
target_compile_options(aidj_aaudio PRIVATE -O3 -fvisibility=hidden)

find_library(aaudio-lib aaudio)
find_library(log-lib log)

target_link_libraries(aidj_aaudio ${aaudio-lib} ${log-lib} dl)
