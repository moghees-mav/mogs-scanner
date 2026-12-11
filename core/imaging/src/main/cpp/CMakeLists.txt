cmake_minimum_required(VERSION 3.22.1)

project(mogs_imaging LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

option(MOGS_BUILD_SANITIZER_TESTS "Build the native ASan/HWASan leak tests" OFF)

# T-05: the cv::imread probe used by the instrumented EXIF-consistency test. Enabled only for the
# debug variant (see core/imaging/build.gradle.kts), never for release.
option(MOGS_BUILD_DIAGNOSTIC_JNI "Build the debug-only diagnostic JNI entry points" OFF)

# ---------------------------------------------------------------------------------------
# OpenCV: trimmed static build produced by tools/build_opencv.py (T-02b, ADR 003).
#
# The libraries are build output and are never committed, so a missing directory is a
# configuration error with the exact command to fix it. The version directory is discovered
# rather than hard-coded so that bumping the pin in the script cannot silently leave this file
# pointing at the old libraries.
# ---------------------------------------------------------------------------------------
set(MOGS_OPENCV_ROOT "${CMAKE_CURRENT_LIST_DIR}/../../../../../third_party/opencv-android")
if(NOT IS_DIRECTORY "${MOGS_OPENCV_ROOT}")
  message(FATAL_ERROR
    "Trimmed OpenCV static libraries are missing.\n"
    "  expected: ${MOGS_OPENCV_ROOT}\n"
    "  run:      python tools/build_opencv.py --abi arm64-v8a,x86_64\n"
    "            (or simply 'python tools/build_opencv.py')\n")
endif()

file(GLOB MOGS_OPENCV_VERSION_DIRS LIST_DIRECTORIES true "${MOGS_OPENCV_ROOT}/*")
list(FILTER MOGS_OPENCV_VERSION_DIRS INCLUDE REGEX "/[0-9]+\\.[0-9]+\\.[0-9]+$")
list(LENGTH MOGS_OPENCV_VERSION_DIRS MOGS_OPENCV_VERSION_COUNT)
if(MOGS_OPENCV_VERSION_COUNT EQUAL 0)
  message(FATAL_ERROR
    "No OpenCV version directory under ${MOGS_OPENCV_ROOT}.\n"
    "  run: python tools/build_opencv.py\n")
elseif(MOGS_OPENCV_VERSION_COUNT GREATER 1)
  message(FATAL_ERROR
    "Found more than one OpenCV version under ${MOGS_OPENCV_ROOT}:\n"
    "  ${MOGS_OPENCV_VERSION_DIRS}\n"
    "Remove the stale ones so the build cannot pick the wrong library.")
endif()
list(GET MOGS_OPENCV_VERSION_DIRS 0 MOGS_OPENCV_VERSION_DIR)
message(STATUS "mogs: OpenCV ${MOGS_OPENCV_VERSION_DIR} for ABI ${ANDROID_ABI}")

set(MOGS_OPENCV_DIR "${MOGS_OPENCV_VERSION_DIR}/${ANDROID_ABI}")
set(MOGS_OPENCV_INCLUDE_DIR "${MOGS_OPENCV_DIR}/include")
set(MOGS_OPENCV_LIB_DIR "${MOGS_OPENCV_DIR}/lib")

if(NOT EXISTS "${MOGS_OPENCV_LIB_DIR}/libopencv_core.a")
  message(FATAL_ERROR
    "OpenCV static libraries are missing for ABI '${ANDROID_ABI}': ${MOGS_OPENCV_LIB_DIR}\n"
    "T-02b builds only arm64-v8a and x86_64 (ADR 003). Extend the ABI list, then run\n"
    "  python tools/build_opencv.py --abi ${ANDROID_ABI}\n")
endif()

set(MOGS_OPENCV_MODULES core imgproc imgcodecs)
set(MOGS_OPENCV_LIBS "")
foreach(module IN LISTS MOGS_OPENCV_MODULES)
  list(APPEND MOGS_OPENCV_LIBS "${MOGS_OPENCV_LIB_DIR}/libopencv_${module}.a")
endforeach()

# Bundled third-party codecs (jpeg/png/zlib) plus the HAL/cpufeatures archives the modules
# need. Taken from the same directory so they can never mix with another OpenCV build.
file(GLOB MOGS_OPENCV_THIRDPARTY_LIBS "${MOGS_OPENCV_LIB_DIR}/*.a")
list(FILTER MOGS_OPENCV_THIRDPARTY_LIBS EXCLUDE REGEX "libopencv_.*\\.a$")
list(SORT MOGS_OPENCV_THIRDPARTY_LIBS)

# Applies headers, LTO, and the static link group. The group makes archive order irrelevant,
# which matters because OpenCV's archives reference each other in both directions.
function(mogs_use_opencv target)
  target_include_directories(${target} PRIVATE "${MOGS_OPENCV_INCLUDE_DIR}")
  # OpenCV is built with -flto, so its archives are LLVM bitcode: the link must be an LTO
  # link, and our own objects are built with LTO too so the two sides optimise together.
  target_compile_options(${target} PRIVATE -flto)
  target_link_options(${target} PRIVATE -flto)
  target_link_libraries(${target} PRIVATE
    -Wl,--start-group
    ${MOGS_OPENCV_LIBS}
    ${MOGS_OPENCV_THIRDPARTY_LIBS}
    -Wl,--end-group
    # OpenCV's core logs through __android_log_print on Android; the NDK does not link liblog
    # implicitly, so the arrays above are otherwise missing it.
    log
  )
endfunction()

add_library(mogs_imaging SHARED
    mogs_jni.cpp
    dewarp_jni.cpp
    mat_holder.cpp
    mogs/dewarp.cpp
    mogs/normalize.cpp
)

set(MOGS_OPENCV_MODULES core imgproc imgcodecs)
mogs_use_opencv(mogs_imaging)

if(MOGS_BUILD_DIAGNOSTIC_JNI)
  target_compile_definitions(mogs_imaging PRIVATE MOGS_DIAGNOSTIC_JNI=1)
endif()

target_include_directories(mogs_imaging PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(mogs_imaging PRIVATE -Wall -Wextra -Werror)
target_link_options(mogs_imaging PRIVATE
    -Wl,-z,max-page-size=16384
    # Drop OpenCV code that nothing references, so the trimmed build is not undone at link.
    -Wl,--gc-sections
)

if(MOGS_BUILD_SANITIZER_TESTS)
    # T-04 dewarp benchmark and its ASan build. These are test executables, not packaged in the
    # APK. Run on the emulator:
    #   adb push ...; adb shell "cd /data/local/tmp/mogs-dewarp && ./mogs_dewarp_bench full"
    add_executable(mogs_dewarp_bench
        tests/dewarp_bench.cpp
        mogs/dewarp.cpp
    )
    mogs_use_opencv(mogs_dewarp_bench)
    target_include_directories(mogs_dewarp_bench PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(mogs_dewarp_bench PRIVATE -Wall -Wextra -Werror)
    target_link_options(mogs_dewarp_bench PRIVATE -Wl,-z,max-page-size=16384)

    add_executable(mogs_dewarp_bench_asan
        tests/dewarp_bench.cpp
        mogs/dewarp.cpp
    )
    mogs_use_opencv(mogs_dewarp_bench_asan)
    target_include_directories(mogs_dewarp_bench_asan PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(mogs_dewarp_bench_asan PRIVATE
        -Wall -Wextra -Werror
        -fsanitize=address
        -fno-omit-frame-pointer
        -g
    )
    target_link_options(mogs_dewarp_bench_asan PRIVATE
        -fsanitize=address
        -Wl,-z,max-page-size=16384
    )

    add_executable(mogs_mat_leak_test_asan
        tests/mat_leak_test.cpp
        mat_holder.cpp
    )
    mogs_use_opencv(mogs_mat_leak_test_asan)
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
        mogs_use_opencv(mogs_mat_leak_test_hwasan)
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
