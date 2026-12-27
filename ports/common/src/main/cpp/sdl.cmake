# SDL for a port, only the parts games need, with our config and our screen, controller and sound.
# port_sdl(<target> [AUDIO]) makes an object library of it; AUDIO adds sound output through SDL.
# Off Android (to try a game on a PC) there is no screen and no app side: EMUGO_OFFSCREEN.
set(PORT_COMMON ${CMAKE_CURRENT_LIST_DIR})
get_filename_component(PORT_SDL ${CMAKE_CURRENT_LIST_DIR}/../../../../sdl ABSOLUTE)

function(port_sdl target)
    cmake_parse_arguments(ARG "AUDIO" "" "" ${ARGN})
    set(S ${PORT_SDL}/src)
    file(GLOB sources
        ${S}/*.c ${S}/atomic/*.c ${S}/audio/*.c ${S}/audio/dummy/*.c
        ${S}/core/linux/SDL_threadprio.c ${S}/core/unix/*.c
        ${S}/cpuinfo/*.c ${S}/dynapi/*.c ${S}/events/*.c ${S}/file/*.c
        ${S}/filesystem/unix/*.c ${S}/haptic/*.c ${S}/haptic/dummy/*.c
        ${S}/hidapi/*.c ${S}/joystick/*.c ${S}/joystick/virtual/*.c
        ${S}/libm/*.c ${S}/loadso/dlopen/*.c ${S}/locale/*.c
        ${S}/locale/dummy/*.c ${S}/misc/*.c ${S}/misc/dummy/*.c
        ${S}/power/*.c ${S}/render/*.c ${S}/sensor/*.c ${S}/sensor/dummy/*.c
        ${S}/stdlib/*.c ${S}/thread/*.c ${S}/thread/pthread/*.c
        ${S}/timer/*.c ${S}/timer/unix/*.c ${S}/video/*.c ${S}/video/yuv2rgb/*.c)
    list(APPEND sources ${PORT_COMMON}/video.c)
    if(ARG_AUDIO)
        list(APPEND sources ${PORT_COMMON}/audio.c)
    endif()
    add_library(${target} OBJECT ${sources})
    set_property(TARGET ${target} PROPERTY POSITION_INDEPENDENT_CODE ON)
    # Our SDL_config.h has to come before SDL's own.
    target_include_directories(${target} PRIVATE ${PORT_COMMON} ${PORT_SDL}/include ${S} ${S}/video/khronos)
    # Built as for plain Linux: as for Android it would need SDL's Java side.
    target_compile_options(${target} PRIVATE -std=gnu11 -w -UANDROID -U__ANDROID__)
    target_compile_definitions(${target} PRIVATE _GNU_SOURCE=1)
    if(ANDROID)
        target_link_libraries(${target} PUBLIC android log dl m)
        if(ARG_AUDIO)
            target_compile_definitions(${target} PRIVATE EMUGO_AUDIO)
            target_link_libraries(${target} PUBLIC aaudio)
        endif()
    else()
        target_compile_definitions(${target} PRIVATE EMUGO_OFFSCREEN)
        target_link_libraries(${target} PUBLIC dl m pthread)
    endif()
endfunction()
