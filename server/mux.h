#ifndef MUX_H
#define MUX_H

#include <stddef.h>

#include "constants/role.h"
#include "util/protocol.h"
#include "util/session.h"

typedef void (*HandlerFn)(const Request *req, Response *resp, Session *session);

typedef struct MuxEntry {
    const char *command;
    unsigned role;
    HandlerFn handler;
} MuxEntry;

typedef struct Mux {
    const MuxEntry *entries;
    size_t count;
} Mux;

extern const Mux MUX;

const MuxEntry *mux_find(const Mux *mux, const char *command);

#endif
