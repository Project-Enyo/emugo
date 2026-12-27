cmake_minimum_required(VERSION 3.22)
project(EmuGoCeleste C)

set(PORT ${CMAKE_CURRENT_SOURCE_DIR}/../../..)
set(FNA3D ${PORT}/fna3d)
set(MOJO ${PORT}/mojoshader)
# FMOD_DIR: the api folder of FMOD Engine. DOTNET_DIR: the unpacked .NET runtime pack.

include(${PORT}/../common/src/main/cpp/sdl.cmake)
port_sdl(celeste_sdl) # without sound: that is FMOD's

# FNA3D with OpenGL ES only
add_library(port_fna3d OBJECT
    ${FNA3D}/src/FNA3D.c ${FNA3D}/src/FNA3D_Driver_OpenGL.c ${FNA3D}/src/FNA3D_Image.c
    ${FNA3D}/src/FNA3D_PipelineCache.c ${FNA3D}/src/FNA3D_Tracing.c
    ${MOJO}/mojoshader.c ${MOJO}/mojoshader_effects.c ${MOJO}/mojoshader_common.c
    ${MOJO}/mojoshader_opengl.c ${MOJO}/profiles/mojoshader_profile_common.c
    ${MOJO}/profiles/mojoshader_profile_glsl.c)
target_include_directories(port_fna3d PRIVATE ${PORT_COMMON} ${PORT_SDL}/include ${FNA3D}/src ${FNA3D}/include ${MOJO})
target_compile_options(port_fna3d PRIVATE -std=gnu99 -w -fno-strict-aliasing)
target_compile_definitions(port_fna3d PRIVATE FNA3D_DRIVER_OPENGL
    MOJOSHADER_NO_VERSION_INCLUDE MOJOSHADER_USE_SDL_STDLIB MOJOSHADER_EFFECT_SUPPORT
    MOJOSHADER_DEPTH_CLIPPING MOJOSHADER_FLIP_RENDERTARGET MOJOSHADER_XNA4_VERTEX_TEXTURES
    SUPPORT_PROFILE_ARB1=0 SUPPORT_PROFILE_ARB1_NV=0 SUPPORT_PROFILE_BYTECODE=0 SUPPORT_PROFILE_D3D=0
    SUPPORT_PROFILE_METAL=0 SUPPORT_PROFILE_HLSL=0 SUPPORT_PROFILE_GLSPIRV=0 SUPPORT_PROFILE_SPIRV=0)

# As SDL: built as for plain Linux.
target_compile_options(port_fna3d PRIVATE -UANDROID -U__ANDROID__)

set(PORT_SOURCES fmod.c steam.c pinvoke.c)
if(ANDROID)
    list(APPEND PORT_SOURCES main.c ${PORT_COMMON}/host.c)
else()
    # A build without a screen, to try the game on a PC
    list(APPEND PORT_SOURCES ${PC_MAIN})
endif()
add_library(emugo_celeste SHARED ${PORT_SOURCES} $<TARGET_OBJECTS:celeste_sdl> $<TARGET_OBJECTS:port_fna3d>)
target_link_options(emugo_celeste PRIVATE -Wl,--no-undefined)
set_property(TARGET port_fna3d PROPERTY POSITION_INDEPENDENT_CODE ON)
target_compile_options(emugo_celeste PRIVATE -std=gnu11 -Wall)
target_include_directories(emugo_celeste PRIVATE . ${PORT_COMMON} ${FMOD_DIR}/core/inc ${FMOD_DIR}/studio/inc)
if(ANDROID)
    foreach(lib fmod fmodstudio)
        add_library(${lib} SHARED IMPORTED)
    endforeach()
    set_target_properties(fmod PROPERTIES IMPORTED_LOCATION ${FMOD_DIR}/core/lib/${ANDROID_ABI}/libfmod.so)
    set_target_properties(fmodstudio PROPERTIES IMPORTED_LOCATION ${FMOD_DIR}/studio/lib/${ANDROID_ABI}/libfmodstudio.so)
    add_library(mono SHARED IMPORTED)
    set_target_properties(mono PROPERTIES IMPORTED_LOCATION ${DOTNET_DIR}/native/libmonosgen-2.0.so)
    target_include_directories(emugo_celeste PRIVATE ${DOTNET_DIR}/native/include/mono-2.0)
    target_link_libraries(emugo_celeste PRIVATE fmodstudio fmod mono android log dl m)
else()
    target_link_libraries(emugo_celeste PRIVATE ${FMOD_LIBS} dl m pthread)
endif()
