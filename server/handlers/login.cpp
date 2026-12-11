#include "handlers/handlers.h"

#include <stdio.h>
#include <string.h>

#include "constants/message.h"
#include "middlewares/parse.h"
#include "persistents/db.h"
#include "util/crypto.h"

void handle_login(const Request *req, Response *resp, Session *session) {
    static const char *const allowed[] = { FIELD_USERNAME, FIELD_PASSWORD };
    if (!parse_whitelist(req->data, allowed, sizeof allowed / sizeof allowed[0], resp)) return;

    const char *username = json_string(json_get(req->data, FIELD_USERNAME));
    const char *password = json_string(json_get(req->data, FIELD_PASSWORD));

    if (username == NULL || username[0] == '\0') {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_USERNAME);
        return;
    }
    if (password == NULL || password[0] == '\0') {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_PASSWORD);
        return;
    }

    UserRecord user;
    memset(&user, 0, sizeof user);

    int rc = db_user_find(username, &user);
    if (rc < 0) {
        response_fail(resp, CODE_E_INTERNAL);
        return;
    }
    if (rc == 0) {
        response_fail(resp, CODE_E_BAD_CREDENTIALS);
        return;
    }

    char hash[CRYPTO_HASH_HEX_LEN + 1];
    crypto_hash_password(user.salt, password, hash);
    if (strcmp(hash, user.passwordHash) != 0) {
        response_fail(resp, CODE_E_BAD_CREDENTIALS);
        return;
    }

    session_authenticate(session, user.userId, user.role, user.balance);

    Json *data = json_new_object();
    json_set(data, KEY_USER_ID, json_new_string(user.userId));
    json_set(data, KEY_USERNAME, json_new_string(user.username));
    json_set(data, KEY_BALANCE, json_new_number((double)user.balance));
    resp->data = data;
    resp->code = CODE_OK;
}
