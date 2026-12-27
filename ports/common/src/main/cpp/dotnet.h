/* For ports whose game is a .NET program: Mono inside the app. dotnet.cmake builds it in,
 * ../../../dotnet.gradle brings the runtime along and DotnetPortActivity unpacks it. */
#ifndef EMUGO_DOTNET_H
#define EMUGO_DOTNET_H
#include <stddef.h>

#include <mono/jit/jit.h>

/* Starts .NET for the game in the current folder; NULL if that fails. */
MonoDomain *port_dotnet_start(const char *name);
/* Loads the game's program from the current folder; NULL if that fails. */
MonoAssembly *port_dotnet_open(const char *file);
/* Runs its Main and returns the exit code. */
int port_dotnet_run(MonoDomain *domain, MonoAssembly *assembly);

/* The code (IL) of a method, writable, for changes in memory before it is first used; or NULL. */
unsigned char *port_method_code(MonoImage *image, const char *space, const char *type, const char *name,
                                int parameters, size_t *size);
/* Gives a method another, shorter body. */
void port_replace_method(MonoImage *image, const char *space, const char *type, const char *name, int parameters,
                         const unsigned char *il, size_t length);

/* The port's own library, and a function in it: port_<name> comes before <name>. */
void *port_self(void);
void *port_symbol(const char *name);

/* ---- Provided by the port ---- */

/* Where the game's native calls go; NULL leaves it to .NET. */
const void *port_pinvoke(const char *library, const char *entry);
#endif
