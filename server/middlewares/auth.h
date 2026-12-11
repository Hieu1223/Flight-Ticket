#ifndef MIDDLEWARES_AUTH_H
#define MIDDLEWARES_AUTH_H

#include "mux.h"
#include "util/protocol.h"
#include "util/session.h"

/* Returns 1 when the session may run the entry; otherwise fills resp and returns 0. */
int auth_authorize(const MuxEntry *entry, const Request *req, Session *session, Response *resp);

#endif
