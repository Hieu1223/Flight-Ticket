#ifndef MIDDLEWARES_PARSE_H
#define MIDDLEWARES_PARSE_H

#include <stddef.h>

#include "util/protocol.h"

/* Fills req and returns 1 when the envelope is valid; otherwise fills resp and returns 0. */
int parse_envelope(const char *line, Response *resp, Request *req);

/* Rejects payload keys outside the whitelist with E_VALIDATION. */
int parse_whitelist(const Json *data, const char *const *allowed, size_t count, Response *resp);

#endif
