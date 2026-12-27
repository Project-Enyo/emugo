/* Takes the place of Ghostship's achievements: there are none, no page for them in its menu and no
 * window. What an earlier version kept in a save stays there. See cmake/no_achievements.cmake. */
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

#include "port/mods/achievements/Achievements.h"
#include "port/ui/AchievementsWindow.h"
#include "port/ui/GhostshipMenu.h"

std::unordered_map<std::string, Achievement> gAchievementList;
std::unordered_map<std::string, AchievementProgress> gAchievementProgress;

AchievementProgress* Achievement_GetProgress(const std::string& id) {
    return &gAchievementProgress[id];
}

bool Achievement_SystemActive() {
    return false;
}

void Achievement_Progress(const std::string&, int32_t) {
}

namespace GhostshipGui {
void GhostshipMenu::AddMenuAchievements() {
    RemoveWidget({ "Settings", "Notifications", SECTION_COLUMN_1 }, "Test Achievement Notification");
}
} // namespace GhostshipGui

/* It may have been open when an earlier version was closed. */
void AchievementsWindow::OnInit(const nlohmann::json&) {
    Hide();
}

void AchievementsWindow::UpdateElement() {
}

void AchievementsWindow::DrawElement() {
}
