cmake_minimum_required(VERSION 3.22.1)
project(opencodepty LANGUAGES C)

add_library(opencodepty SHARED opencodepty.c)

target_compile_options(opencodepty PRIVATE -Wall -Wextra)
