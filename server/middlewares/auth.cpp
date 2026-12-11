#include "middlewares/auth.h"

#include "constants/role.h"

int auth_authorize(const MuxEntry *entry, const Request *req, Session *session, Response *resp) {
    if (req->has_session_id) {
        Session *found = session_find(session->store, req->sessionId);
        if (found == NULL || found != session) {
            response_fail(resp, CODE_E_NOT_AUTHENTICATED);
            return 0;
        }
    }

    int logged_in = (session->role & ROLE_LOGGED_IN) != 0;

    if (entry->role & ROLE_GUEST) {
        if (logged_in) {
            response_fail(resp, CODE_E_ALREADY_LOGGED_IN);
            return 0;
        }
        return 1;
    }

    if (!logged_in) {
        response_fail(resp, CODE_E_NOT_AUTHENTICATED);
        return 0;
    }

    if ((entry->role & ROLE_LOGGED_IN) && !(entry->role & session->role)) {
        response_fail(resp, CODE_E_FORBIDDEN);
        return 0;
    }

    return 1;
}
