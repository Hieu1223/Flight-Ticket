# Wire Protocol — Request / Response Shapes

Derived from the C source only:
`code/client/main.c`, `code/server/main.c`, `code/server/handlers.c`, `code/common/protocol.c`.

Transport: one JSON object per line (`\n`-delimited) over TCP.

---

## 1. Envelope

Every message shares this envelope (built in `buffer_envelope`, `code/common/protocol.c:16`):

```jsonc
// Client → Server (request)              // code/client/main.c:306
{
  "type":      "REGISTER",                // one of the command types below
  "id":        "c-…",                     // 1–31 printable chars, unique per user+command
  "sessionId": "…" | null,                // null until REGISTER/LOGIN
  "data":      { … }                      // per-command payload; only whitelisted keys accepted
}
```

```jsonc
// Server → Client (response)             // code/server/main.c:94-118
{
  "type":      "REGISTER_RESP",           // "<REQUEST_TYPE>_RESP", or "ERROR_RESP"
  "id":        "c-…",                     // echoes request id (null for ERROR_RESP)
  "sessionId": "…" | null,
  "code":      "OK" | "E_…",
  "data":      { … }                      // on E_VALIDATION: {"field": "<name>"}
}
```

```jsonc
// Server → Client (unsolicited push)     // code/server/handlers.c:871-887
{
  "type":      "NOTIFY",
  "id":        null,
  "data":      { … }                      // notification object, section 3
}
```

Envelope violations (`bad_envelope`, `code/server/main.c:120-135`) → `E_VALIDATION` with
`data.field` = `type` | `id` | `sessionId` | `data` | `envelope`.
Unparseable JSON → `ERROR_RESP` / `E_BAD_JSON`. Oversized frame → `ERROR_RESP` / `E_VALIDATION`, `field: "frame"`.

---

## 2. Command list

Defined in the `operations[]` table, `code/server/handlers.c:897-911`.

| # | Type | Access | In client menu |
|---|------|--------|----------------|
| 1 | `REGISTER` | GUEST | yes |
| 2 | `LOGIN` | GUEST | yes |
| 3 | `LOGOUT` | AUTHENTICATED | yes |
| 4 | `GET_NOTIFICATIONS` | CUSTOMER | yes |

Responses: request type + `_RESP` suffix (`REGISTER_RESP`, `LOGIN_RESP`, `LOGOUT_RESP`,
`GET_NOTIFICATIONS_RESP`) + standalone `ERROR_RESP`.

---

## 3. Shared object shapes

### notification payload (`record_notification` / `notifications_after`, handlers.c:741-764, 871-887)

```jsonc
{
  "message": "…"
}
```

---

## 4. Per-command request / response `data`

### REGISTER

```jsonc
// request
{ "username": "wire_user",   // 3–32 chars [A-Za-z0-9_.-]; "admin" reserved
  "password": "…",           // ≥1 non-whitespace char
  "email": "a@example.com" } // basic email syntax, ≤254
// OK response  (response sessionId = new session token)
{ "userId": "u-42", "username": "wire_user", "balance": 5000000 }
```

Errors: `E_USERNAME_TAKEN`, `E_INTERNAL`, `E_ALREADY_LOGGED_IN`, `E_VALIDATION`.

### LOGIN

```jsonc
// request
{ "username": "…", "password": "…" }
// OK response — same shape as REGISTER; sessionId = new token
```

Errors: `E_BAD_CREDENTIALS`, `E_ALREADY_LOGGED_IN`, `E_INTERNAL`.

### LOGOUT

```jsonc
// request
{}
// OK response
{}
```

Server closes the connection after replying (`reply.close`, handlers.c:296).

### GET_NOTIFICATIONS

```jsonc
// request
{}
// OK response
{ "notifications": [ notification, … ] }
```

---

## 5. Error code index (`code`)

| code | Meaning / data extra | Source |
|------|----------------------|--------|
| `OK` | success | handlers.c:152 |
| `E_VALIDATION` | missing/invalid field → `data.field` | handlers.c:46-50 |
| `E_BAD_JSON` | malformed JSON / invalid UTF-8 (`ERROR_RESP`) | server/main.c:142 |
| `E_UNKNOWN_TYPE` | type not in `operations[]` | handlers.c:994 |
| `E_ALREADY_LOGGED_IN` | GUEST command on an authenticated socket | handlers.c:935 |
| `E_NOT_AUTHENTICATED` | missing/invalid `sessionId` | handlers.c:941 |
| `E_FORBIDDEN` | role mismatch (ADMIN↔CUSTOMER) | handlers.c:944 |
| `E_BAD_CREDENTIALS` | wrong password / unknown user on LOGIN | handlers.c:292 |
| `E_USERNAME_TAKEN` | duplicate username or reserved `admin` | handlers.c:257-259 |
| `E_INTERNAL` | server-side failure (session, hashing, DB, oversized reply) | handlers.c:213,262,1010-1021 |
