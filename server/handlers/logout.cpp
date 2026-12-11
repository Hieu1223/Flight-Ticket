#include "handlers/handlers.h"

#include "constants/message.h"

void handle_logout(const Request *req, Response *resp, Session *session) {
    (void)req;

    resp->code = CODE_OK;
    resp->data = json_new_object();
    resp->close_after = 1;

    session_detach(session);
}
