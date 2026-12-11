#include "util/json.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define JSON_MAX_DEPTH 64

typedef struct Parser {
    const char *p;
    int depth;
} Parser;

static void *json_xalloc(size_t size) {
    void *ptr = calloc(1, size);
    if (ptr == NULL) {
        fprintf(stderr, "out of memory\n");
        exit(1);
    }
    return ptr;
}

static Json *json_alloc(JsonType type) {
    Json *node = (Json *)json_xalloc(sizeof(Json));
    node->type = type;
    return node;
}

static void items_push(Json *node, const char *key, Json *value) {
    if (node->count == node->cap) {
        size_t cap = node->cap ? node->cap * 2 : 8;
        node->items = (Json **)realloc(node->items, cap * sizeof(Json *));
        if (node->items == NULL) {
            fprintf(stderr, "out of memory\n");
            exit(1);
        }
        if (node->type == JSON_OBJECT) {
            node->keys = (char **)realloc(node->keys, cap * sizeof(char *));
            if (node->keys == NULL) {
                fprintf(stderr, "out of memory\n");
                exit(1);
            }
        }
        node->cap = cap;
    }

    if (node->type == JSON_OBJECT) {
        size_t len = strlen(key) + 1;
        char *copy = (char *)json_xalloc(len);
        memcpy(copy, key, len);
        node->keys[node->count] = copy;
    }
    node->items[node->count++] = value;
}

void json_free(Json *node) {
    if (node == NULL) return;
    for (size_t i = 0; i < node->count; i++) {
        if (node->keys != NULL) free(node->keys[i]);
        json_free(node->items[i]);
    }
    free(node->keys);
    free(node->items);
    free(node->string);
    free(node);
}

Json *json_new_object(void) { return json_alloc(JSON_OBJECT); }

Json *json_new_array(void) { return json_alloc(JSON_ARRAY); }

Json *json_new_string(const char *value) {
    Json *node = json_alloc(JSON_STRING);
    size_t len = strlen(value) + 1;
    node->string = (char *)json_xalloc(len);
    memcpy(node->string, value, len);
    return node;
}

Json *json_new_number(double value) {
    Json *node = json_alloc(JSON_NUMBER);
    node->number = value;
    return node;
}

void json_set(Json *object, const char *key, Json *value) {
    items_push(object, key, value);
}

void json_push(Json *array, Json *value) {
    items_push(array, NULL, value);
}

const Json *json_get(const Json *object, const char *key) {
    if (object == NULL || object->type != JSON_OBJECT) return NULL;
    for (size_t i = 0; i < object->count; i++) {
        if (strcmp(object->keys[i], key) == 0) return object->items[i];
    }
    return NULL;
}

const char *json_string(const Json *node) {
    if (node == NULL || node->type != JSON_STRING) return NULL;
    return node->string;
}

int json_number(const Json *node, double *out) {
    if (node == NULL || node->type != JSON_NUMBER) return 0;
    *out = node->number;
    return 1;
}

static void skip_ws(Parser *ps) {
    while (*ps->p == ' ' || *ps->p == '\t' || *ps->p == '\n' || *ps->p == '\r') ps->p++;
}

static int is_digit(char c) { return c >= '0' && c <= '9'; }

static int parse_hex4(const char *text, unsigned *out) {
    unsigned value = 0;
    for (int i = 0; i < 4; i++) {
        char c = text[i];
        value <<= 4;
        if (c >= '0' && c <= '9') value |= (unsigned)(c - '0');
        else if (c >= 'a' && c <= 'f') value |= (unsigned)(c - 'a' + 10);
        else if (c >= 'A' && c <= 'F') value |= (unsigned)(c - 'A' + 10);
        else return 0;
    }
    *out = value;
    return 1;
}

static void append_utf8(Buf *buf, unsigned cp) {
    if (cp < 0x80) {
        buf_append_char(buf, (char)cp);
    } else if (cp < 0x800) {
        buf_append_char(buf, (char)(0xC0 | (cp >> 6)));
        buf_append_char(buf, (char)(0x80 | (cp & 0x3F)));
    } else if (cp < 0x10000) {
        buf_append_char(buf, (char)(0xE0 | (cp >> 12)));
        buf_append_char(buf, (char)(0x80 | ((cp >> 6) & 0x3F)));
        buf_append_char(buf, (char)(0x80 | (cp & 0x3F)));
    } else {
        buf_append_char(buf, (char)(0xF0 | (cp >> 18)));
        buf_append_char(buf, (char)(0x80 | ((cp >> 12) & 0x3F)));
        buf_append_char(buf, (char)(0x80 | ((cp >> 6) & 0x3F)));
        buf_append_char(buf, (char)(0x80 | (cp & 0x3F)));
    }
}

/* On entry ps->p points at the opening quote. */
static char *parse_string(Parser *ps) {
    ps->p++;

    Buf buf;
    buf_init(&buf);

    for (;;) {
        char c = *ps->p;
        if (c == '\0') {
            buf_free(&buf);
            return NULL;
        }
        if (c == '"') {
            ps->p++;
            break;
        }
        if (c == '\\') {
            ps->p++;
            char esc = *ps->p;
            switch (esc) {
                case '"': buf_append_char(&buf, '"'); ps->p++; break;
                case '\\': buf_append_char(&buf, '\\'); ps->p++; break;
                case '/': buf_append_char(&buf, '/'); ps->p++; break;
                case 'b': buf_append_char(&buf, '\b'); ps->p++; break;
                case 'f': buf_append_char(&buf, '\f'); ps->p++; break;
                case 'n': buf_append_char(&buf, '\n'); ps->p++; break;
                case 'r': buf_append_char(&buf, '\r'); ps->p++; break;
                case 't': buf_append_char(&buf, '\t'); ps->p++; break;
                case 'u': {
                    unsigned cp;
                    if (!parse_hex4(ps->p + 1, &cp)) {
                        buf_free(&buf);
                        return NULL;
                    }
                    ps->p += 5;
                    if (cp >= 0xD800 && cp <= 0xDBFF && ps->p[0] == '\\' && ps->p[1] == 'u') {
                        unsigned low;
                        if (!parse_hex4(ps->p + 2, &low)) {
                            buf_free(&buf);
                            return NULL;
                        }
                        ps->p += 6;
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                    }
                    append_utf8(&buf, cp);
                    break;
                }
                default:
                    buf_free(&buf);
                    return NULL;
            }
            continue;
        }
        if ((unsigned char)c < 0x20) {
            buf_free(&buf);
            return NULL;
        }
        buf_append_char(&buf, c);
        ps->p++;
    }

    if (buf.data == NULL) buf_append_char(&buf, '\0');
    return buf.data;
}

static Json *parse_number(Parser *ps) {
    const char *start = ps->p;

    if (*ps->p == '-') ps->p++;
    if (*ps->p == '0') {
        ps->p++;
    } else if (is_digit(*ps->p)) {
        while (is_digit(*ps->p)) ps->p++;
    } else {
        return NULL;
    }

    if (*ps->p == '.') {
        ps->p++;
        if (!is_digit(*ps->p)) return NULL;
        while (is_digit(*ps->p)) ps->p++;
    }

    if (*ps->p == 'e' || *ps->p == 'E') {
        ps->p++;
        if (*ps->p == '+' || *ps->p == '-') ps->p++;
        if (!is_digit(*ps->p)) return NULL;
        while (is_digit(*ps->p)) ps->p++;
    }

    char text[64];
    size_t len = (size_t)(ps->p - start);
    if (len >= sizeof text) return NULL;
    memcpy(text, start, len);
    text[len] = '\0';

    Json *node = json_alloc(JSON_NUMBER);
    node->number = strtod(text, NULL);
    return node;
}

static Json *parse_value(Parser *ps);

static Json *parse_object(Parser *ps) {
    ps->depth++;
    ps->p++;

    Json *node = json_alloc(JSON_OBJECT);
    skip_ws(ps);
    if (*ps->p == '}') {
        ps->p++;
        ps->depth--;
        return node;
    }

    for (;;) {
        skip_ws(ps);
        if (*ps->p != '"') {
            json_free(node);
            return NULL;
        }

        char *key = parse_string(ps);
        if (key == NULL) {
            json_free(node);
            return NULL;
        }

        skip_ws(ps);
        if (*ps->p != ':') {
            free(key);
            json_free(node);
            return NULL;
        }
        ps->p++;

        Json *value = parse_value(ps);
        if (value == NULL) {
            free(key);
            json_free(node);
            return NULL;
        }
        items_push(node, key, value);
        free(key);

        skip_ws(ps);
        if (*ps->p == ',') {
            ps->p++;
            continue;
        }
        if (*ps->p == '}') {
            ps->p++;
            ps->depth--;
            return node;
        }
        json_free(node);
        return NULL;
    }
}

static Json *parse_array(Parser *ps) {
    ps->depth++;
    ps->p++;

    Json *node = json_alloc(JSON_ARRAY);
    skip_ws(ps);
    if (*ps->p == ']') {
        ps->p++;
        ps->depth--;
        return node;
    }

    for (;;) {
        Json *value = parse_value(ps);
        if (value == NULL) {
            json_free(node);
            return NULL;
        }
        items_push(node, NULL, value);

        skip_ws(ps);
        if (*ps->p == ',') {
            ps->p++;
            continue;
        }
        if (*ps->p == ']') {
            ps->p++;
            ps->depth--;
            return node;
        }
        json_free(node);
        return NULL;
    }
}

static Json *parse_value(Parser *ps) {
    if (ps->depth >= JSON_MAX_DEPTH) return NULL;

    skip_ws(ps);
    char c = *ps->p;

    if (c == '{') return parse_object(ps);
    if (c == '[') return parse_array(ps);

    if (c == '"') {
        char *text = parse_string(ps);
        if (text == NULL) return NULL;
        Json *node = json_alloc(JSON_STRING);
        node->string = text;
        return node;
    }

    if (strncmp(ps->p, "true", 4) == 0) {
        ps->p += 4;
        Json *node = json_alloc(JSON_BOOL);
        node->boolean = 1;
        return node;
    }
    if (strncmp(ps->p, "false", 5) == 0) {
        ps->p += 5;
        Json *node = json_alloc(JSON_BOOL);
        return node;
    }
    if (strncmp(ps->p, "null", 4) == 0) {
        ps->p += 4;
        return json_alloc(JSON_NULL);
    }
    if (c == '-' || is_digit(c)) return parse_number(ps);

    return NULL;
}

Json *json_parse(const char *text) {
    Parser ps;
    ps.p = text;
    ps.depth = 0;

    Json *node = parse_value(&ps);
    if (node == NULL) return NULL;

    skip_ws(&ps);
    if (*ps.p != '\0') {
        json_free(node);
        return NULL;
    }
    return node;
}

void json_write_string(Buf *out, const char *text) {
    buf_append_char(out, '"');
    for (const unsigned char *p = (const unsigned char *)text; *p != '\0'; p++) {
        switch (*p) {
            case '"': buf_append_str(out, "\\\""); break;
            case '\\': buf_append_str(out, "\\\\"); break;
            case '\b': buf_append_str(out, "\\b"); break;
            case '\f': buf_append_str(out, "\\f"); break;
            case '\n': buf_append_str(out, "\\n"); break;
            case '\r': buf_append_str(out, "\\r"); break;
            case '\t': buf_append_str(out, "\\t"); break;
            default:
                if (*p < 0x20) {
                    char esc[8];
                    snprintf(esc, sizeof esc, "\\u%04x", *p);
                    buf_append_str(out, esc);
                } else {
                    buf_append_char(out, (char)*p);
                }
        }
    }
    buf_append_char(out, '"');
}

void json_write(const Json *node, Buf *out) {
    if (node == NULL) {
        buf_append_str(out, "null");
        return;
    }

    switch (node->type) {
        case JSON_NULL:
            buf_append_str(out, "null");
            break;
        case JSON_BOOL:
            buf_append_str(out, node->boolean ? "true" : "false");
            break;
        case JSON_NUMBER: {
            char text[64];
            double value = node->number;
            if (value == (double)(long long)value && value < 1e15 && value > -1e15) {
                snprintf(text, sizeof text, "%lld", (long long)value);
            } else {
                snprintf(text, sizeof text, "%.17g", value);
            }
            buf_append_str(out, text);
            break;
        }
        case JSON_STRING:
            json_write_string(out, node->string);
            break;
        case JSON_ARRAY:
            buf_append_char(out, '[');
            for (size_t i = 0; i < node->count; i++) {
                if (i > 0) buf_append_char(out, ',');
                json_write(node->items[i], out);
            }
            buf_append_char(out, ']');
            break;
        case JSON_OBJECT:
            buf_append_char(out, '{');
            for (size_t i = 0; i < node->count; i++) {
                if (i > 0) buf_append_char(out, ',');
                json_write_string(out, node->keys[i]);
                buf_append_char(out, ':');
                json_write(node->items[i], out);
            }
            buf_append_char(out, '}');
            break;
    }
}
