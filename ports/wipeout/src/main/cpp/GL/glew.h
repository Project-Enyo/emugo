/* Stands in for GLEW, which wipeout-rewrite expects on desktops: here OpenGL ES 3.0. */
#ifndef EMUGO_GLEW_H
#define EMUGO_GLEW_H
#include <GLES3/gl3.h>
#include <GLES2/gl2ext.h>

static int glewExperimental;
static inline void glewInit(void) { (void)glewExperimental; }
/* Only for a debug dump of the textures, which OpenGL ES cannot do. */
#define glGetTexImage(...) ((void)0)
#endif
