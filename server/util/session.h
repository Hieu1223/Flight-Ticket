#ifndef UTIL_SESSION_H
#define UTIL_SESSION_H

#include <windows.h>
#include <stddef.h>

#include "constants/message.h"
#include "constants/role.h"

struct SessionStore;

typedef struct Session {
    char id[MAX_SESSION_ID_LEN + 1];
    char userId[MAX_USER_ID_LEN + 1];
    int role;
    long long balance;
    struct SessionStore *store;
} Session;

typedef struct SessionNode {
    Session session;
    struct SessionNode *next;
} SessionNode;

typedef struct SessionStore {
    SessionNode **buckets;
    size_t bucket_count;
    CRITICAL_SECTION lock;
} SessionStore;

void session_store_init(SessionStore *store, size_t bucket_count);
void session_store_free(SessionStore *store);

/* Creates a guest session and inserts it into the map. */
Session *session_create(SessionStore *store);
Session *session_find(SessionStore *store, const char *id);

/* Attaches the user to the session and rotates the session id. */
void session_authenticate(Session *session, const char *userId, int role, long long balance);

/* Drops the session from the map and blanks it; memory stays owned by the caller. */
void session_detach(Session *session);

/* Frees the session memory, removing it from the map when still attached. */
void session_release(Session *session);

#endif
