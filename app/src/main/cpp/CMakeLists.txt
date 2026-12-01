cmake_minimum_required(VERSION 3.18.1)
project("resona_audio" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(resona_audio SHARED audio_engine.cpp)

target_compile_options(resona_audio PRIVATE
    -O3
    -fno-math-errno
    -fno-trapping-math
    -fvisibility=hidden
)

find_library(log-lib log)
find_library(aaudio-lib aaudio)

target_link_libraries(resona_audio ${aaudio-lib} ${log-lib})
