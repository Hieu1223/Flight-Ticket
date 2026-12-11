#include "middlewares/parse.h"

#include <stdio.h>
#include <string.h>

int parse_envelope(const char *line, Response *resp, Request *req) {
    Json *root = json_parse(line);
    if (root == NULL) {
        response_fail(resp, CODE_E_BAD_JSON);
        return 0;
    }
    if (root->type != JSON_OBJECT) {
        json_free(root);
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_ENVELOPE);
        return 0;
    }
    req->root = root;

    const char *type = json_string(json_get(root, FIELD_TYPE));
    if (type == NULL || type[0] == '\0' || strlen(type) > MAX_TYPE_LEN) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_TYPE);
        return 0;
    }
    snprintf(req->type, sizeof req->type, "%s", type);

    const char *id = json_string(json_get(root, FIELD_ID));
    if (id == NULL) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_ID);
        return 0;
    }
    size_t id_len = strlen(id);
    if (id_len < 1 || id_len > MAX_ID_LEN || !is_printable(id, id_len)) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_ID);
        return 0;
    }
    snprintf(req->id, sizeof req->id, "%s", id);
    req->has_id = 1;

    const Json *session = json_get(root, FIELD_SESSION_ID);
    if (session != NULL && session->type != JSON_NULL) {
        const char *session_id = json_string(session);
        if (session_id == NULL) {
            response_fail_field(resp, CODE_E_VALIDATION, FIELD_SESSION_ID);
            return 0;
        }
        size_t session_len = strlen(session_id);
        if (session_len > MAX_SESSION_ID_LEN || !is_printable(session_id, session_len)) {
            response_fail_field(resp, CODE_E_VALIDATION, FIELD_SESSION_ID);
            return 0;
        }
        snprintf(req->sessionId, sizeof req->sessionId, "%s", session_id);
        req->has_session_id = 1;
    }

    Json *data = (Json *)json_get(root, FIELD_DATA);
    if (data == NULL || data->type != JSON_OBJECT) {
        response_fail_field(resp, CODE_E_VALIDATION, FIELD_DATA);
        return 0;
    }
    req->data = data;

    return 1;
}

int parse_whitelist(const Json *data, const char *const *allowed, size_t count, Response *resp) {
    for (size_t i = 0; i < data->count; i++) {
        int known = 0;
        for (size_t j = 0; j < count; j++) {
            if (strcmp(data->keys[i], allowed[j]) == 0) {
                known = 1;
                break;
            }
        }
        if (!known) {
            response_fail_field(resp, CODE_E_VALIDATION, data->keys[i]);
            return 0;
        }
    }
    return 1;
}
