cmake_minimum_required(VERSION 3.22.1)

project(mogs_imaging LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(MOGS_BUILD_SANITIZER_TESTS "Build the native ASan/HWASan leak tests" OFF)

add_library(mogs_imaging SHARED
    mogs_jni.cpp
    mat_holder.cpp
)

target_include_directories(mogs_imaging PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(mogs_imaging PRIVATE -Wall -Wextra -Werror)
target_link_options(mogs_imaging PRIVATE -Wl,-z,max-page-size=16384)

if(MOGS_BUILD_SANITIZER_TESTS)
    add_executable(mogs_mat_leak_test_asan
        tests/mat_leak_test.cpp
        mat_holder.cpp
    )
    target_include_directories(mogs_mat_leak_test_asan PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(mogs_mat_leak_test_asan PRIVATE
        -fsanitize=address
        -fno-omit-frame-pointer
        -g
    )
    target_link_options(mogs_mat_leak_test_asan PRIVATE
        -fsanitize=address
        -Wl,-z,max-page-size=16384
    )

    if(ANDROID_ABI STREQUAL "arm64-v8a")
        add_executable(mogs_mat_leak_test_hwasan
            tests/mat_leak_test.cpp
            mat_holder.cpp
        )
        target_include_directories(mogs_mat_leak_test_hwasan PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
        target_compile_options(mogs_mat_leak_test_hwasan PRIVATE
            -fsanitize=hwaddress
            -fno-omit-frame-pointer
            -g
        )
        target_link_options(mogs_mat_leak_test_hwasan PRIVATE
            -fsanitize=hwaddress
            -Wl,-z,max-page-size=16384
        )
    endif()
endif()
