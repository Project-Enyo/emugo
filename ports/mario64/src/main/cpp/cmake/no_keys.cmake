# Stands in for the computer's C++ compiler, which Ghostship's build needs for one small tool: the
# tool writes the keys of trusted mod authors into a header. The port loads no mods, so instead of
# the tool this makes a script that writes an empty list.
math(EXPR last "${CMAKE_ARGC} - 1")
foreach(i RANGE ${last})
    if(CMAKE_ARGV${i} STREQUAL "-o")
        math(EXPR next "${i} + 1")
        set(tool "${CMAKE_ARGV${next}}")
    endif()
endforeach()
file(WRITE "${tool}" [[#!/bin/sh
cat > "$1" <<'END'
#pragma once
#include <array>
#include <cstddef>
#include <string_view>
struct DefaultKey {
    std::string_view name;
    std::string_view data;
};
inline constexpr std::array<DefaultKey, 0> AllDefaultKeys{};
inline constexpr std::size_t AllDefaultKeysSize = 0;
END
]])
file(CHMOD "${tool}" PERMISSIONS OWNER_READ OWNER_WRITE OWNER_EXECUTE)
