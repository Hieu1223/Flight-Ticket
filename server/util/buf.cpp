#include "util/buf.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static char *buf_reserve(Buf *buf, size_t extra) {
    if (buf->data != NULL && buf->len + extra + 1 <= buf->cap) return buf->data;

    size_t cap = buf->cap ? buf->cap : 64;
    while (cap < buf->len + extra + 1) cap *= 2;

    char *data = (char *)realloc(buf->data, cap);
    if (data == NULL) {
        fprintf(stderr, "out of memory\n");
        exit(1);
    }
    buf->data = data;
    buf->cap = cap;
    return data;
}

void buf_init(Buf *buf) {
    buf->data = NULL;
    buf->len = 0;
    buf->cap = 0;
}

void buf_free(Buf *buf) {
    free(buf->data);
    buf_init(buf);
}

void buf_append(Buf *buf, const char *bytes, size_t len) {
    if (len == 0) return;
    char *dst = buf_reserve(buf, len);
    memcpy(dst + buf->len, bytes, len);
    buf->len += len;
    buf->data[buf->len] = '\0';
}

void buf_append_str(Buf *buf, const char *text) {
    buf_append(buf, text, strlen(text));
}

void buf_append_char(Buf *buf, char c) {
    buf_append(buf, &c, 1);
}
