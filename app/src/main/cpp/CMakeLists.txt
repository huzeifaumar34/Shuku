cmake_minimum_required(VERSION 3.22.1)
project(shuku_native CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(shuku_native SHARED shuku_native.cpp)
target_compile_options(shuku_native PRIVATE -Wall -Wextra -ffunction-sections -fdata-sections)
target_link_options(shuku_native PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
target_link_libraries(shuku_native z log)
