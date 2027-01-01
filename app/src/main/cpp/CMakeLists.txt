cmake_minimum_required(VERSION 3.22)
project(archivekeys C)

# libsecp256k1 from Bitcoin Core 32.1, src/secp256k1, unchanged. Only the files that are needed.
add_library(archivekeys SHARED
    keys.c
    secp256k1/src/secp256k1.c
    secp256k1/src/precomputed_ecmult.c
    secp256k1/src/precomputed_ecmult_gen.c)
target_include_directories(archivekeys PRIVATE secp256k1 secp256k1/include)
target_compile_definitions(archivekeys PRIVATE
    ENABLE_MODULE_RECOVERY=1 ECMULT_WINDOW_SIZE=15 COMB_BLOCKS=43 COMB_TEETH=6)
if(CMAKE_SYSTEM_PROCESSOR MATCHES "x86_64")
    target_compile_definitions(archivekeys PRIVATE USE_ASM_X86_64=1)
endif()
target_compile_options(archivekeys PRIVATE -O3 -fvisibility=hidden)
target_link_options(archivekeys PRIVATE -Wl,-z,max-page-size=16384)
