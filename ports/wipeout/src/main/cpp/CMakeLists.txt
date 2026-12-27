cmake_minimum_required(VERSION 3.22)
project(EmuGoWipeout C)

set(PORT ${CMAKE_CURRENT_SOURCE_DIR}/../../..)
set(GAME ${PORT}/wipeout-rewrite/src)
include(${PORT}/../common/src/main/cpp/sdl.cmake)
port_sdl(wipeout_sdl AUDIO)

file(GLOB GAME_SOURCES ${GAME}/wipeout/*.c)
list(APPEND GAME_SOURCES ${GAME}/input.c ${GAME}/mem.c ${GAME}/render_gl.c ${GAME}/system.c
    ${GAME}/types.c ${GAME}/utils.c)
set_source_files_properties(${GAME_SOURCES} PROPERTIES COMPILE_OPTIONS -w)

set(PORT_SOURCES platform.c)
if(ANDROID)
    list(APPEND PORT_SOURCES ${PORT_COMMON}/host.c)
else()
    list(APPEND PORT_SOURCES ${PC_MAIN})
endif()
add_library(emugo_wipeout SHARED ${GAME_SOURCES} ${PORT_SOURCES})
target_compile_options(emugo_wipeout PRIVATE -std=gnu11 -Wall)
target_compile_definitions(emugo_wipeout PRIVATE RENDERER_GL USE_GLES2)
# The GL folder here stands in for GLEW.
target_include_directories(emugo_wipeout PRIVATE . ${PORT_COMMON} ${PORT_SDL}/include ${GAME} ${GAME}/libs)
target_link_options(emugo_wipeout PRIVATE -Wl,--no-undefined)
target_link_libraries(emugo_wipeout PRIVATE wipeout_sdl GLESv3 m)
