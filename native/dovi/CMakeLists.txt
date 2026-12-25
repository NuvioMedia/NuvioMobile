cmake_minimum_required(VERSION 3.22.1)
project(dovi_bridge LANGUAGES CXX)

set(dovi_archive "${CMAKE_CURRENT_SOURCE_DIR}/libdovi/${ANDROID_ABI}/libdovi.a")
if(NOT EXISTS "${dovi_archive}")
    message(FATAL_ERROR "Missing libdovi archive for ${ANDROID_ABI}: ${dovi_archive}")
endif()

add_library(dovi_static STATIC IMPORTED)
set_target_properties(dovi_static PROPERTIES
    IMPORTED_LOCATION "${dovi_archive}"
    INTERFACE_INCLUDE_DIRECTORIES "${CMAKE_CURRENT_SOURCE_DIR}/libdovi/include"
)

add_library(dovi_bridge SHARED dovi_bridge.cpp hdr10plus.cpp)
target_compile_features(dovi_bridge PRIVATE cxx_std_17)
target_compile_options(dovi_bridge PRIVATE
    -Wall -Wextra -Werror -fvisibility=hidden -ffunction-sections -fdata-sections
)
target_link_options(dovi_bridge PRIVATE
    -Wl,--gc-sections,--exclude-libs,ALL,-z,max-page-size=16384,-z,defs
)
target_link_libraries(dovi_bridge PRIVATE dovi_static log)
