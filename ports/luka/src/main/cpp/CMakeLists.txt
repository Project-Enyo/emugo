cmake_minimum_required(VERSION 3.31)
project(EmuGoLuka C CXX)

include(${CMAKE_CURRENT_SOURCE_DIR}/../../../../common/src/main/cpp/sdl.cmake)
port_sdl(luka_sdl AUDIO)

# ReLuka with our changes, in a copy: original.patch gives it the look of the original game, and lets
# it run on Android and Vulkan 1.1.
find_program(GIT git NO_CMAKE_FIND_ROOT_PATH REQUIRED)
set(ORIGINAL ${CMAKE_CURRENT_SOURCE_DIR}/../../../reluka)
set(RELUKA ${CMAKE_CURRENT_BINARY_DIR}/reluka-src)
set(CHANGES ${CMAKE_CURRENT_SOURCE_DIR}/original.patch)
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${CHANGES} ${ORIGINAL}/CMakeLists.txt)
file(REMOVE_RECURSE ${RELUKA})
file(COPY ${ORIGINAL}/CMakeLists.txt ${ORIGINAL}/cmake ${ORIGINAL}/src ${ORIGINAL}/shaders DESTINATION ${RELUKA})
execute_process(COMMAND ${CMAKE_COMMAND} -E env GIT_DIR=${RELUKA}/none ${GIT} apply ${CHANGES}
                WORKING_DIRECTORY ${RELUKA} COMMAND_ERROR_IS_FATAL ANY)

set(FETCHCONTENT_SOURCE_DIR_SDL3 ${CMAKE_CURRENT_SOURCE_DIR}/sdl3)
set(RELUKA_INDIGO ON) # a console: no Exit, no display settings
file(GLOB NDK_GLSLC ${ANDROID_NDK}/shader-tools/*/glslc*)
set(GLSLC ${NDK_GLSLC} CACHE FILEPATH "" FORCE)
add_subdirectory(${RELUKA} reluka EXCLUDE_FROM_ALL)
# Only Vulkan 1.1 is there on every device that the port can run on.
target_compile_definitions(reluka PRIVATE VMA_VULKAN_VERSION=1001000)
# Lua 5.0 keeps the text of a string behind its header, which Android's checks take for an overflow.
target_compile_options(lua50 PRIVATE -U_FORTIFY_SOURCE)

add_library(emugo_luka SHARED luka.cpp sdl3.cpp ${PORT_COMMON}/host.c)
target_compile_features(emugo_luka PRIVATE cxx_std_20)
target_compile_options(emugo_luka PRIVATE -Wall)
target_include_directories(emugo_luka PRIVATE . ${PORT_COMMON} ${PORT_SDL}/include)
target_link_options(emugo_luka PRIVATE -Wl,--no-undefined)
target_link_libraries(emugo_luka PRIVATE reluka luka_sdl vulkan)
