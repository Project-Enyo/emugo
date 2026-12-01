# EmuGo! dual GBA: mGBA's library and a libretro core with two linked systems.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(M_CORE_GB OFF CACHE BOOL "" FORCE)
set(M_CORE_GBA ON CACHE BOOL "" FORCE)
set(LIBMGBA_ONLY ON CACHE BOOL "" FORCE)
foreach(option USE_ZLIB USE_PNG USE_LIBZIP USE_MINIZIP USE_SQLITE3 USE_ELF USE_LUA USE_JSON_C
    USE_FREETYPE USE_LZMA USE_DISCORD_RPC USE_FFMPEG USE_EDITLINE USE_EPOXY ENABLE_SCRIPTING
    ENABLE_DEBUGGERS ENABLE_GDB_STUB BUILD_GL BUILD_GLES2 BUILD_GLES3 BUILD_LTO)
  set(${option} OFF CACHE BOOL "" FORCE)
endforeach()
add_subdirectory(${CMAKE_CURRENT_LIST_DIR}/../third_party/mgba mgba EXCLUDE_FROM_ALL)

add_library(emugo_dualgba SHARED ${CMAKE_CURRENT_LIST_DIR}/dualgba.c)
target_link_libraries(emugo_dualgba PRIVATE mgba)
target_include_directories(emugo_dualgba PRIVATE
    ${CMAKE_CURRENT_LIST_DIR}/../third_party/mgba/include
    ${CMAKE_BINARY_DIR}/mgba/include)
set_target_properties(emugo_dualgba PROPERTIES C_STANDARD 11)
# The core must see mGBA's structures exactly as the library was compiled.
get_target_property(MGBA_DEFINITIONS mgba COMPILE_DEFINITIONS)
target_compile_definitions(emugo_dualgba PRIVATE ${MGBA_DEFINITIONS})
