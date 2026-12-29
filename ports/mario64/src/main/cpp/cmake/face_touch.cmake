# Adds face_touch.cpp to Ghostship, and lets it step in where the game calls the code of Mario's face.
set(EMUGO_FACE_TOUCH "${CMAKE_CURRENT_LIST_DIR}/../face_touch.cpp")

function(emugo_face_touch)
    target_sources(Ghostship PRIVATE ${EMUGO_FACE_TOUCH})
    target_link_options(Ghostship PRIVATE -Wl,--wrap=gd_copy_p1_contpad -Wl,--wrap=gd_vblank)
endfunction()

cmake_language(DEFER CALL emugo_face_touch)
