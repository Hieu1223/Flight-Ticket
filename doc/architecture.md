# Architecture

Self-contained overview of the flight ticket server (C++20 coroutines, TCP) and its client. Message framing and the command list are defined in [protocol.md](protocol.md) and [commands.md](commands.md); domain entities in [flight_req.md](flight_req.md).

## Components

| Component | Responsibility | Lifetime |
|---|---|---|
| Connection loop | Accept TCP socket; spawn one I/O coroutine per connection | socket open→close |
| `RequestReader` | Built per request (before mux): read the request line, parse JSON, validate envelope, extract `type` | per handler |
| `ResponseWriter` | Built per request (before mux): serialize and write this request's response/event lines to the socket | per handler |
| Mux | Map `type` string → `HandlerFunction*` | process-wide, static |
| Session store | `sessionId → SessionObject` map behind its own mutex; guest sessions exist before login | process-wide |
| Handler coroutine | Execute one command against stores, emit exactly one terminal response (plus events) | per request |
| Notification queue | Per-user, per-queue event store; publish, look up pending events, ack delivered ones | process-wide (SQLite) |
| Stores | users, flights, bookings, tickets, ledger, airports | SQLite database, one connection behind a mutex |

## Request flow

```text
Client ──TCP──> Connection loop
                   │  (raw socket, no shared reader/writer)
                   v
               read one JSON line ──> envelope check
                   │ type
                   v
        create RequestReader + ResponseWriter for this request
                   │
                   v
               Session store ── sessionId ──> SessionObject*
                   │
                   v
                 Mux[type] ──> Handler ──> spawn coroutine
                                                │  locks session
                                                │  reads/writes stores
                                                v
                                            ResponseWriter ──> client
                                                │ disposed after handler finishes
                                                v
                                     loop reads the next request line
```

```CPP
Handler(const RequestReader*, ResponseWriter*, Session*)
```

One handler = one `type`. The pair is constructed fresh for each request, before mux dispatch, and disposed when the handler's coroutine finishes; the connection loop then reads the next line. The handler receives the already-read/parsed request through its `RequestReader`, validates `data` into the payload struct, does its store work under the session lock rules, and terminates with exactly one `writeResponse` (or `writeEvent` for subscription pushes). Errors never close the socket; the connection survives any single bad request.

## ResponseWriter

| Method | Output | Use |
|---|---|---|
| `writeResponse(payload)` | full response: `id`, `sessionId`, `code`, `data` | terminal reply to a command |
| `doACK()` | same shape, `data: null`, `code: 200` | accept a long/streaming command (e.g. `NOTIFICATION_SUB`) without answering it |
| `writeEvent(payload)` | response routed to the original request `id`; `code` omitted | SSE-style pushes on an open subscription |

## Sessions

A `SessionObject` holds: `sessionId`, `userId` (null for guest), role, and active subscriptions (queue name + the live write channel; events themselves come from the user's notification queue, not the session). The store maps `sessionId → SessionObject` and has a mutex for map-level operations (lookup, insert, rotate).

- REGISTER/LOGIN **rotate** the session id: create a new `SessionObject` under a fresh id and retire the old one, so the client must take `sessionId` from the response.
- Logout is implicit: closing the socket ends the session's subscriptions (unacked events stay queued); the session itself retires with the id rotation or connection close.

### Session Locking Rule

Each `SessionObject` provides a mutex for synchronizing concurrent access.

- A handler **MUST acquire the Session mutex before its first read or write** to the SessionObject.
- The handler **MUST hold the lock throughout all subsequent SessionObject reads and writes**.
- The handler **MUST release the lock immediately after its final SessionObject read or write**.
- No handler may access SessionObject data without holding its mutex.
- The lock MUST NOT be held across coroutine suspension (`co_await`) or unrelated long-running operations.

Lock order to avoid deadlock when both are needed: session-store map mutex → session-object mutex, never the reverse.

## Concurrency model

| Resource | Protected by | Granularity |
|---|---|---|
| Session store map | store mutex | global |
| `SessionObject` fields | per-session mutex | per session |
| Flight inventory (`seatCount`) | per-flight mutex | per flight |
| Balance / ledger | per-user mutex | per user |
| SQLite connection (all tables, notification queue) | global db mutex | global |

Booking is the only cross-resource write path; it locks flight → user (consistent order everywhere). Money and seats are reserved in one SQLite transaction before the `BOOK_FLIGHT` response is written.

## Notifications

Each user has one persistent notification queue per queue name (currently `BackLog`), stored in SQLite. There is no routing dispatcher; handlers publish, subscribers pull.

```text
business handler (charge, cancel, flight grounded)
        │ publish(userId, "BackLog", payload)
        v
notification queue ── pending events persisted until acked
        ^                         ^
        │ ack(eventId)            │ fetchPending(userId, "BackLog")
        │                         │
NOTIFICATION_SUB handler: doACK ──drain pending──> writeEvent per event
                           live tail: wait on the queue, write + ack each event
```

Queue interface:

```CPP
publish(userId, queueName, payload) -> eventId   // business handlers only
fetchPending(userId, queueName) -> Event[]       // ordered by publish time
ack(userId, queueName, eventId)                  // after the event is written to the socket
```

One subscription = one `(sessionId, queueName)` pair; a second `NOTIFICATION_SUB` for the same pair is rejected. The sub handler first drains `fetchPending`, then waits on the queue and writes + acks each new event until the socket or session closes. Events carry the original subscription request `id` so the client routes them to the right listener. If the socket closes mid-stream, unacked events stay in the queue and are redelivered on the next `NOTIFICATION_SUB` (at-least-once delivery).

## Client

Keepalive: one persistent socket per client session.

```text
Connect -> (REGISTER|LOGIN) -> store rotated sessionId -> subscribe BackLog -> issue commands
```

Requests are pipelined; the client matches responses by `id`, and events by the subscribed request's `id`. Reconnect replays LOGIN with stored credentials, then re-subscribes.

## Storage

| Store | Key | Holds |
|---|---|---|
| users | userId, username (unique) | profile, password hash, balance |
| airports | iataCode | name, city, country |
| flights | flightId | full `Flight` incl. legs, classes, seat inventory |
| bookings | bookingId | `Booking`, passenger snapshots, status |
| tickets | ticketId | `Ticket`, backref to booking |
| ledger | transactionId, per-user index | `Transaction[]`, append-only |
| notification_events | eventId, per-(userId, queue) index | pending/acked event payloads |

Everything lives in one SQLite database file: `users`, `airports`, `flights`, `flight_legs`, `flight_classes`, `bookings`, `passengers`, `tickets`, and an append-only `ledger`. Handlers share a single database connection guarded by a global db mutex — SQLite takes one writer at a time, so the connection is locked for the duration of each statement/transaction. The per-flight and per-user mutexes from the concurrency table stay on top of it to serialize multi-step read-modify-write flows (booking, refund) so no other handler interleaves between the read and the write.
