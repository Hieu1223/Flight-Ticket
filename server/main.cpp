#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "constants/command.h"
#include "constants/message.h"
#include "middlewares/auth.h"
#include "middlewares/parse.h"
#include "mux.h"
#include "persistents/db.h"
#include "util/buf.h"
#include "util/protocol.h"
#include "util/session.h"

#define DEFAULT_PORT    9090
#define DEFAULT_DB_PATH "server.db"
#define SESSION_BUCKETS 256

typedef struct Conn {
    SOCKET sock;
    SessionStore *store;
} Conn;

static SessionStore g_sessions;

static void send_all(SOCKET sock, const char *data, size_t len) {
    size_t sent = 0;
    while (sent < len) {
        int n = send(sock, data + sent, (int)(len - sent), 0);
        if (n <= 0) return;
        sent += (size_t)n;
    }
}

static void send_response(SOCKET sock, Response *resp, Session *session) {
    if (session != NULL && session->id[0] != '\0') {
        resp->has_session_id = 1;
        snprintf(resp->sessionId, sizeof resp->sessionId, "%s", session->id);
    }

    Buf out;
    buf_init(&out);
    response_write(resp, &out);
    buf_append_char(&out, '\n');
    send_all(sock, out.data, out.len);
    buf_free(&out);
}

/* Returns 1 when the connection must close after this line. */
static int handle_line(SOCKET sock, char *text, Session *session) {
    Request req;
    Response resp;
    request_init(&req);
    response_init(&resp);

    if (parse_envelope(text, &resp, &req)) {
        const MuxEntry *entry = mux_find(&MUX, req.type);
        if (entry == NULL) {
            response_fail(&resp, CODE_E_UNKNOWN_TYPE);
        } else {
            response_set_request(&resp, req.type, req.id, req.has_id);
            if (auth_authorize(entry, &req, session, &resp)) {
                entry->handler(&req, &resp, session);
            }
        }
    }

    send_response(sock, &resp, session);

    int close_after = resp.close_after;
    request_free(&req);
    response_free(&resp);
    return close_after;
}

static DWORD WINAPI conn_thread(LPVOID arg) {
    Conn *conn = (Conn *)arg;
    SOCKET sock = conn->sock;
    Session *session = session_create(conn->store);
    free(conn);

    Response hello;
    response_init(&hello);
    response_set_request(&hello, CMD_CONNECT, NULL, 0);
    hello.data = json_new_object();
    send_response(sock, &hello, session);
    response_free(&hello);

    Buf pending;
    buf_init(&pending);

    char chunk[4096];
    int close_now = 0;

    while (!close_now) {
        int n = recv(sock, chunk, (int)sizeof chunk, 0);
        if (n <= 0) break;
        buf_append(&pending, chunk, (size_t)n);

        while (pending.len > 0) {
            char *newline = (char *)memchr(pending.data, '\n', pending.len);
            if (newline == NULL) break;

            size_t line_len = (size_t)(newline - pending.data);
            *newline = '\0';
            if (line_len > 0 && pending.data[line_len - 1] == '\r') {
                pending.data[line_len - 1] = '\0';
            }

            close_now = handle_line(sock, pending.data, session);

            size_t rest = pending.len - line_len - 1;
            memmove(pending.data, newline + 1, rest);
            pending.len = rest;
            pending.data[pending.len] = '\0';

            if (close_now) break;
        }

        if (!close_now && pending.len > MAX_FRAME_BYTES) {
            Response resp;
            response_init(&resp);
            response_fail_field(&resp, CODE_E_VALIDATION, FIELD_FRAME);
            send_response(sock, &resp, session);
            response_free(&resp);
            break;
        }
    }

    buf_free(&pending);
    session_release(session);
    closesocket(sock);
    return 0;
}

int main(int argc, char **argv) {
    int port = DEFAULT_PORT;
    const char *db_path = DEFAULT_DB_PATH;
    if (argc > 1) port = atoi(argv[1]);
    if (argc > 2) db_path = argv[2];

    if (db_open(db_path) != 0) return 1;
    session_store_init(&g_sessions, SESSION_BUCKETS);

    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) {
        fprintf(stderr, "winsock init failed\n");
        return 1;
    }

    SOCKET listener = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (listener == INVALID_SOCKET) {
        fprintf(stderr, "socket failed: %d\n", WSAGetLastError());
        return 1;
    }

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof addr);
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = INADDR_ANY;
    addr.sin_port = htons((unsigned short)port);

    if (bind(listener, (struct sockaddr *)&addr, sizeof addr) == SOCKET_ERROR) {
        fprintf(stderr, "bind failed: %d\n", WSAGetLastError());
        return 1;
    }
    if (listen(listener, SOMAXCONN) == SOCKET_ERROR) {
        fprintf(stderr, "listen failed: %d\n", WSAGetLastError());
        return 1;
    }

    printf("listening on port %d, db %s\n", port, db_path);

    for (;;) {
        SOCKET client = accept(listener, NULL, NULL);
        if (client == INVALID_SOCKET) continue;

        Conn *conn = (Conn *)malloc(sizeof(Conn));
        if (conn == NULL) {
            closesocket(client);
            continue;
        }
        conn->sock = client;
        conn->store = &g_sessions;

        HANDLE thread = CreateThread(NULL, 0, conn_thread, conn, 0, NULL);
        if (thread == NULL) {
            free(conn);
            closesocket(client);
            continue;
        }
        CloseHandle(thread);
    }
}
