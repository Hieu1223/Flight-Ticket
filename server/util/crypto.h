#ifndef UTIL_CRYPTO_H
#define UTIL_CRYPTO_H

#include <stddef.h>

#define CRYPTO_HASH_HEX_LEN 64
#define CRYPTO_SALT_HEX_LEN 32

/* Writes hex_len hex characters plus a NUL terminator. */
void crypto_random_hex(char *out, size_t hex_len);

/* out must hold CRYPTO_HASH_HEX_LEN + 1 bytes. */
void crypto_hash_password(const char *salt, const char *password, char *out);

#endif
