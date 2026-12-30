# Kestrel's own native libraries. kestrel_memory (design spec, sections 8.5 and 17): one JNI function that asks the native allocator to
# return the memory of freed allocations to the system, as after the speech engines closed. It imports no socket or
# resolver function, which the build-time audit (kestrelScanNativeLibs) checks.
cmake_minimum_required(VERSION 3.22.1)
project(kestrel C)

add_library(kestrel_memory SHARED kestrel_memory.c)

# kestrel_echo (section 8.11): Kestrel's aligner and JNI layer over SpeexDSP 1.2.1's echo canceller. speexdsp holds the
# files of that release that it needs, unchanged (scripts\speexdsp-sources.ps1 checks them), and speexdsp-config what its
# configure script would write. It is loaded only once the owner uses the filter.
add_library(kestrel_echo SHARED
    kestrel_echo.c kestrel_echo_jni.c
    speexdsp/mdf.c speexdsp/preprocess.c speexdsp/filterbank.c speexdsp/fftwrap.c speexdsp/kiss_fft.c speexdsp/kiss_fftr.c)
target_include_directories(kestrel_echo PRIVATE speexdsp speexdsp-config)
target_compile_definitions(kestrel_echo PRIVATE FLOATING_POINT USE_KISS_FFT EXPORT=)
# Optimized in a debug build too, which would otherwise fall behind the microphone. Only the JNI functions are visible.
target_compile_options(kestrel_echo PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections)
# SpeexDSP's runtime assertions use __FILE__, which survives stripping the debug sections.
target_compile_options(kestrel_echo PRIVATE "-fmacro-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=.")
target_link_options(kestrel_echo PRIVATE "-Wl,--gc-sections")
target_link_libraries(kestrel_echo PRIVATE m)

# Pages of 16 KB, which Android 15 and later may use, as well as 4 KB.
target_link_options(kestrel_memory PRIVATE "-Wl,-z,max-page-size=16384")
target_link_options(kestrel_echo PRIVATE "-Wl,-z,max-page-size=16384")
# A release carries no debug information, because :app packages every library unstripped (AndroidDefaults) and the
# DWARF of AGP's RelWithDebInfo names absolute paths of the build machine: the source and build folders and the NDK's
# headers. Mapping them with -ffile-prefix-map would have to name each of those roots and still ship DWARF that nothing
# in a release reads; the debug variant keeps it for native debugging. The audit's kestrelScanNativeLibsRelease fails a
# release whose library has a .debug_* section or names a folder of the build machine.
target_link_options(kestrel_memory PRIVATE "$<$<CONFIG:Release,RelWithDebInfo>:-Wl,--strip-debug>")
target_link_options(kestrel_echo PRIVATE "$<$<CONFIG:Release,RelWithDebInfo>:-Wl,--strip-debug>")
