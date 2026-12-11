#ifndef HANDLERS_HANDLERS_H
#define HANDLERS_HANDLERS_H

#include "util/protocol.h"
#include "util/session.h"

void handle_register(const Request *req, Response *resp, Session *session);
void handle_login(const Request *req, Response *resp, Session *session);
void handle_logout(const Request *req, Response *resp, Session *session);
void handle_get_notifications(const Request *req, Response *resp, Session *session);

#endif
