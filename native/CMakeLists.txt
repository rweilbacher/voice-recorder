cmake_minimum_required(VERSION 3.22)
project(cohere C CXX)

# TRANSCRIBE_SOURCE is the unpacked transcribe.cpp release. build.sh sets it.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(TRANSCRIBE_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
# The library looks for its headers in the top project, so it needs to be told where they are.
include_directories(${TRANSCRIBE_SOURCE}/include)
add_subdirectory(${TRANSCRIBE_SOURCE} transcribe)

add_library(cohere SHARED cohere.c)
target_link_libraries(cohere PRIVATE transcribe)
if(ANDROID)
    target_link_libraries(cohere PRIVATE log)
    target_link_options(cohere PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)
else()
    find_package(JNI REQUIRED)
    target_include_directories(cohere PRIVATE ${JNI_INCLUDE_DIRS})
endif()
