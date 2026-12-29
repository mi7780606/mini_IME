cmake_minimum_required(VERSION 3.22)
project(zenzai_llama LANGUAGES C CXX)

if(NOT DEFINED LLAMA_CPP_DIR)
    message(FATAL_ERROR "LLAMA_CPP_DIR must be set to the llama.cpp source checkout path")
endif()

# Build azooKey/llama.cpp & ggml statically so libzenzai_llama.so is a single self-contained shared library
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

add_subdirectory("${LLAMA_CPP_DIR}" llama_build EXCLUDE_FROM_ALL)

if(ANDROID)
    add_library(zenzai_llama SHARED
        zenzai_jni.cpp
    )

    set_target_properties(zenzai_llama PROPERTIES
        CXX_STANDARD 17
        CXX_STANDARD_REQUIRED ON
        C_VISIBILITY_PRESET hidden
        CXX_VISIBILITY_PRESET hidden
    )

    target_compile_options(zenzai_llama PRIVATE
        -O3
        -fvisibility=hidden
        -fno-exceptions
        -fstack-protector-strong
        -D_FORTIFY_SOURCE=2
        -Wall
        -Wextra
    )

    # Android 15+ 16KB page-size alignment + ELF security hardening (Full RELRO + NX stack)
    target_link_options(zenzai_llama PRIVATE
        "-Wl,-z,max-page-size=16384"
        "-Wl,-z,common-page-size=16384"
        "-Wl,--gc-sections"
        "-Wl,-z,relro"
        "-Wl,-z,now"
        "-Wl,-z,noexecstack"
    )

    target_link_libraries(zenzai_llama PRIVATE
        llama
        log
        android
    )
else()
    add_executable(zenzai_smoke_test
        zenzai_smoke_test.cpp
    )
    set_target_properties(zenzai_smoke_test PROPERTIES
        CXX_STANDARD 17
        CXX_STANDARD_REQUIRED ON
    )
    target_link_libraries(zenzai_smoke_test PRIVATE llama)
endif()
