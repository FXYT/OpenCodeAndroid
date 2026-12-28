cmake_minimum_required(VERSION 3.22.1)
project(opencodepty LANGUAGES C)

add_library(opencodepty SHARED opencodepty.c)

target_compile_options(opencodepty PRIVATE -Wall -Wextra)

# Android 15+ 16 KB page-size devices: every bundled ELF must be linked for
# 16 KB pages (max-page-size drives p_align; common-page-size keeps segment
# offsets/lengths on the larger granularity). NDK r27 defaults to 4 KB for
# CMake-built libraries, which makes libopencodepty.so fail to load on a
# 16 KB kernel. Full RELRO keeps the data segment cleanly separated too.
target_link_options(opencodepty PRIVATE
  -Wl,-z,max-page-size=16384
  -Wl,-z,common-page-size=16384
  -Wl,-z,relro
  -Wl,-z,now
)
