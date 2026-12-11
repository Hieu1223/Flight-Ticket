#ifndef UTIL_BUF_H
#define UTIL_BUF_H

#include <stddef.h>

typedef struct Buf {
    char *data;
    size_t len;
    size_t cap;
} Buf;

void buf_init(Buf *buf);
void buf_free(Buf *buf);
void buf_append(Buf *buf, const char *bytes, size_t len);
void buf_append_str(Buf *buf, const char *text);
void buf_append_char(Buf *buf, char c);

#endif
