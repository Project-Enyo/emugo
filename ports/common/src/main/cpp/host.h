/* For ports that need Java themselves. */
#ifndef EMUGO_HOST_H
#define EMUGO_HOST_H
#include <jni.h>
/* Known from the start of the game on. */
JavaVM *port_vm(void);
#endif
