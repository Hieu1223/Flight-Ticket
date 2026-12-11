#ifndef PERSISTENTS_DB_H
#define PERSISTENTS_DB_H

#include <stddef.h>

#include "constants/message.h"
#include "util/crypto.h"

typedef struct UserRecord {
    char userId[MAX_USER_ID_LEN + 1];
    char username[USERNAME_MAX_LEN + 1];
    char email[EMAIL_MAX_LEN + 1];
    char salt[CRYPTO_SALT_HEX_LEN + 1];
    char passwordHash[CRYPTO_HASH_HEX_LEN + 1];
    int role;
    long long balance;
} UserRecord;

typedef struct NotificationList {
    char **messages;
    size_t count;
} NotificationList;

/* 0 on success, -1 on failure. Creates the schema when missing. */
int db_open(const char *path);
void db_close(void);

/* 0 inserted, 1 username already taken, -1 failure. */
int db_user_insert(const UserRecord *user);

/* 1 found, 0 missing, -1 failure. */
int db_user_find(const char *username, UserRecord *out);

/* 0 on success, -1 on failure. */
int db_notifications_list(const char *userId, NotificationList *out);
void db_notifications_free(NotificationList *list);

#endif
