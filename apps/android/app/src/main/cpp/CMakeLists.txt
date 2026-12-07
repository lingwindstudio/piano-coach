cmake_minimum_required(VERSION 3.22.1)
project(pianocoach_native CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(PAGE_FLAGS "-Wl,-z,max-page-size=16384")

# --- Verovio (LGPL-3.0): its own shared library, libverovio.so --------------------------
# Kept separate and used only through Verovio's C API (tools/c_wrapper.h) so a user can
# replace libverovio.so with a modified build (LGPL-3.0 section 4).
if(NOT DEFINED VEROVIO_SRC)
    message(FATAL_ERROR "VEROVIO_SRC is not set; run the :app:fetchVerovio Gradle task")
endif()
set(BUILD_AS_ANDROID_LIBRARY ON CACHE BOOL "" FORCE)
set(NO_HUMDRUM_SUPPORT ON CACHE BOOL "" FORCE)
set(NO_PAE_SUPPORT ON CACHE BOOL "" FORCE)
set(NO_ABC_SUPPORT ON CACHE BOOL "" FORCE)
set(NO_GABC_SUPPORT ON CACHE BOOL "" FORCE)
set(NO_DARMS_SUPPORT ON CACHE BOOL "" FORCE)
# Always optimise Verovio, even in debug APKs, and skip its debug-only logging.
set(VEROVIO_SAVED_BUILD_TYPE ${CMAKE_BUILD_TYPE})
set(CMAKE_BUILD_TYPE Release)
add_subdirectory(${VEROVIO_SRC}/cmake verovio-build)
set(CMAKE_BUILD_TYPE ${VEROVIO_SAVED_BUILD_TYPE})
target_compile_options(verovio PRIVATE -O2 -g0 -w)
target_link_options(verovio PRIVATE ${PAGE_FLAGS})

# --- Thin JNI bridge to Verovio's C API ---------------------------------------------------
add_library(pianocoach_score SHARED verovio_jni.cpp)
target_include_directories(pianocoach_score SYSTEM PRIVATE ${VEROVIO_SRC}/tools)
target_link_libraries(pianocoach_score PRIVATE verovio log)
target_compile_options(pianocoach_score PRIVATE -Wall -Wextra -Werror)
target_link_options(pianocoach_score PRIVATE ${PAGE_FLAGS})

# --- Oboe synth for demo playback and the on-screen keyboard ---------------------------------
find_package(oboe REQUIRED CONFIG)
add_library(pianocoach_audio SHARED synth.cpp vorbis.cpp)
# Third-party decoder: built as shipped, its warnings are not ours.
set_source_files_properties(vorbis.cpp PROPERTIES COMPILE_OPTIONS "-w")
target_link_libraries(pianocoach_audio PRIVATE oboe::oboe android log)
target_compile_options(pianocoach_audio PRIVATE -Wall -Wextra -Werror)
target_link_options(pianocoach_audio PRIVATE ${PAGE_FLAGS})
