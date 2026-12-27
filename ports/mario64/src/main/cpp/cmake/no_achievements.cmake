# Ghostship's build file includes this at its start. Once it has listed its sources, the ones for its
# achievements give way to achievements.cpp, which has none. So Ghostship itself stays unchanged.
set(EMUGO_ACHIEVEMENTS "${CMAKE_CURRENT_LIST_DIR}/../achievements.cpp")

function(emugo_no_achievements)
    get_target_property(sources Ghostship SOURCES)
    foreach(file src/port/mods/achievements/Achievements.cpp
            src/port/mods/achievements/GhostshipMenuAchievements.cpp src/port/ui/AchievementsWindow.cpp)
        if(NOT file IN_LIST sources)
            message(FATAL_ERROR "Ghostship has no ${file} any more; see no_achievements.cmake")
        endif()
        list(REMOVE_ITEM sources ${file})
    endforeach()
    set_target_properties(Ghostship PROPERTIES SOURCES "${sources};${EMUGO_ACHIEVEMENTS}")
endfunction()

cmake_language(DEFER CALL emugo_no_achievements)
