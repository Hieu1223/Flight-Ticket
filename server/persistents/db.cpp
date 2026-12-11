#include "persistents/db.h"

#include <windows.h>
#include <sqlite3.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static sqlite3 *g_db = NULL;
static CRITICAL_SECTION g_lock;

static const char *DB_SCHEMA =
    "CREATE TABLE IF NOT EXISTS users ("
    "  userId TEXT PRIMARY KEY,"
    "  username TEXT NOT NULL UNIQUE,"
    "  email TEXT NOT NULL,"
    "  salt TEXT NOT NULL,"
    "  passwordHash TEXT NOT NULL,"
    "  role INTEGER NOT NULL,"
    "  balance INTEGER NOT NULL"
    ");"
    "CREATE TABLE IF NOT EXISTS notifications ("
    "  id INTEGER PRIMARY KEY AUTOINCREMENT,"
    "  userId TEXT NOT NULL,"
    "  message TEXT NOT NULL"
    ");"
    "CREATE INDEX IF NOT EXISTS idx_notifications_user ON notifications(userId);";

static void copy_column(sqlite3_stmt *stmt, int column, char *dest, size_t dest_len) {
    const unsigned char *text = sqlite3_column_text(stmt, column);
    snprintf(dest, dest_len, "%s", text != NULL ? (const char *)text : "");
}

int db_open(const char *path) {
    InitializeCriticalSection(&g_lock);

    if (sqlite3_open(path, &g_db) != SQLITE_OK) {
        fprintf(stderr, "db open failed: %s\n", g_db != NULL ? sqlite3_errmsg(g_db) : "unknown");
        return -1;
    }

    char *err = NULL;
    if (sqlite3_exec(g_db, DB_SCHEMA, NULL, NULL, &err) != SQLITE_OK) {
        fprintf(stderr, "db schema failed: %s\n", err != NULL ? err : "unknown");
        sqlite3_free(err);
        return -1;
    }
    return 0;
}

void db_close(void) {
    if (g_db != NULL) {
        sqlite3_close(g_db);
        g_db = NULL;
    }
    DeleteCriticalSection(&g_lock);
}

int db_user_insert(const UserRecord *user) {
    static const char *SQL =
        "INSERT INTO users (userId, username, email, salt, passwordHash, role, balance)"
        " VALUES (?, ?, ?, ?, ?, ?, ?);";

    EnterCriticalSection(&g_lock);

    sqlite3_stmt *stmt = NULL;
    if (sqlite3_prepare_v2(g_db, SQL, -1, &stmt, NULL) != SQLITE_OK) {
        LeaveCriticalSection(&g_lock);
        return -1;
    }

    sqlite3_bind_text(stmt, 1, user->userId, -1, SQLITE_TRANSIENT);
    sqlite3_bind_text(stmt, 2, user->username, -1, SQLITE_TRANSIENT);
    sqlite3_bind_text(stmt, 3, user->email, -1, SQLITE_TRANSIENT);
    sqlite3_bind_text(stmt, 4, user->salt, -1, SQLITE_TRANSIENT);
    sqlite3_bind_text(stmt, 5, user->passwordHash, -1, SQLITE_TRANSIENT);
    sqlite3_bind_int(stmt, 6, user->role);
    sqlite3_bind_int64(stmt, 7, user->balance);

    int rc = sqlite3_step(stmt);
    sqlite3_finalize(stmt);
    LeaveCriticalSection(&g_lock);

    if (rc == SQLITE_DONE) return 0;
    if (rc == SQLITE_CONSTRAINT) return 1;
    return -1;
}

int db_user_find(const char *username, UserRecord *out) {
    static const char *SQL =
        "SELECT userId, username, email, salt, passwordHash, role, balance"
        " FROM users WHERE username = ?;";

    EnterCriticalSection(&g_lock);

    sqlite3_stmt *stmt = NULL;
    if (sqlite3_prepare_v2(g_db, SQL, -1, &stmt, NULL) != SQLITE_OK) {
        LeaveCriticalSection(&g_lock);
        return -1;
    }
    sqlite3_bind_text(stmt, 1, username, -1, SQLITE_TRANSIENT);

    int rc = sqlite3_step(stmt);
    if (rc == SQLITE_ROW) {
        copy_column(stmt, 0, out->userId, sizeof out->userId);
        copy_column(stmt, 1, out->username, sizeof out->username);
        copy_column(stmt, 2, out->email, sizeof out->email);
        copy_column(stmt, 3, out->salt, sizeof out->salt);
        copy_column(stmt, 4, out->passwordHash, sizeof out->passwordHash);
        out->role = sqlite3_column_int(stmt, 5);
        out->balance = sqlite3_column_int64(stmt, 6);
    }

    sqlite3_finalize(stmt);
    LeaveCriticalSection(&g_lock);

    if (rc == SQLITE_ROW) return 1;
    if (rc == SQLITE_DONE) return 0;
    return -1;
}

int db_notifications_list(const char *userId, NotificationList *out) {
    static const char *SQL = "SELECT message FROM notifications WHERE userId = ? ORDER BY id;";

    out->messages = NULL;
    out->count = 0;

    EnterCriticalSection(&g_lock);

    sqlite3_stmt *stmt = NULL;
    if (sqlite3_prepare_v2(g_db, SQL, -1, &stmt, NULL) != SQLITE_OK) {
        LeaveCriticalSection(&g_lock);
        return -1;
    }
    sqlite3_bind_text(stmt, 1, userId, -1, SQLITE_TRANSIENT);

    int rc;
    int status = 0;
    while ((rc = sqlite3_step(stmt)) == SQLITE_ROW) {
        const unsigned char *text = sqlite3_column_text(stmt, 0);
        const char *message = text != NULL ? (const char *)text : "";
        size_t len = strlen(message) + 1;

        char **messages = (char **)realloc(out->messages, (out->count + 1) * sizeof(char *));
        if (messages == NULL) {
            status = -1;
            break;
        }
        out->messages = messages;

        out->messages[out->count] = (char *)malloc(len);
        if (out->messages[out->count] == NULL) {
            status = -1;
            break;
        }
        memcpy(out->messages[out->count], message, len);
        out->count++;
    }

    sqlite3_finalize(stmt);
    LeaveCriticalSection(&g_lock);

    if (status != 0) {
        db_notifications_free(out);
        return -1;
    }
    return rc == SQLITE_DONE ? 0 : -1;
}

void db_notifications_free(NotificationList *list) {
    for (size_t i = 0; i < list->count; i++) {
        free(list->messages[i]);
    }
    free(list->messages);
    list->messages = NULL;
    list->count = 0;
}
