# Butterscotch's own build file calls this right after project(). What Deltarune needs on top is added
# once that file is through, so the submodule stays as it is.
set(DELTARUNE ${CMAKE_CURRENT_LIST_DIR})

function(add_deltarune)
    get_target_property(sources butterscotch SOURCES)
    list(FILTER sources EXCLUDE REGEX "null_video\\.c$")
    list(APPEND sources ${DELTARUNE}/menus.c ${DELTARUNE}/video.c)
    set_target_properties(butterscotch PROPERTIES SOURCES "${sources}")
    target_link_options(butterscotch PRIVATE -Wl,--wrap=VM_create)
    target_link_libraries(butterscotch PRIVATE mediandk)
endfunction()

cmake_language(DEFER CALL add_deltarune)
