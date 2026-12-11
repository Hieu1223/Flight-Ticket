#ifndef UTIL_PROTOCOL_H
#define UTIL_PROTOCOL_H

#include "constants/message.h"
#include "util/json.h"

typedef struct Request {
    char type[MAX_TYPE_LEN + 1];
    char id[MAX_ID_LEN + 1];
    int has_id;
    char sessionId[MAX_SESSION_ID_LEN + 1];
    int has_session_id;
    Json *root; /* owns the parsed envelope */
    Json *data; /* borrowed from root */
} Request;

typedef struct Response {
    char type[MAX_TYPE_LEN + sizeof("_RESP")];
    char id[MAX_ID_LEN + 1];
    int has_id;
    char sessionId[MAX_SESSION_ID_LEN + 1];
    int has_session_id;
    const char *code;
    Json *data;        /* owned; NULL serializes as {} */
    int close_after;   /* close the connection once written */
} Response;

void request_init(Request *req);
void request_free(Request *req);

void response_init(Response *resp);
void response_free(Response *resp);
void response_set_request(Response *resp, const char *request_type, const char *id, int has_id);
void response_fail(Response *resp, const char *code);
void response_fail_field(Response *resp, const char *code, const char *field);
void response_write(const Response *resp, Buf *out);

int is_printable(const char *text, size_t len);

#endif
