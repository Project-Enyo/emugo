# Ghostship's build finds this as its SDL2: our own build of it, together with the app side.
set(SDL2_FOUND TRUE)
if(NOT TARGET SDL2)
    enable_language(C)
    include(${CMAKE_CURRENT_LIST_DIR}/../../../../../common/src/main/cpp/sdl.cmake)
    port_sdl(mario64_sdl AUDIO)
    add_library(SDL2 SHARED ${CMAKE_CURRENT_LIST_DIR}/../main.c ${PORT_COMMON}/host.c)
    set_target_properties(SDL2 PROPERTIES OUTPUT_NAME emugo_mario64)
    target_link_libraries(SDL2 PRIVATE mario64_sdl)
    # Ghostship includes <SDL2/SDL.h>.
    file(MAKE_DIRECTORY ${CMAKE_BINARY_DIR}/sdl)
    file(CREATE_LINK ${PORT_SDL}/include ${CMAKE_BINARY_DIR}/sdl/SDL2 SYMBOLIC)
    target_include_directories(SDL2 PRIVATE ${PORT_COMMON}
        PUBLIC ${PORT_SDL}/include ${CMAKE_BINARY_DIR}/sdl)
    set_target_properties(SDL2 PROPERTIES COMPILE_OPTIONS "-Wall")
    add_library(SDL2::SDL2 ALIAS SDL2)
endif()
set(SDL2_INCLUDE_DIRS ${PORT_SDL}/include ${CMAKE_BINARY_DIR}/sdl)
set(SDL2_LIBRARIES SDL2::SDL2)

set(HOST_CXX_COMPILER ${CMAKE_COMMAND} -P ${CMAKE_CURRENT_LIST_DIR}/no_keys.cmake --
    CACHE STRING "See no_keys.cmake" FORCE)

# The game and its extractor Torch both have a class SM64::Painting, laid out differently. The
# linker keeps one destructor for the two, and Torch crashed in the game's. Torch is only added
# later in Ghostship's build file, hence the delay.
cmake_language(DEFER DIRECTORY ${CMAKE_SOURCE_DIR} CALL
    target_compile_definitions torch PRIVATE Painting=TorchPainting)
