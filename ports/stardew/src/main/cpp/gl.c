/* MonoGame draws with the desktop's OpenGL, Android has OpenGL ES 3. They differ little for a 2D
 * game: this hands out OpenGL ES's functions, with replacements where it lacks something. */
#include <GLES3/gl3.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "SDL_video.h"
#include "stardew.h"

/* Only on the desktop. */
#define TEXTURE_BORDER_COLOR 0x1004
#define CLAMP_TO_BORDER 0x812D
#define TEXTURE_LOD_BIAS 0x8501
#define SAMPLES_PASSED 0x8914
#define DEPTH_CLAMP 0x864F
#define DEPTH_COMPONENT32 0x81A7

/* The size of each texture, for reading it back: OpenGL ES 3.0 does not tell. */
static struct { int width, height; } *sizes;
static GLuint size_count;

static GLuint bound_texture(void) {
    GLint texture = 0;
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &texture);
    return (GLuint)texture;
}

static void tex_image(GLenum target, GLint level, GLint internal, GLsizei width, GLsizei height, GLint border,
                      GLenum format, GLenum type, const void *data) {
    if (target == GL_TEXTURE_2D && level == 0) {
        GLuint texture = bound_texture();
        if (texture >= size_count) {
            GLuint count = texture * 2 + 64;
            sizes = realloc(sizes, count * sizeof(*sizes));
            memset(sizes + size_count, 0, (count - size_count) * sizeof(*sizes));
            size_count = count;
        }
        sizes[texture].width = width;
        sizes[texture].height = height;
    }
    glTexImage2D(target, level, internal, width, height, border, format, type, data);
}

/* Reads by way of a framebuffer, as whole RGBA pixels, the format of all the game's textures. */
static void get_tex_image(GLenum target, GLint level, GLenum format, GLenum type, void *out) {
    GLuint texture = bound_texture(), framebuffer;
    if (target != GL_TEXTURE_2D || format != GL_RGBA || type != GL_UNSIGNED_BYTE || texture >= size_count) {
        fprintf(stderr, "Cannot read a texture of format %x\n", format);
        return;
    }
    GLint old;
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &old);
    glGenFramebuffers(1, &framebuffer);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
    glFramebufferTexture2D(GL_READ_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, level);
    int width = sizes[texture].width >> level, height = sizes[texture].height >> level;
    glReadPixels(0, 0, width ? width : 1, height ? height : 1, format, type, out);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, (GLuint)old);
    glDeleteFramebuffers(1, &framebuffer);
}

static void get_compressed_tex_image(GLenum target, GLint level, void *out) {
    (void)target, (void)level, (void)out;
    fprintf(stderr, "Cannot read a compressed texture\n");
}

static void tex_parameteri(GLenum target, GLenum name, GLint value) {
    if (name == TEXTURE_LOD_BIAS) return;
    glTexParameteri(target, name, value == CLAMP_TO_BORDER ? GL_CLAMP_TO_EDGE : value);
}

static void tex_parameterf(GLenum target, GLenum name, GLfloat value) {
    if (name != TEXTURE_LOD_BIAS) glTexParameterf(target, name, value);
}

static void tex_parameterfv(GLenum target, GLenum name, const GLfloat *values) {
    if (name != TEXTURE_BORDER_COLOR) glTexParameterfv(target, name, values);
}

static void enable(GLenum what) {
    if (what != DEPTH_CLAMP) glEnable(what);
}

static void disable(GLenum what) {
    if (what != DEPTH_CLAMP) glDisable(what);
}

static void clear_depth(double depth) { glClearDepthf((GLfloat)depth); }
static void depth_range(double near, double far) { glDepthRangef((GLfloat)near, (GLfloat)far); }
static void draw_buffer(GLenum buffer) { glDrawBuffers(1, &buffer); }
static void polygon_mode(GLenum face, GLenum mode) { (void)face, (void)mode; }

/* The game waits for the graphics after every texture it loads. With one thread nothing needs it. */
static void finish(void) {}

static void renderbuffer_storage(GLenum target, GLenum format, GLsizei width, GLsizei height) {
    glRenderbufferStorage(target, format == DEPTH_COMPONENT32 ? GL_DEPTH_COMPONENT24 : format, width, height);
}

static void *map_buffer(GLenum target, GLenum access) {
    (void)access; /* only ever to read */
    GLint size = 0;
    glGetBufferParameteriv(target, GL_BUFFER_SIZE, &size);
    return glMapBufferRange(target, 0, size, GL_MAP_READ_BIT);
}

static void begin_query(GLenum target, GLuint query) {
    glBeginQuery(target == SAMPLES_PASSED ? GL_ANY_SAMPLES_PASSED : target, query);
}

static void end_query(GLenum target) { glEndQuery(target == SAMPLES_PASSED ? GL_ANY_SAMPLES_PASSED : target); }

/* MonoGame reads the version from the first characters. */
static const GLubyte *get_string(GLenum name) {
    return name == GL_VERSION ? (const GLubyte *)"3.0 on OpenGL ES" : glGetString(name);
}

/* The shaders ask for medium precision on OpenGL ES, which is too little for large textures. */
static void shader_source(GLuint shader, GLsizei count, const GLchar *const *parts, const GLint *lengths) {
    char **copies = calloc((size_t)count, sizeof(char *));
    for (GLsizei i = 0; i < count; i++) {
        size_t length = lengths && lengths[i] >= 0 ? (size_t)lengths[i] : strlen(parts[i]);
        copies[i] = malloc(length + 1);
        memcpy(copies[i], parts[i], length);
        copies[i][length] = 0;
        for (char *at = copies[i]; (at = strstr(at, "mediump"));) memcpy(at, "highp  ", 7);
    }
    glShaderSource(shader, count, (const GLchar *const *)copies, NULL);
    for (GLsizei i = 0; i < count; i++) free(copies[i]);
    free(copies);
}

void *gl_function(const char *name) {
    static const struct {
        const char *name;
        void *function;
    } ours[] = {
        {"glTexImage2D", (void *)tex_image},
        {"glGetTexImage", (void *)get_tex_image},
        {"glGetCompressedTexImage", (void *)get_compressed_tex_image},
        {"glTexParameteri", (void *)tex_parameteri},
        {"glTexParameterf", (void *)tex_parameterf},
        {"glTexParameterfv", (void *)tex_parameterfv},
        {"glEnable", (void *)enable},
        {"glDisable", (void *)disable},
        {"glClearDepth", (void *)clear_depth},
        {"glDepthRange", (void *)depth_range},
        {"glDrawBuffer", (void *)draw_buffer},
        {"glPolygonMode", (void *)polygon_mode},
        {"glFinish", (void *)finish},
        {"glRenderbufferStorage", (void *)renderbuffer_storage},
        {"glMapBuffer", (void *)map_buffer},
        {"glBeginQuery", (void *)begin_query},
        {"glEndQuery", (void *)end_query},
        {"glGetString", (void *)get_string},
        {"glShaderSource", (void *)shader_source},
    };
    /* MonoGame asks for these with fallbacks. Some drivers return an address for any name. */
    static const char *missing[] = {"glMakeCurrent", "glDrawElementsInstancedBaseInstance",
                                    "glBlendFuncSeparatei", "glBlendEquationSeparatei"};
    for (size_t i = 0; i < sizeof(ours) / sizeof(ours[0]); i++)
        if (strcmp(name, ours[i].name) == 0) return ours[i].function;
    for (size_t i = 0; i < sizeof(missing) / sizeof(missing[0]); i++)
        if (strcmp(name, missing[i]) == 0) return NULL;
    return SDL_GL_GetProcAddress(name);
}
