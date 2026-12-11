#ifndef UTIL_JSON_H
#define UTIL_JSON_H

#include <stddef.h>

#include "util/buf.h"

typedef enum JsonType {
    JSON_NULL,
    JSON_BOOL,
    JSON_NUMBER,
    JSON_STRING,
    JSON_ARRAY,
    JSON_OBJECT
} JsonType;

typedef struct Json Json;

struct Json {
    JsonType type;
    int boolean;
    double number;
    char *string;  /* JSON_STRING */
    char **keys;   /* JSON_OBJECT, parallel to items */
    Json **items;  /* JSON_ARRAY / JSON_OBJECT */
    size_t count;
    size_t cap;
};

/* Parses a NUL-terminated document; NULL when malformed. */
Json *json_parse(const char *text);
void json_free(Json *node);

Json *json_new_object(void);
Json *json_new_array(void);
Json *json_new_string(const char *value);
Json *json_new_number(double value);

/* Both take ownership of value. */
void json_set(Json *object, const char *key, Json *value);
void json_push(Json *array, Json *value);

const Json *json_get(const Json *object, const char *key);
const char *json_string(const Json *node);
int json_number(const Json *node, double *out);

void json_write(const Json *node, Buf *out);
void json_write_string(Buf *out, const char *text);

#endif
