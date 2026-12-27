#include "port.h"

int luka_main(int argc, char** argv);

extern "C" int port_main(void) {
  char name[] = "luka";
  char* argv[] = {name, nullptr};
  return luka_main(1, argv);
}
