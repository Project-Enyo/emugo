# Takes the place of SDL 3, which ReLuka's build would download; see SDL3/SDL.h.
add_library(emugo_sdl3 INTERFACE)
add_library(SDL3::SDL3 ALIAS emugo_sdl3)
target_include_directories(emugo_sdl3 INTERFACE ${CMAKE_CURRENT_SOURCE_DIR})
