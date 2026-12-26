/* Celeste was made for FMOD Studio 1.10, which has no 64-bit ARM build for current Android. These
 * are the calls that changed; all others go straight to FMOD 2.03. The game's banks load as they
 * are. pinvoke.c looks for a "port_" version of a call first. */
#include <stddef.h>
#include <string.h>

#include "fmod_studio.h"
#include "port.h"

static FMOD_STUDIO_SYSTEM *studio;

FMOD_RESULT port_FMOD_Studio_System_Create(FMOD_STUDIO_SYSTEM **system, unsigned int version) {
    (void)version; /* 1.10's, which 2.03 refuses */
    FMOD_RESULT result = FMOD_Studio_System_Create(system, FMOD_VERSION);
    if (result == FMOD_OK) studio = *system;
    return result;
}

/* No live update: it opens a network port. */
FMOD_RESULT port_FMOD_Studio_System_Initialize(FMOD_STUDIO_SYSTEM *system, int channels,
                                               FMOD_STUDIO_INITFLAGS studio_flags, FMOD_INITFLAGS flags,
                                               void *driver) {
    return FMOD_Studio_System_Initialize(system, channels, studio_flags & ~FMOD_STUDIO_INIT_LIVEUPDATE, flags,
                                         driver);
}

FMOD_RESULT port_FMOD_Studio_System_Release(FMOD_STUDIO_SYSTEM *system) {
    studio = NULL;
    return FMOD_Studio_System_Release(system);
}

FMOD_RESULT port_FMOD_Studio_System_GetLowLevelSystem(FMOD_STUDIO_SYSTEM *system, FMOD_SYSTEM **core) {
    return FMOD_Studio_System_GetCoreSystem(system, core);
}

FMOD_RESULT port_FMOD_Studio_System_SetListenerAttributes(FMOD_STUDIO_SYSTEM *system, int index,
                                                          const FMOD_3D_ATTRIBUTES *attributes) {
    return FMOD_Studio_System_SetListenerAttributes(system, index, attributes, NULL);
}

FMOD_RESULT port_FMOD_Studio_EventInstance_SetParameterValue(FMOD_STUDIO_EVENTINSTANCE *event, const char *name,
                                                             float value) {
    return FMOD_Studio_EventInstance_SetParameterByName(event, name, value, 0);
}

FMOD_RESULT port_FMOD_Studio_EventInstance_GetParameterValue(FMOD_STUDIO_EVENTINSTANCE *event, const char *name,
                                                             float *value, float *final_value) {
    return FMOD_Studio_EventInstance_GetParameterByName(event, name, value, final_value);
}

/* Sustain points replaced 1.10's cues. */
FMOD_RESULT port_FMOD_Studio_EventInstance_TriggerCue(FMOD_STUDIO_EVENTINSTANCE *event) {
    return FMOD_Studio_EventInstance_KeyOff(event);
}

FMOD_RESULT port_FMOD_Studio_EventDescription_HasCue(FMOD_STUDIO_EVENTDESCRIPTION *description, FMOD_BOOL *cue) {
    return FMOD_Studio_EventDescription_HasSustainPoint(description, cue);
}

/* The Linux game sends its sound through SDL; here FMOD talks to Android itself. */
void port_FMOD_SDL_Register(FMOD_SYSTEM *system) { (void)system; }

void port_audio_pause(bool paused) {
    FMOD_SYSTEM *core;
    if (!studio || FMOD_Studio_System_GetCoreSystem(studio, &core) != FMOD_OK) return;
    if (paused) FMOD_System_MixerSuspend(core);
    else FMOD_System_MixerResume(core);
}
