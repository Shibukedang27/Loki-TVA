# Builds libloki_llm.so: our small JNI wrapper plus llama.cpp, linked statically.
# llama.cpp is downloaded at a fixed release. To use a local copy instead, pass
# -DLOKI_LLAMA_DIR=/path/to/llama.cpp (the box build and the host test do this).
cmake_minimum_required(VERSION 3.22.1)
project(loki_llm C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
if(ANDROID)
    # Snapdragon 8+ Gen 1 (Nothing Phone 2) and most phones from 2019 on have dotprod and fp16
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
endif()

if(LOKI_LLAMA_DIR)
    add_subdirectory(${LOKI_LLAMA_DIR} llama-build EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    FetchContent_Declare(llama
        URL https://github.com/ggml-org/llama.cpp/archive/refs/tags/v1.1.0.tar.gz
        URL_HASH SHA256=370603b8d973f4c02cd68ff2b815859c0f71878a57075cf2758015ceb7fc7990)
    FetchContent_GetProperties(llama)
    if(NOT llama_POPULATED)
        FetchContent_Populate(llama)
        add_subdirectory(${llama_SOURCE_DIR} ${llama_BINARY_DIR} EXCLUDE_FROM_ALL)
    endif()
endif()

add_library(loki_llm SHARED loki_llm.cpp)
target_link_libraries(loki_llm PRIVATE llama)
if(ANDROID)
    target_link_libraries(loki_llm PRIVATE log)
    target_link_options(loki_llm PRIVATE "-Wl,--gc-sections" "-Wl,-z,max-page-size=16384")
else()
    find_package(JNI REQUIRED)
    target_include_directories(loki_llm PRIVATE ${JNI_INCLUDE_DIRS})
endif()
