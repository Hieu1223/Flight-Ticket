#include "util/protocol.h"

#include <stdio.h>
#include <string.h>

#include "constants/command.h"

void request_init(Request *req) {
    memset(req, 0, sizeof *req);
}

void request_free(Request *req) {
    json_free(req->root);
    request_init(req);
}

void response_init(Response *resp) {
    memset(resp, 0, sizeof *resp);
    snprintf(resp->type, sizeof resp->type, "%s", TYPE_ERROR_RESP);
    resp->code = CODE_OK;
}

void response_free(Response *resp) {
    json_free(resp->data);
    response_init(resp);
}

void response_set_request(Response *resp, const char *request_type, const char *id, int has_id) {
    snprintf(resp->type, sizeof resp->type, "%s%s", request_type, RESP_SUFFIX);
    resp->has_id = has_id;
    if (has_id) snprintf(resp->id, sizeof resp->id, "%s", id);
}

void response_fail(Response *resp, const char *code) {
    json_free(resp->data);
    resp->data = NULL;
    resp->code = code;
}

void response_fail_field(Response *resp, const char *code, const char *field) {
    json_free(resp->data);
    resp->data = json_new_object();
    json_set(resp->data, "field", json_new_string(field));
    resp->code = code;
}

void response_write(const Response *resp, Buf *out) {
    buf_append_str(out, "{\"type\":");
    json_write_string(out, resp->type);

    buf_append_str(out, ",\"id\":");
    if (resp->has_id) {
        json_write_string(out, resp->id);
    } else {
        buf_append_str(out, "null");
    }

    buf_append_str(out, ",\"sessionId\":");
    if (resp->has_session_id) {
        json_write_string(out, resp->sessionId);
    } else {
        buf_append_str(out, "null");
    }

    buf_append_str(out, ",\"code\":");
    json_write_string(out, resp->code != NULL ? resp->code : CODE_OK);

    buf_append_str(out, ",\"data\":");
    if (resp->data != NULL) {
        json_write(resp->data, out);
    } else {
        buf_append_str(out, "{}");
    }

    buf_append_char(out, '}');
}

int is_printable(const char *text, size_t len) {
    for (size_t i = 0; i < len; i++) {
        unsigned char c = (unsigned char)text[i];
        if (c < 0x20 || c > 0x7E) return 0;
    }
    return 1;
}
