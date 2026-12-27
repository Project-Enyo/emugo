#pragma once
#include <vulkan/vulkan.h>

#include "SDL.h"

namespace sdl3 {
const char* const* SDL_Vulkan_GetInstanceExtensions(uint32_t* count);
bool SDL_Vulkan_CreateSurface(SDL_Window* window, VkInstance instance, const VkAllocationCallbacks* allocator,
                              VkSurfaceKHR* surface);
}  // namespace sdl3
