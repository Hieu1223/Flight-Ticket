#include "util/session.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "util/crypto.h"

#define SESSION_TOKEN_HEX_LEN 32

static unsigned hash_id(const char *id) {
    unsigned hash = 2166136261u;
    for (const unsigned char *p = (const unsigned char *)id; *p != '\0'; p++) {
        hash ^= *p;
        hash *= 16777619u;
    }
    return hash;
}

static SessionNode *find_node(SessionStore *store, const char *id) {
    size_t index = hash_id(id) % store->bucket_count;
    for (SessionNode *node = store->buckets[index]; node != NULL; node = node->next) {
        if (strcmp(node->session.id, id) == 0) return node;
    }
    return NULL;
}

static void unlink_node(SessionStore *store, const char *id) {
    size_t index = hash_id(id) % store->bucket_count;
    SessionNode **link = &store->buckets[index];
    while (*link != NULL) {
        if (strcmp((*link)->session.id, id) == 0) {
            *link = (*link)->next;
            return;
        }
        link = &(*link)->next;
    }
}

static void link_node(SessionStore *store, SessionNode *node) {
    size_t index = hash_id(node->session.id) % store->bucket_count;
    node->next = store->buckets[index];
    store->buckets[index] = node;
}

static void fill_token(char *id) {
    id[0] = 's';
    id[1] = '-';
    crypto_random_hex(id + 2, SESSION_TOKEN_HEX_LEN);
}

void session_store_init(SessionStore *store, size_t bucket_count) {
    store->buckets = (SessionNode **)calloc(bucket_count, sizeof(SessionNode *));
    if (store->buckets == NULL) {
        fprintf(stderr, "out of memory\n");
        exit(1);
    }
    store->bucket_count = bucket_count;
    InitializeCriticalSection(&store->lock);
}

void session_store_free(SessionStore *store) {
    for (size_t i = 0; i < store->bucket_count; i++) {
        SessionNode *node = store->buckets[i];
        while (node != NULL) {
            SessionNode *next = node->next;
            free(node);
            node = next;
        }
    }
    free(store->buckets);
    store->buckets = NULL;
    store->bucket_count = 0;
    DeleteCriticalSection(&store->lock);
}

Session *session_create(SessionStore *store) {
    SessionNode *node = (SessionNode *)calloc(1, sizeof(SessionNode));
    if (node == NULL) {
        fprintf(stderr, "out of memory\n");
        exit(1);
    }

    node->session.store = store;
    node->session.role = ROLE_GUEST;
    node->session.balance = 0;
    fill_token(node->session.id);

    EnterCriticalSection(&store->lock);
    link_node(store, node);
    LeaveCriticalSection(&store->lock);

    return &node->session;
}

Session *session_find(SessionStore *store, const char *id) {
    if (id == NULL || id[0] == '\0') return NULL;

    EnterCriticalSection(&store->lock);
    SessionNode *node = find_node(store, id);
    LeaveCriticalSection(&store->lock);

    return node != NULL ? &node->session : NULL;
}

void session_authenticate(Session *session, const char *userId, int role, long long balance) {
    SessionStore *store = session->store;
    SessionNode *node = (SessionNode *)session;

    EnterCriticalSection(&store->lock);
    unlink_node(store, session->id);
    fill_token(session->id);
    snprintf(session->userId, sizeof session->userId, "%s", userId);
    session->role = role;
    session->balance = balance;
    link_node(store, node);
    LeaveCriticalSection(&store->lock);
}

void session_detach(Session *session) {
    SessionStore *store = session->store;

    EnterCriticalSection(&store->lock);
    if (session->id[0] != '\0') unlink_node(store, session->id);
    LeaveCriticalSection(&store->lock);

    memset(session->id, 0, sizeof session->id);
    memset(session->userId, 0, sizeof session->userId);
    session->role = ROLE_GUEST;
    session->balance = 0;
}

void session_release(Session *session) {
    if (session == NULL) return;

    SessionStore *store = session->store;
    EnterCriticalSection(&store->lock);
    if (session->id[0] != '\0') unlink_node(store, session->id);
    LeaveCriticalSection(&store->lock);

    free((SessionNode *)session);
}
