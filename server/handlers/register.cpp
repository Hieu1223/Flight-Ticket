#include "handlers/handlers.h"

#include <stdio.h>
#include <string.h>

#include "constants/message.h"
#include "constants/role.h"
#include "middlewares/parse.h"
#include "persistents/db.h"
#include "util/crypto.h"

#define USER_ID_TOKEN_HEX_LEN 16

static int valid_username(const char *text) {
    size_t len = strlen(text);
    if (len < USERNAME_MIN_LEN || len > USERNAME_MAX_LEN) return 0;

    for (size_t i = 0; i < len; i++) {
        char c = text[i];
        int ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
                 c == '_' || c == '.' || c == '-';
        if (!ok) return 0;
    }
    return 1;
}

static int valid_password(const char *text) {
    for (const char *p = text; *p != '\0'; p++) {
        if (*p != ' ' && *p != '\t' && *p != '\n' && *p != '\r') return 1;
    }
    return 0;
}

static int valid_email(const char *text) {
    size_t len = strlen(text);
    if (len == 0 || len > EMAIL_MAX_LEN) return 0;
    if (strchr(text, ' ') != NULL) return 0;

    const char *at = strchr(text, '@');
    if (at == NULL || at == text) return 0;
    if (strchr(at + 1, '@') != NULL) return 0;

    const char *domain = at + 1;
    const char *dot = strchr(domain, '.');
    if (dot == NULL || dot == domain || dot[1] == '\0') return 0;

    return 1;
}

void handle_register(const Request *req, Response *resp, Session *session) {
    static const char *const allowed[] = { FIELD_USERNAME, FIELD_PASSWORD, FIELD_EMAIL };
    if (!parse_whitelist(req->data, allowed, sizeof allowed / sizeof allowed[0], resp)) return;

    const char *username = json_string(json_get(req->data, FIELD_USERNAME));
    const char *password = json_string(json_get(req->data, FIELD_PASSWORD));
    const char *email = json_string(json_get(req->data, FIELD_EMAIL));

    if (username == NULL || !valid_username(username)) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_USERNAME);
        return;
    }
    if (password == NULL || !valid_password(password)) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_PASSWORD);
        return;
    }
    if (email == NULL || !valid_email(email)) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_EMAIL);
        return;
    }
    if (strcmp(username, RESERVED_USERNAME) == 0) {
        response_fail(resp, CODE_E_USERNAME_TAKEN);
        return;
    }

    UserRecord user;
    memset(&user, 0, sizeof user);
    snprintf(user.userId, sizeof user.userId, "u-");
    crypto_random_hex(user.userId + 2, USER_ID_TOKEN_HEX_LEN);
    snprintf(user.username, sizeof user.username, "%s", username);
    snprintf(user.email, sizeof user.email, "%s", email);
    crypto_random_hex(user.salt, CRYPTO_SALT_HEX_LEN);
    crypto_hash_password(user.salt, password, user.passwordHash);
    user.role = ROLE_CUSTOMER;
    user.balance = DEFAULT_BALANCE;

    int rc = db_user_insert(&user);
    if (rc == 1) {
        response_fail(resp, CODE_E_USERNAME_TAKEN);
        return;
    }
    if (rc != 0) {
        response_fail(resp, CODE_E_INTERNAL);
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
