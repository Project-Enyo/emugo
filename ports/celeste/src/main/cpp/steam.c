/* The game asks Steam for its language and reports achievements. There is no Steam here: it gets the
 * device's language and otherwise polite answers. Steamworks.NET passes bool results as one byte
 * and out bools as four. */
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

uint8_t port_Init(void) { return 1; }
void port_Shutdown(void) {}
uint8_t port_RestartAppIfNecessary(uint32_t app) { (void)app; return 0; }
void port_RunCallbacks(void) {}

/* Only checked for null. */
void *port_SteamClient_(void) {
    static int client;
    return &client;
}

const char *port_ISteamApps_GetCurrentGameLanguage(void) {
    static const char *map[][2] = {
        {"pt", "brazilian"}, {"fr", "french"}, {"de", "german"}, {"it", "italian"}, {"ja", "japanese"},
        {"ko", "korean"}, {"ru", "russian"}, {"zh", "schinese"}, {"es", "spanish"},
    };
    const char *language = getenv("LANG");
    for (size_t i = 0; language && i < sizeof(map) / sizeof(map[0]); i++)
        if (strncmp(language, map[i][0], 2) == 0) return map[i][1];
    return "english";
}

uint8_t port_ISteamUserStats_GetAchievement(const char *name, int32_t *achieved) {
    (void)name;
    *achieved = 0;
    return 1;
}
uint8_t port_ISteamUserStats_SetAchievement(const char *name) { (void)name; return 1; }
uint8_t port_ISteamUserStats_RequestCurrentStats(void) { return 1; }
uint64_t port_ISteamUserStats_RequestGlobalStats(int32_t days) { (void)days; return 0; }
uint8_t port_ISteamUserStats_GetStat(const char *name, int32_t *data) { (void)name; *data = 0; return 0; }
uint8_t port_ISteamUserStats_SetStat(const char *name, int32_t data) { (void)name; (void)data; return 0; }
uint8_t port_ISteamUserStats_GetGlobalStat(const char *name, int64_t *data) { (void)name; *data = 0; return 0; }
uint8_t port_ISteamUserStats_StoreStats(void) { return 1; }
