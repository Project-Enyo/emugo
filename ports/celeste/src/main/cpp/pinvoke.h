#ifndef EMUGO_PINVOKE_H
#define EMUGO_PINVOKE_H
/* pinvoke.c: where the game's native calls go; NULL leaves it to .NET. */
const void *port_pinvoke(const char *library, const char *entry);
#endif
