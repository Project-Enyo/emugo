# .NET for a port whose game is a .NET program: port_dotnet(<target>). DOTNET_DIR is the unpacked
# runtime pack, which common/dotnet.gradle provides.
function(port_dotnet target)
    target_sources(${target} PRIVATE ${PORT_COMMON}/dotnet.c)
    target_include_directories(${target} PRIVATE ${DOTNET_DIR}/native/include/mono-2.0)
    add_library(mono SHARED IMPORTED)
    if(ANDROID)
        set_target_properties(mono PROPERTIES IMPORTED_LOCATION ${DOTNET_DIR}/native/libmonosgen-2.0.so)
    else()
        set_target_properties(mono PROPERTIES IMPORTED_LOCATION ${DOTNET_DIR}/native/libcoreclr.so)
    endif()
    target_link_libraries(${target} PRIVATE mono dl m)
endfunction()
