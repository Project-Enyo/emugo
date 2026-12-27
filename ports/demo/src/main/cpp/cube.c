/* A spinning cube with a colour at each corner: an ordinary SDL program for OpenGL ES 3. What is
 * different from one for the computer is that main() is called port_main(), and that EmuGo! finds
 * the other player. The left stick or a finger turns the cube, and A opens Play together: then
 * there is a cube for each player. */
#include <GLES3/gl3.h>
#include <arpa/inet.h>
#include <math.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include "SDL.h"
#include "port.h"

static const char *VERTEX =
    "#version 300 es\n"
    "uniform mat4 transform;\n"
    "layout(location = 0) in vec3 corner;\n"
    "out vec3 colour;\n"
    "void main() {\n"
    "    gl_Position = transform * vec4(corner, 1.0);\n"
    "    colour = corner * 0.5 + 0.5;\n"
    "}\n";
static const char *FRAGMENT =
    "#version 300 es\n"
    "precision mediump float;\n"
    "in vec3 colour;\n"
    "out vec4 pixel;\n"
    "void main() { pixel = vec4(colour, 1.0); }\n";

static const GLfloat CORNERS[] = {
    -1, -1, -1,   1, -1, -1,   1, 1, -1,   -1, 1, -1,
    -1, -1,  1,   1, -1,  1,   1, 1,  1,   -1, 1,  1,
};
static const GLubyte TRIANGLES[] = {
    0, 2, 1, 0, 3, 2,   4, 5, 6, 4, 6, 7,   0, 1, 5, 0, 5, 4,
    3, 7, 6, 3, 6, 2,   0, 4, 7, 0, 7, 3,   1, 2, 6, 1, 6, 5,
};

static GLuint make_program(void) {
    const char *sources[] = {VERTEX, FRAGMENT};
    const GLenum types[] = {GL_VERTEX_SHADER, GL_FRAGMENT_SHADER};
    GLuint program = glCreateProgram();
    for (int i = 0; i < 2; i++) {
        GLuint shader = glCreateShader(types[i]);
        glShaderSource(shader, 1, &sources[i], NULL);
        glCompileShader(shader);
        glAttachShader(program, shader);
        glDeleteShader(shader);
    }
    glLinkProgram(program);
    GLint linked;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    if (linked) return program;
    char log[1024] = "";
    glGetProgramInfoLog(program, sizeof(log), NULL, log);
    SDL_Log("Shader: %s", log);
    return 0;
}

/* Turned by x and y, moved to the side and away, seen in perspective. In OpenGL's column
 * order. */
static void set_transform(GLint location, float x, float y, float side, float distance,
                          float aspect) {
    const float near = 1, far = 20, zoom = 2.2f;
    float cx = cosf(x), sx = sinf(x), cy = cosf(y), sy = sinf(y);
    float depth = (far + near) / (near - far), offset = 2 * far * near / (near - far);
    float turned[3][3] = {{cy, sx * sy, -cx * sy}, {0, cx, sx}, {sy, -sx * cy, cx * cy}};
    GLfloat m[16];
    for (int i = 0; i < 3; i++) {
        m[i * 4] = turned[i][0] * zoom / aspect;
        m[i * 4 + 1] = turned[i][1] * zoom;
        m[i * 4 + 2] = turned[i][2] * depth;
        m[i * 4 + 3] = -turned[i][2];
    }
    m[12] = side * zoom / aspect;
    m[13] = 0;
    m[14] = -distance * depth + offset;
    m[15] = distance;
    glUniformMatrix4fv(location, 1, GL_FALSE, m);
}

/* ---- Playing together ----
 * EmuGo! connects the two devices and carries the packets. To the game the other one looks like a
 * program on this device: the host waits at PORT, the guest sends there, and the host answers to
 * where that came from. PORT is the one in EmuGo!'s Ports.java. */
#define PORT 24643

static struct {
    int socket, player;
    struct sockaddr_in address; /* the other player's */
    bool met;
    Uint32 heard;
    float x, y; /* how the other cube is turned */
} net = {.socket = -1};

static void open_net(int player) {
    if (net.socket >= 0) close(net.socket);
    memset(&net, 0, sizeof(net));
    net.socket = -1;
    net.player = player;
    if (player == PORT_ALONE) return;
    struct sockaddr_in here = {.sin_family = AF_INET, .sin_port = htons(PORT)};
    here.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    net.socket = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK, 0);
    if (player == PORT_GUEST) net.address = here;
    else if (bind(net.socket, (struct sockaddr *)&here, sizeof(here)) != 0) SDL_Log("Port %d is taken", PORT);
}

/* Once per frame: tells the other player how this cube is turned. Whether there is another one. */
static bool exchange(float x, float y) {
    if (port_player() != net.player) open_net(port_player());
    if (net.socket < 0) return false;
    float packet[2];
    struct sockaddr_in from;
    socklen_t length = sizeof(from);
    while (recvfrom(net.socket, packet, sizeof(packet), 0, (struct sockaddr *)&from, &length) == sizeof(packet)) {
        if (net.player == PORT_HOST) net.address = from;
        net.met = true;
        net.heard = SDL_GetTicks();
        net.x = packet[0];
        net.y = packet[1];
        length = sizeof(from);
    }
    packet[0] = x;
    packet[1] = y;
    if (net.address.sin_port)
        sendto(net.socket, packet, sizeof(packet), 0, (struct sockaddr *)&net.address, sizeof(net.address));
    return net.met && SDL_GetTicks() - net.heard < 3000;
}

/* No sound, so nothing to do. With port_sdl(... AUDIO) SDL's sound stops by itself. */
void port_audio_pause(bool paused) { (void)paused; }
void port_audio_end(void) {}

int port_main(void) {
    if (SDL_Init(SDL_INIT_VIDEO | SDL_INIT_GAMECONTROLLER) != 0) {
        SDL_Log("SDL: %s", SDL_GetError());
        return 1;
    }
    SDL_GL_SetAttribute(SDL_GL_DEPTH_SIZE, 24);
    SDL_Window *window = SDL_CreateWindow("Cube", 0, 0, 1280, 720, SDL_WINDOW_OPENGL);
    SDL_GLContext context = window ? SDL_GL_CreateContext(window) : NULL;
    if (!context) {
        SDL_Log("Window: %s", SDL_GetError());
        return 1;
    }
    GLuint program = make_program(), buffers[2];
    if (!program) return 1;
    glUseProgram(program);
    GLint transform = glGetUniformLocation(program, "transform");
    glGenBuffers(2, buffers);
    glBindBuffer(GL_ARRAY_BUFFER, buffers[0]);
    glBufferData(GL_ARRAY_BUFFER, sizeof(CORNERS), CORNERS, GL_STATIC_DRAW);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1]);
    glBufferData(GL_ELEMENT_ARRAY_BUFFER, sizeof(TRIANGLES), TRIANGLES, GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 0, NULL);
    glEnable(GL_DEPTH_TEST);
    glEnable(GL_CULL_FACE);
    glClearColor(0.08f, 0.08f, 0.1f, 1);

    SDL_GameController *pad = NULL;
    float x = 0.5f, y = 0;
    int fingers = 0;
    Uint32 last = SDL_GetTicks();
    for (bool running = true; running;) {
        /* The player left the game: SDL_QUIT comes from EmuGo!'s game menu too. */
        for (SDL_Event event; SDL_PollEvent(&event);) {
            if (event.type == SDL_QUIT) running = false;
            if (event.type == SDL_CONTROLLERDEVICEADDED && !pad)
                pad = SDL_GameControllerOpen(event.cdevice.which);
            if (event.type == SDL_CONTROLLERBUTTONDOWN && event.cbutton.button == SDL_CONTROLLER_BUTTON_A)
                port_play_together();
            if (event.type == SDL_FINGERDOWN) fingers++;
            if (event.type == SDL_FINGERUP) fingers--;
            if (event.type == SDL_FINGERMOTION) { /* once across the screen is one turn */
                x += event.tfinger.dy * 2 * (float)M_PI;
                y += event.tfinger.dx * 2 * (float)M_PI;
            }
        }
        /* While the menu is open the program stands still inside SDL_GL_SwapWindow. */
        Uint32 now = SDL_GetTicks();
        float seconds = SDL_min(now - last, 100) / 1000.0f;
        last = now;
        /* It spins by itself while no finger holds it, and the left stick pushes it. */
        float push_x = 0, push_y = 0;
        if (pad) {
            push_x = SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_LEFTY) / 32768.0f;
            push_y = SDL_GameControllerGetAxis(pad, SDL_CONTROLLER_AXIS_LEFTX) / 32768.0f;
        }
        float spin = fingers > 0 ? 0 : 1;
        x += (0.4f * spin + 4 * push_x) * seconds;
        y += (0.8f * spin + 4 * push_y) * seconds;
        bool together = exchange(x, y);

        int width, height;
        SDL_GL_GetDrawableSize(window, &width, &height);
        glViewport(0, 0, width, height);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        float aspect = (float)width / height;
        /* The host's cube is on the left on both screens. */
        float side = !together ? 0 : net.player == PORT_HOST ? -2.2f : 2.2f;
        float distance = together ? 7 : 5;
        set_transform(transform, x, y, side, distance, aspect);
        glDrawElements(GL_TRIANGLES, sizeof(TRIANGLES), GL_UNSIGNED_BYTE, NULL);
        if (together) {
            set_transform(transform, net.x, net.y, -side, distance, aspect);
            glDrawElements(GL_TRIANGLES, sizeof(TRIANGLES), GL_UNSIGNED_BYTE, NULL);
        }
        SDL_GL_SwapWindow(window);
    }
    open_net(PORT_ALONE);
    SDL_GL_DeleteContext(context);
    SDL_DestroyWindow(window);
    SDL_Quit();
    return 0;
}
