/* What melonDS's OpenGL renderer needs from desktop OpenGL, on top of OpenGL ES 3.2.
 * melonDS includes it as MELONDS_GL_HEADER. */
#pragma once
#include <GLES3/gl32.h>
#include <stdlib.h>
#include <string.h>

#include <string>
#include <vector>

#define GL_UNSIGNED_SHORT_1_5_5_5_REV 0x8366
#define GL_WRITE_ONLY 0x88B9

namespace es {
inline void DrawBuffer(GLenum buffer) { glDrawBuffers(1, &buffer); }

inline void* MapBuffer(GLenum target, GLenum) {
    GLint size = 0;
    glGetBufferParameteriv(target, GL_BUFFER_SIZE, &size);
    return glMapBufferRange(target, 0, size, GL_MAP_WRITE_BIT | GL_MAP_INVALIDATE_BUFFER_BIT);
}

/* The DS has red in the lowest bits and the opaque bit on top; ES knows only the reverse. */
inline const void* Colors(const void* data, int count) {
    static thread_local std::vector<uint16_t> out;
    if (!data) return data;
    const uint16_t* in = static_cast<const uint16_t*>(data);
    if (out.size() < size_t(count)) out.resize(count);
    for (int i = 0; i < count; i++) {
        uint16_t c = in[i];
        out[i] = uint16_t((c & 31) << 11 | (c >> 5 & 31) << 6 | (c >> 10 & 31) << 1 | c >> 15);
    }
    return out.data();
}

inline void TexImage2D(GLenum target, GLint level, GLint internal, GLsizei w, GLsizei h, GLint border,
                       GLenum format, GLenum type, const void* data) {
    if (type == GL_UNSIGNED_SHORT_1_5_5_5_REV) {
        data = Colors(data, w * h);
        type = GL_UNSIGNED_SHORT_5_5_5_1;
    }
    glTexImage2D(target, level, internal, w, h, border, format, type, data);
}

inline void TexSubImage2D(GLenum target, GLint level, GLint x, GLint y, GLsizei w, GLsizei h,
                          GLenum format, GLenum type, const void* data) {
    if (type == GL_UNSIGNED_SHORT_1_5_5_5_REV) {
        data = Colors(data, w * h);
        type = GL_UNSIGNED_SHORT_5_5_5_1;
    }
    glTexSubImage2D(target, level, x, y, w, h, format, type, data);
}

inline void TexImage3D(GLenum target, GLint level, GLint internal, GLsizei w, GLsizei h, GLsizei d,
                       GLint border, GLenum format, GLenum type, const void* data) {
    if (type == GL_UNSIGNED_SHORT_1_5_5_5_REV) {
        data = Colors(data, w * h * d);
        type = GL_UNSIGNED_SHORT_5_5_5_1;
    }
    glTexImage3D(target, level, internal, w, h, d, border, format, type, data);
}

inline void TexSubImage3D(GLenum target, GLint level, GLint x, GLint y, GLint z, GLsizei w, GLsizei h,
                          GLsizei d, GLenum format, GLenum type, const void* data) {
    if (type == GL_UNSIGNED_SHORT_1_5_5_5_REV) {
        data = Colors(data, w * h * d);
        type = GL_UNSIGNED_SHORT_5_5_5_1;
    }
    glTexSubImage3D(target, level, x, y, z, w, h, d, format, type, data);
}

inline void ReadPixels(GLint x, GLint y, GLsizei w, GLsizei h, GLenum format, GLenum type, void* data) {
    if (type != GL_UNSIGNED_SHORT_1_5_5_5_REV) {
        glReadPixels(x, y, w, h, format, type, data);
        return;
    }
    static thread_local std::vector<uint8_t> in;
    in.resize(size_t(w) * h * 4);
    glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, in.data());
    uint16_t* out = static_cast<uint16_t*>(data);
    for (size_t i = 0; i < size_t(w) * h; i++) {
        const uint8_t* c = &in[i * 4];
        out[i] = uint16_t(c[0] >> 3 | (c[1] >> 3) << 5 | (c[2] >> 3) << 10 | (c[3] >> 7) << 15);
    }
}

/* ES has no glBindFragDataLocation: each output of a fragment shader gets its place in the text,
 * in the order they are declared, which is the order melonDS binds them in. */
inline void ShaderSource(GLuint shader, GLsizei count, const char* const* text, const GLint*) {
    /* melonDS needs 3.2. Where there is less, only the pictures are put on the display with this. */
    GLint major = 0, minor = 0;
    glGetIntegerv(GL_MAJOR_VERSION, &major);
    glGetIntegerv(GL_MINOR_VERSION, &minor);
    std::string in, out = std::string(major * 10 + minor >= 32 ? "#version 320 es\n" : "#version 300 es\n") +
        "precision highp float; precision highp int; precision highp sampler2D;\n"
        "precision highp sampler2DArray; precision highp isampler2D; precision highp usampler2D;\n"
        "precision highp usampler2DArray;\n";
    for (GLsizei i = 0; i < count; i++) in += text[i];
    GLint type = 0;
    glGetShaderiv(shader, GL_SHADER_TYPE, &type);
    int outputs = 0;
    for (size_t at = 0; at < in.size();) {
        size_t end = in.find('\n', at);
        if (end == std::string::npos) end = in.size();
        std::string line = in.substr(at, end - at);
        at = end + 1;
        if (line.compare(0, 8, "#version") == 0) line.clear();
        if (type == GL_FRAGMENT_SHADER && line.compare(0, 9, "out vec4 ") == 0)
            line = "layout(location = " + std::to_string(outputs++) + ") " + line;
        out += line + "\n";
    }
    const char* source = out.c_str();
    glShaderSource(shader, 1, &source, nullptr);
}
}

#define glDrawBuffer es::DrawBuffer
#define glMapBuffer es::MapBuffer
#define glClearDepth glClearDepthf
#define glDepthRange glDepthRangef
#define glBindFragDataLocation(program, location, name) ((void)0)
#define glTexImage2D(...) es::TexImage2D(__VA_ARGS__)
#define glTexSubImage2D(...) es::TexSubImage2D(__VA_ARGS__)
#define glTexImage3D(...) es::TexImage3D(__VA_ARGS__)
#define glTexSubImage3D(...) es::TexSubImage3D(__VA_ARGS__)
#define glReadPixels es::ReadPixels
#define glShaderSource es::ShaderSource
