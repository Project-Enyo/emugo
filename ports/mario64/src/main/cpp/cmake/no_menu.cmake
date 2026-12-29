# Adds no_menu.cpp to Ghostship, and lets it step in where Ghostship sets up its menu.
set(EMUGO_NO_MENU "${CMAKE_CURRENT_LIST_DIR}/../no_menu.cpp")

function(emugo_no_menu)
    target_sources(Ghostship PRIVATE ${EMUGO_NO_MENU})
    target_link_options(Ghostship PRIVATE -Wl,--wrap=_ZN12GhostshipGui9SetupMenuEv)
endfunction()

cmake_language(DEFER CALL emugo_no_menu)
