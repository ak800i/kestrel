# Kestrel's own native library (design spec, sections 8.5 and 17): one JNI function that asks the native allocator to
# return the memory of freed allocations to the system, as after the speech engines closed. It imports no socket or
# resolver function, which the build-time audit (kestrelScanNativeLibs) checks.
cmake_minimum_required(VERSION 3.22.1)
project(kestrel_memory C)

add_library(kestrel_memory SHARED kestrel_memory.c)
# Pages of 16 KB, which Android 15 and later may use, as well as 4 KB.
target_link_options(kestrel_memory PRIVATE "-Wl,-z,max-page-size=16384")
