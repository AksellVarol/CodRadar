# CodRadar native capture library (libcodradar.so)
cmake_minimum_required(VERSION 3.18.1)
project(codradar C)

set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -Wall -Wno-unused-variable -Wno-unused-function -fPIC")
add_definitions(-DANDROID -D_LITTLE_ENDIAN -DNO_DEBUG)

include_directories(${CMAKE_CURRENT_SOURCE_DIR} ${CMAKE_CURRENT_SOURCE_DIR}/zdtun)

# zdtun (LGPL-3.0-or-later, Emanuele Faranda) - vendored unmodified, see zdtun/COPYING
add_library(codradar SHARED
    capture.c
    cr_flows.c
    cr_dns.c
    cr_sig.c
    zdtun/zdtun.c
    zdtun/utils.c)

find_library(log-lib log)
target_link_libraries(codradar ${log-lib})
