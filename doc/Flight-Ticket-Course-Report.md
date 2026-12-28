# HANOI UNIVERSITY OF SCIENCE AND TECHNOLOGY
## SCHOOL OF INFORMATION AND COMMUNICATION TECHNOLOGY

**NETWORK PROGRAMMING — COURSE PROJECT REPORT**

# ONLINE FLIGHT TICKETING
### A TCP Client–Server Application

| | |
|---|---|
| **Supervisor** | *(To be filled)* |
| **Students** | Nguyễn Ngọc Minh Hiếu — `20235933` |
| | Phạm Thanh Phong — `20235987` |
| **Location & Date** | Hanoi, December 2026 |

---

## Abstract

Online Flight Ticketing is a multi-user TCP client–server application that allows guests, travelers, and administrators to search flights, manage reservations and electronic tickets, receive real-time flight-change notifications, and administer schedules.

The Java Swing client validates inputs locally, displays live server connectivity, and renders structured views including per-leg flight detail cards and a printable `Graphics2D` electronic ticket receipt with a dedicated `COUPON` section. The server owns all authoritative state—catalog, balances, seat allocations, bookings, tickets, and notifications—and exchanges UTF-8 JSON-line frames over persistent TCP sockets with session resumption, sequence numbering, and cumulative acknowledgments.

A single `Database` instance backed by SQLite stores the entire application state as one JSON document inside a `WAL`-mode database with `synchronous=FULL`. All state mutations run inside a `synchronized` transaction that deep-copies the state, validates business rules, persists to SQLite, and commits atomically—preventing overselling, double-refunds, and partial ticket exchanges within a single server instance. Optional SMTP/SMTPS ticket delivery runs asynchronously on a background worker thread.

### Scope of the specification

Chapter I describes the system architecture, technology stack, server session/concurrency model, Swing client, wire logging and monitor, and SQLite storage. Chapter II specifies the wire framing, message groups, field formats, error codes, session states, all 22 client handlers (2 transport + 20 application commands), server-initiated notifications, processing rules, and edge cases. Chapter III summarizes the builds and verification checks actually performed against the source code and live server.

| Component | Primary responsibility |
|---|---|
| Swing client (`flight-client.jar`) | Collect user input, manage TCP reconnect/resume and `KEEPALIVE`, display flights/trips/tickets/wallet/notifications/admin views, and print styled e-ticket receipts. |
| Server (`flight-server.jar`) | Accept TCP connections, authenticate and resume sessions, serialize domain mutations atomically in SQLite, dispatch notifications, and deliver ticket emails via SMTP/SMTPS. |
| Server Monitor (`Monitor.java`) | Provide a Swing dashboard for connections, message-only JSON logs, replay queues, sessions, uptime/worker/SMTP status, and debug broadcasts. |
| Protocol | Define 22 client handlers (2 transport + 20 application) in Groups T and A–E, plus 2 server frame types (`RESPONSE`, `NOTIFICATION`). |

**Keywords:** TCP, Java 25, Java Swing, JSON Lines, session resume, idempotency, concurrency, SQLite, SMTP.

---

## Contents

- **Chapter I. Architecture and design**
  - 1.1. System architecture
  - 1.2. Technology stack
  - 1.3. Server design and session management
    - 1.3.1. From TCP connection to sign-in
    - 1.3.2. Readers, writers, workers, and replay queue
    - 1.3.3. Concurrent requests and single-instance atomicity
    - 1.3.4. From search to confirmed ticket
  - 1.4. Swing client
    - 1.4.1. Screens, connectivity indicator, and threading
    - 1.4.2. Customer and administrator flows
    - 1.4.3. Printable e-ticket receipt
  - 1.5. Wire logs and server monitor
  - 1.6. Data storage in SQLite
- **Chapter II. Protocol specification**
  - 2.1. General conventions
  - 2.2. Message groups
  - 2.3. Field formats and validation
  - 2.4. Enumerated values and error codes
  - 2.5. Session states and resume rules
  - 2.6. Client request specifications
    - 2.6.1. Group T. Transport and session control
    - 2.6.2. Group A. Accounts
    - 2.6.3. Group B. Flight catalog and search
    - 2.6.4. Group C. Bookings and tickets
    - 2.6.5. Group D. Balance and history
    - 2.6.6. Group E. Flight administration
    - 2.6.7. Error classification and recovery
  - 2.7. Server-initiated messages
  - 2.8. Server processing rules
    - 2.8.1. Inventory, legs, and fares
    - 2.8.2. Idempotency and retry safety
    - 2.8.3. Ticket email delivery
    - 2.8.4. Notifications and event dispatch
  - 2.9. Requests, events, and exceptions
    - 2.9.1. Groups A, B, and D
    - 2.9.2. Bookings, exchanges, cancellations, and admin edits
    - 2.9.3. Disconnection and recovery limits
- **Chapter III. Verification and testing**
  - 3.1. Build and packaging
  - 3.2. Live verification against the source code

---

# Chapter I. Architecture and design

## 1.1. System architecture

Online Flight Ticketing uses a centralized client–server architecture over TCP. Multiple desktop clients connect to a single server process. Clients never communicate with each other directly; the server owns the flight catalog, account balances, seat allocations, bookings, tickets, and notifications.

The Maven project has two executable modules (`src/server` and `src/client`). Both are packaged as shaded JARs (`flight-server.jar` and `flight-client.jar`) targeting Java 25.

```text
+-----------------------------------+
|         Swing client (UI)         |
|  Login | Search | Trips | Tickets |
|  Wallet | Notifications | Admin   |
+-----------------+-----------------+
                  |
       Connection (TCP / JSONL)
     Reconnect, resume, KEEPALIVE
                  |
                  v
+-----------------------------------+
|   ServerSocket & Connection       |
|  Reader thread  |  Writer thread  |
+--------+-----------------+--------+
         |                 ^
    CommandMux        Replay queue
 (shared worker pool)  (Session)
         |                 ^
         v                 |
+--------+-----------------+--------+
| Accounts | Catalog | Bookings     |
+--------+-----------------+--------+
         |                 |
         v                 v
+-----------------------------------+
|   Database (synchronized JSON)    |
|  SQLite store(id=1, body TEXT)    |
+--------+-----------------+--------+
         |                 |
         v                 v
  EventDispatcher     TicketDelivery
  (push NOTIFICATION) (SMTP / SMTPS)
```

*Figure 1.1. Client and server architecture.*

### Request routing

Each accepted socket receives a dedicated reader thread (`Connection.run`) and, after a successful `CONNECT` handshake, a dedicated writer thread (`writer-C-<id>`). Incoming session commands are acknowledged against the session's replay queue and dispatched to a fixed worker pool (`SynchronousQueue`, default 8 workers). `CommandMux` routes public commands directly and checks authentication and the `admin` flag before executing customer or administrator commands. Replies and notifications are assigned strictly consecutive per-session sequence numbers and written exclusively by the session's active writer thread.

| Module | Main classes | Responsibility |
|---|---|---|
| `src/server` | `Main`, `Program`, `Server` | Bootstrap runtime config, SQLite database, monthly schedule seeder, worker pool, reaper, dispatcher, mail worker, and optional Swing monitor. |
| | `Connection`, `Wire`, `CommandMux` | Frame UTF-8 JSON lines (max 16,384 bytes), validate inputs, handle `CONNECT`/`KEEPALIVE`, and route application commands. |
| | `Session`, `SessionRegistry` | Manage logical sessions, sequence numbering, bounded replay/event queues, resume handoff, and 15-minute idle expiry. |
| | `Accounts`, `Catalog`, `Bookings` | Handle PBKDF2 authentication, dynamic airports/airlines, role-aware flight search/details, `SCHEDULED`-only updates, overlap-aware inventory, idempotent booking/cancel/change, and impact checks. |
| | `Database`, `MonthlySchedule` | Persist application state as one JSON document in SQLite (`WAL`, `synchronous=FULL`), index per-user notifications, and populate initial schedules when empty. |
| | `EventQueue`, `EventDispatcher`, `Notifications` | Persist and fan out account notifications (`FLIGHT_CHANGED`, `DEBUG_NOTIFICATION`) to active sessions. |
| | `TicketDelivery` | Send confirmation e-ticket emails asynchronously via SMTP/SMTPS with retry backoff. |
| | `Monitor`, `ConnectionRegistry`, `MessageLog` | Track open/closed connections, append JSONL logs (passwords stripped), show message-only payloads, and display live server status. |
| `src/client` | `Main`, `Program`, `Connection`, `Jsons` | Manage persistent TCP socket, auto-resume, 30s `KEEPALIVE`, 20s command timeout, automatic retry for safe/idempotent commands, and connection-state callbacks. |
| | `FlightWindow`, `Ui`, `DateField` | Provide CardLayout navigation (Login / Customer tabs / Admin), header server-status indicator, and shared Swing helpers. |
| | `FlightSearch`, `FlightDetails` | Search one-way/return flights, compare two flights via `GET_FLIGHT_STATS`, display customer flight detail cards, and show a plain complete admin detail table view. |
| | `Checkout` | Multi-step booking/exchange modal (`Passengers` → `Review & pay` for bookings; direct review for ticket changes) with idempotency key reuse on retry. |
| | `AccountViews` | Display paginated bookings, tickets (with styled `Printable` e-ticket receipt), wallet transactions, and paginated notification history. |
| | `FlightAdministration` | Filter flights by date, flight #, airline, and status; preview cancellation impact (`GET_FLIGHT_IMPACT`); edit `SCHEDULED` flights with plain text timestamps; cancel flights. |

*Table 1.1. Main classes by module.*

## 1.2. Technology stack

| Component | Technology | Role |
|---|---|---|
| Language & build | Java 25, Maven (`maven-shade-plugin`) | Compile and package shaded `flight-server.jar` and `flight-client.jar`. |
| Transport | `java.net.Socket`, `ServerSocket` | Persistent bidirectional TCP carrying one UTF-8 JSON object per line (`\n`). |
| Serialization | Gson `2.13.2` | Strict JSON parsing/encoding, null serialization, and HTML escaping disabled. |
| Interface | Java Swing (Nimbus L&F) | Client desktop app and server monitoring window. |
| Database | SQLite via `sqlite-jdbc 3.46.1.0` | Local ACID storage in `WAL` mode with `synchronous=FULL` and `busy_timeout=5000`. |
| Email | Jakarta Mail / `angus-mail 2.0.2` | Background SMTP/SMTPS ticket confirmation delivery with required STARTTLS (unless local relay). |
| Security | `PBKDF2WithHmacSHA256` | 600,000 iterations with random 16-byte hex salt and constant-time comparison (`MessageDigest.isEqual`). |

*Table 1.2. Technologies and their roles.*

## 1.3. Server design and session management

### 1.3.1. From TCP connection to sign-in

The server binds a `ServerSocket` to `FLIGHT_BIND` (default `127.0.0.1`) and `FLIGHT_PORT` (default `4700`). Up to **512** concurrent open connections are permitted via a `Semaphore(512)`.

```text
ServerSocket.accept() → Connection (15s handshake timeout)
                      → CONNECT (fresh or resume)
                      → Session bound to socket (writer started)
                      → LOGIN / REGISTER (authenticates session in place)
```

Unlike stateless HTTP or connection-equals-session servers, an open socket creates **no** session until `CONNECT` succeeds. A fresh `CONNECT` creates a guest session with ID `s-<32 hex chars>`. A resume `CONNECT` rebinds an existing active session to the new socket, retires the old socket, and replays unacknowledged frames without re-running command handlers.

| Lifetime | Stored where | Responsibility |
|---|---|---|
| Socket (`Connection`) | RAM | Carries bytes for one TCP connection; holds `peer`, message counts, and JSONL connection ID (`C-<n>`). |
| Session (`Session`) | RAM (`SessionRegistry`) | Survives transient socket drops for up to **15 minutes** of inactivity; holds `user`, `replay` deque, sequence counters (`next`, `acknowledged`, `attempted`), and event listener. |
| Account (`users`) | SQLite | Persists `userId`, `username`, `email`, `salt`, `hash`, `admin`, and `balance` across restarts. |

*Table 1.3. Connection, session, and account lifetimes.*

### 1.3.2. Readers, writers, workers, and replay queue

1. **Reader thread (`Connection.run`)**: reads one bounded frame at a time through LF (`0x0A`), parses JSON, validates `requestId` / `handler` / `lastProcessedSeq`, advances the acknowledgment cursor, handles `KEEPALIVE` inline with no reply, and submits application commands to the fixed worker pool.
2. **Worker pool (`ThreadPoolExecutor`)**: fixed size (`FLIGHT_WORKERS`, default `8`) with a `SynchronousQueue`. If all workers are occupied, admission is rejected immediately and the server replies `503 E_BUSY` without running the handler.
3. **Session replay queue**: stores every outgoing `RESPONSE` and `NOTIFICATION` with a monotonically increasing `seq` starting at `1`. Up to **16** unacknowledged/running commands (`COMMAND_LIMIT`) and **32** unacknowledged notifications (`EVENT_LIMIT`) may reside in the session queues simultaneously.
4. **Writer thread (`writer-C-<id>`)**: sole writer to the current socket, waiting on `Session.outgoing(...)` and transmitting frames in strict sequence order.

| Resource | Limit | Behavior at limit |
|---|---|---|
| Active connections | `512` | New sockets are closed immediately. |
| Active sessions | `512` | Fresh `CONNECT` returns `503 E_BUSY`. |
| Worker pool | `8` (default, 1–64) | Command returns `503 E_BUSY` immediately; handler does not run. |
| Command window | `16` per session | Reader stops dispatching when running + unacknowledged replies reach 16. |
| Notification buffer | `32` per session | Draining pauses until client ACKs free space. |
| Session idle timeout | `15 minutes` | Reaper runs every `1s` and ends expired sessions. |
| Frame size | `16,384 bytes` | Includes trailing `\n`. Oversized replies return `500 E_RESPONSE_TOO_LARGE`. |

*Table 1.4. Server resource limits and backpressure.*

### 1.3.3. Concurrent requests and single-instance atomicity

Multiple reader and worker threads execute concurrently. Every state-changing domain operation executes inside `Database.transact(...)`, which is `synchronized` on the single `Database` instance:

- Creates a deep copy (`state.deepCopy()`).
- Runs all validation, idempotency checks, seat availability checks, balance checks, and updates on the copy.
- Writes the updated JSON document to SQLite only if `next` differs from `state`.
- Replaces the in-memory `state` reference only after SQLite succeeds, indexes newly appended notifications, and wakes `EventDispatcher` / `TicketDelivery`.

If any step throws a domain error or SQL exception, `state` is unchanged and nothing is committed. Within **one server instance**, this eliminates overselling, duplicate ticket numbering, double-refunds, and partial ticket exchanges. *(Limitation: running two separate `flight-server.jar` processes against the same SQLite file is not coordinated by this in-memory lock.)*

### 1.3.4. From search to confirmed ticket

```text
Client                    Server                         SQLite
  |-- LIST_AIRPORTS ------>|                                |
  |-- LIST_AIRLINES ------>|                                |
  |-- SEARCH_FLIGHTS ----->|-- read state ----------------->|
  |-- GET_FLIGHT --------->|-- read state ----------------->|
  |-- RESERVE_BOOKING ---->|                                |
  |   (idempotencyKey K)   |-- transact(deepCopy) --------->|
  |                        |   check outcome K              |
  |                        |   check legs, seats, balance   |
  |                        |   debit, sell seats,           |
  |                        |   issue ticket, log TX,        |
  |                        |   enqueue SMTP job, save K     |
  |<-- 200 CONFIRMED ------|<-- commit ---------------------|
```

*Figure 1.2. End-to-end reservation flow.*

## 1.4. Swing client

### 1.4.1. Screens, connectivity indicator, and threading

`FlightWindow` uses a `CardLayout` to switch between **Login**, **Customer** (`Flights`, `My Trips`, `Tickets`, `Wallet`, `Notifications` with unread count), and **Admin** (`Flight administration`). A single-threaded `ExecutorService` executes network calls off the Swing EDT; UI updates always run on the EDT via `SwingWorker.done()` or `SwingUtilities.invokeLater(...)`.

The top header bar displays a live server connectivity indicator updated from `Connection.onConnectionState(...)`:
- `● Connecting…` (amber) during initial startup
- `● Server online` (green) after a successful `CONNECT`
- `● Server offline` (red) when the socket drops or resets

### 1.4.2. Customer and administrator flows

- **Customer**:
  - Searches one-way or return trips via `SEARCH_FLIGHTS` (airports and airline names loaded dynamically via `LIST_AIRPORTS` and `LIST_AIRLINES`).
  - Inspects rich flight detail cards and compares two flights via `GET_FLIGHT_STATS`.
  - Books or exchanges tickets through `Checkout` (no baggage, extra services, or add-ons): `Passengers` → `Review & pay` (with `email`-only contact) for new bookings; direct review for ticket changes.
  - Manages trips (`LIST_BOOKINGS`, `GET_BOOKING`), tickets (`LIST_TICKETS`, `CANCEL_TICKET`, `CHANGE_TICKET`, `Print ticket`), wallet (`GET_TRANSACTION_HISTORY`), and paginated stored notifications (`GET_NOTIFICATION_HISTORY`).
- **Administrator**:
  - Searches all flights (any status, past or future) through role-aware `SEARCH_FLIGHTS` with filters for `Operating date`, `Flight #`, `Airline`, and `Status`, plus a single `Search` button (no redundant `All dates` or `Refresh` buttons).
  - Views a plain, aligned, complete **Details** dialog (`Flight ID`, `Flight number`, `Airline`, `Operating date`, `Status`, `Route`, `Departure`, `Arrival`, plus aligned `Legs`, `Classes`, and `Segment fares` tables).
  - Edits **only `SCHEDULED` flights** (`UPDATE_FLIGHT`) in a tabbed dialog (`Journey` with plain text timestamp inputs—no calendar buttons—and `Segment fares`). `status` is not editable via `UPDATE_FLIGHT`.
  - Previews cancellation impact via `GET_FLIGHT_IMPACT` (`affectedBookings`, `affectedTickets`, `affectedCoupons`, `estimatedRefund`) before confirming `CANCEL_FLIGHT`.
  - Creating flights (`CREATE_FLIGHT`) is not exposed in this version.

### 1.4.3. Printable e-ticket receipt

Clicking **Print ticket** calls `GET_BOOKING` to retrieve full segment departure/arrival times, contact email, booking status, and total, then displays `AccountViews.TicketReceiptPanel`—a styled `GridBagLayout` / `BorderLayout` Swing panel implementing `java.awt.print.Printable`:

- Navy header banner (`FLIGHT TICKET RECEIPT` / `Electronic Ticket (E-TKT)`).
- Metadata grid (`TICKET NUMBER`, `BOOKING REFERENCE`, `ISSUED AT`, `STATUS` badge).
- `PASSENGER` section (`NAME`, `ID / PASSPORT`, `BIRTH DATE`, `CONTACT`).
- **`COUPON`** section with one bordered card per coupon (sequence, flight number, airline, cabin class, status badge, bold origin/destination codes with drawn `Graphics2D` arrow, `DEPARTS`, and `ARRIVES`).
- `SUMMARY` strip (`BOOKING TOTAL`, `COUPONS`) and footer notice.
- Prints cleanly via `PrinterJob` scaled to fit the page's imageable area.

## 1.5. Wire logs and server monitor

`MessageLog` appends one JSONL line per event (`OPEN`, `RECEIVE`, `SEND`, `ERROR`, `CLOSE`) to `FLIGHT_LOG` (default `flight-server.jsonl`), indexing file offsets per connection for fast pagination. Any `password` field is stripped before writing.

The Swing server monitor (`Monitor.java`) displays:
- **Connections tab**: open/closed sockets, paginated message log, and replay queue snapshot. Selecting a log entry displays **only the inner `message` JSON object** (without the outer `time`, `connectionId`, `direction`, `replay` wrapper).
- **Sessions tab**: active, detached, expired, and closed sessions, replay frames, and a **Send debug notification** broadcast button.
- **Bottom status bar** (refreshed every 550 ms): `● Running` / `● Stopping`, uptime (`HH:mm:ss`), active/total workers, DB event count, and SMTP status (`SMTP enabled (N pending)` or `SMTP disabled`).

## 1.6. Data storage in SQLite

SQLite stores the entire state in one row:

```sql
CREATE TABLE IF NOT EXISTS store (
    id   INTEGER PRIMARY KEY CHECK(id = 1),
    body TEXT NOT NULL
);
```

Configured pragmas: `PRAGMA busy_timeout=5000`, `PRAGMA journal_mode=WAL`, `PRAGMA synchronous=FULL`.

| Root JSON key | Type | Contents |
|---|---|---|
| `users` | object | Keyed by `username`: `userId`, `username`, `email`, `salt`, `hash`, `admin`, `balance`. |
| `airports` | object | Keyed by `iataCode`: `iataCode`, `name`, `city`, `country`. Seeded when empty by `MonthlySchedule`. |
| `airlines` | object | Keyed by `code`: `code`, `name`. Seeded when empty by `MonthlySchedule`. |
| `flights` | object | Keyed by `flightId`: `flightId`, `flightNumber`, `airline`, `operatingDate`, `status`, `legs`, `segmentFares`. |
| `bookings` | object | Keyed by `bookingId`: `booking`, `tickets`, `allocations`. |
| `transactions` | array | Ledger entries (`userId`, `transactionId`, `kind`, `amount`, `status`, `bookingId`, `ticketNumber`, `createdAt`). |
| `events` | array | Persisted notifications (`userId`, `payload`). Indexed in RAM per `userId`. |
| `outcomes` | object | Keyed by `userId/command/idempotencyKey`: saved `input` and `reply`. |
| `sold` | object | Keyed by `flightId/cabin/legPosition`: count of sold seats. |
| `delivery` | array | SMTP email jobs (`email`, `bookingId`, `ticketNumber`, `flights`, `status`). |
| `nextTicket` | integer | Monotonic 13-digit ticket serial starting at `7380000000001`. |

*Table 1.5. SQLite root JSON document schema.*

---

# Chapter II. Protocol specification

## 2.1. General conventions

Every TCP frame is a single compact UTF-8 JSON object terminated by one LF byte (`0x0A`). Maximum frame size is **16,384 bytes** including LF.

**Request envelope:**

```json
{
  "handler": "STRING",
  "requestId": "STRING",
  "lastProcessedSeq": 0
}
```

**Reply envelope (`RESPONSE`):**

```json
{
  "handler": "RESPONSE",
  "requestId": "STRING",
  "sessionId": "s-...",
  "seq": 1,
  "code": 200
}
```

**Notification envelope (`NOTIFICATION`):**

```json
{
  "handler": "NOTIFICATION",
  "sessionId": "s-...",
  "seq": 2,
  "code": 200,
  "event": "FLIGHT_CHANGED",
  "title": "Flight update",
  "message": "FL-... · CANCELLED",
  "createdAt": "2026-12-28T08:00:00Z"
}
```

Note on source-of-truth differences from older docs:
- `RESPONSE` frames **include `requestId`**; `NOTIFICATION` frames omit it.
- The command discriminator is **`handler`** (not `type`).
- `sessionId` is required only on resume `CONNECT`; subsequent requests use the socket's bound session.
- Notifications are pushed automatically after `LOGIN`/`REGISTER`; there is no `NOTIFICATION_SUB` command.

Money values are integer VND. Dates use `YYYY-MM-DD`. Timestamps use ISO 8601 with UTC offset (`YYYY-MM-DDTHH:mm:ssZ` or `±HH:MM`).

## 2.2. Message groups

The server supports **22 client handlers** (2 transport + 20 application) and emits **2 server frame types** (`RESPONSE`, `NOTIFICATION`).

| Group | Access | Client handlers |
|---|---|---|
| T. Transport | Socket / connected | `CONNECT`, `KEEPALIVE` |
| A. Accounts | Guest / authenticated | `REGISTER`, `LOGIN`, `LOGOUT` |
| B. Catalog & search | Public (role-aware where noted) | `LIST_AIRPORTS`, `LIST_AIRLINES`, `SEARCH_FLIGHTS`*, `GET_FLIGHT_STATS`, `GET_FLIGHT`* |
| C. Bookings & tickets | Customer / authenticated | `RESERVE_BOOKING`, `GET_BOOKING`, `LIST_BOOKINGS`, `LIST_TICKETS`, `CANCEL_TICKET`, `CHANGE_TICKET` |
| D. Balance & history | Authenticated | `GET_BALANCE`, `GET_TRANSACTION_HISTORY`, `GET_NOTIFICATION_HISTORY` |
| E. Flight administration | Admin (`admin = true`) | `GET_FLIGHT_IMPACT`, `UPDATE_FLIGHT`, `CANCEL_FLIGHT` |

*Table 2.1. Implemented commands (`*` = role-aware response/filtering).*

*(Removed from this version: `GET_ADMIN_FLIGHT`, `CREATE_FLIGHT`, `LIST_FLIGHTS`. Removed fields: `baggageOptions`, `extraServiceOptions`, `addOns`, `airlineNote` / `note`.)*

## 2.3. Field formats and validation

`Wire.java` validates all fields before handlers mutate state:

- Strings reject empty values, UTF-8 byte lengths above the field limit, and ASCII control characters (`< 32` or `127`).
- Integers must match `-?[0-9]+` within explicit `[min, max]` bounds.
- `username`: `[a-zA-Z0-9_-]{3,32}` (cannot be `admin` on `REGISTER`).
- `password`: 8–128 UTF-8 bytes.
- `email`: `[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9.-]+` (max 120 bytes).
- `date`: `YYYY-MM-DD`, valid calendar date, year > 0.
- `timestamp`: `YYYY-MM-DDTHH:mm:ss(Z|[+-]HH:MM)`.
- Pagination: `offset` in `[0, 10_000_000]` (default `0`), `limit` in `[1, 50]` (default `20`). Frame budget is `FRAME_LIMIT - 512` bytes.

## 2.4. Enumerated values and error codes

- **Cabin classes:** `ECONOMY`, `BUSINESS`, `FIRST`.
- **Flight statuses:** `SCHEDULED`, `BOARDING`, `DEPARTED`, `LANDED`, `CANCELLED`.
- **Booking / booked flight statuses:** `CONFIRMED`, `CANCELLED`, `EXPIRED`.
- **Coupon statuses:** `OPEN`, `EXPIRED`, `CANCELLED`.
- **Stats sampling:** `MIN`, `MAX`, `AVERAGE`. **Stats metrics:** `FARE`, `DURATION`, `STOPS`.
- **Transaction kinds:** `BOOKING`, `REFUND`.

| Code | Error | Meaning |
|---|---|---|
| 400 | `E_VALIDATION` | Invalid or missing request field (`field` may identify it). |
| 400 | `E_UNKNOWN_TYPE` | Unknown `handler` name. |
| 400 | `E_INVALID_RESUME` | `lastProcessedSeq` outside `[acknowledged, attempted]`, or nonzero on fresh `CONNECT`. |
| 400 | `E_INVALID_BOOKING` | Empty flights/passengers or invalid birth date. |
| 400 | `E_INVALID_ITINERARY` | Invalid leg range, airline mismatch, disconnected route, or non-increasing times. |
| 401 | `E_NOT_AUTHENTICATED` | Authenticated user required. |
| 401 | `E_SESSION_INVALID` | Missing/expired session ID, or command sent before `CONNECT`. |
| 401 | `E_BAD_CREDENTIALS` | Invalid username or password. |
| 402 | `E_INSUFFICIENT_BALANCE` | Wallet balance cannot cover total ticket fare. |
| 403 | `E_ALREADY_LOGGED_IN` | `LOGIN` or `REGISTER` sent on an already authenticated session. |
| 403 | `E_FORBIDDEN` | Admin-only command sent by non-admin user. |
| 404 | `E_FLIGHT_NOT_FOUND` | Unknown `flightId`. |
| 404 | `E_BOOKING_NOT_FOUND` | Unknown or unauthorized `bookingId`. |
| 404 | `E_TICKET_NOT_FOUND` | Unknown or unauthorized `ticketNumber`. |
| 409 | `E_USERNAME_TAKEN` | Username already exists or is reserved (`admin`). |
| 409 | `E_IDEMPOTENCY_CONFLICT` | Same idempotency key reused with different request input. |
| 409 | `E_SOLD_OUT` | Flight not sellable, already departed, missing segment fare, or insufficient seats. |
| 409 | `E_NOT_CANCELLABLE` | No `OPEN` coupons remaining, or `CANCEL_FLIGHT` on a `LANDED` flight. |
| 409 | `E_NOT_CHANGEABLE` | At least one coupon on the ticket is not `OPEN`. |
| 409 | `E_VALIDATION` | `UPDATE_FLIGHT` attempted on a flight whose status is not `SCHEDULED` (`field: "status"`). |
| 500 | `E_RESPONSE_TOO_LARGE` | Single reply frame exceeds `16,384` bytes. |
| 500 | `E_INTERNAL` | Unexpected server or database error. |
| 503 | `E_BUSY` | Session table full (512) or all worker threads occupied. |

*Table 2.2. Error codes and meanings.*

## 2.5. Session states and resume rules

```text
Socket opened → (await CONNECT, 15s) → Guest session
Guest → REGISTER / LOGIN → Authenticated session (+ auto notification hook)
Authenticated → LOGOUT → Guest session (notification hook revoked)
Any active session → transport error → Detached (kept 15 min for resume)
Detached → CONNECT(sessionId, lastProcessedSeq) → Reattached + replay
Any active session → clean EOF / 15m idle / shutdown → Ended
```

- Ordinary requests ignore stale `lastProcessedSeq` values and reject values above `attempted`.
- Resume `CONNECT` rejects `lastProcessedSeq < acknowledged` or `> attempted` without replacing the current socket.
- The client drops its socket if it receives a gap (`seq != processed + 1`) and automatically resumes.

## 2.6. Client request specifications

### 2.6.1. Group T. Transport and session control

- **`CONNECT`**: first frame on each socket. Fresh: `{"handler":"CONNECT","requestId":"c-1","lastProcessedSeq":0}`. Resume adds `"sessionId"`. Replies with `sessionId`, `code: 200`, `maxOutstandingCommands: 16` (no `seq`).
- **`KEEPALIVE`**: `{"handler":"KEEPALIVE","requestId":"c-k","lastProcessedSeq":12}`. Applies ACK and resets idle timer. Sends **no reply**.

### 2.6.2. Group A. Accounts

- **`REGISTER`** (guest only): `{username, password, email}` → `{userId, username, admin: false, balance: 100000000}`. Starts notification delivery.
- **`LOGIN`** (guest only): `{username, password}` → `{userId, username, admin, balance}`. Starts notification delivery.
- **`LOGOUT`** (any active session): no extra fields → `{code: 200}`. Revokes notification listener and clears `user`.

### 2.6.3. Group B. Flight catalog and search

- **`LIST_AIRPORTS`**: `{offset?, limit?}` → `{airports: [{iataCode, name, city, country}], offset, limit}`.
- **`LIST_AIRLINES`**: `{offset?, limit?}` → `{airlines: [{code, name?}], offset, limit}`. Dynamically derived from `state.airlines` and `state.flights`.
- **`SEARCH_FLIGHTS`** *(role-aware)*: `{filter, offset?, limit?}`.
  - **Guest / customer**: `filter` requires distinct valid `origin` and `destination`; optional `departDate`, `airline`. Returns sellable future flights (`SCHEDULED`/`BOARDING`, `departTime > now`) with `classes` (per-cabin `seatCount` and `price`).
  - **Admin**: `filter` and all fields (`origin`, `destination`, `departDate`, `operatingDate`, `airline`, `flightNumber` substring, `status`) are optional. Returns all statuses and past/future flights, adding `status`, `operatingDate`, and top-level `total`.
- **`GET_FLIGHT_STATS`**: `{filter, sampling, metrics?}` → `{sampling, stats}`. Uses customer-mode matching (`origin` and `destination` required).
- **`GET_FLIGHT`** *(role-aware)*: `{flightIds: [1..12 IDs]}` → `{flights: [...]}`. Returns flight summary plus `operatingDate`, `status`, `legs`. **Admins additionally receive `segmentFares`.**

### 2.6.4. Group C. Bookings and tickets

- **`RESERVE_BOOKING`** (authenticated, idempotent):
  `{idempotencyKey, booking: {flights: [{flightId, startLeg, endLeg, classType, airline?}], passengers: [{fullName, birthDate, idNumber}], contact: {email}}}`.
  Returns `{bookingId, status: "CONFIRMED", balance, transaction: {amount, status: "COMPLETED"}}` (or non-200 with `status: "FAILED"`).
- **`GET_BOOKING`**: `{bookingId, offset?, limit?}` → `{booking, tickets, offset, limit}`.
- **`LIST_BOOKINGS`**: `{status?, offset?, limit?}` → `{bookings: [{bookingId, type, status, passengerCount, createdAt, origin, destination}], offset, limit}`. `type` is `RETURN` when final destination equals first origin, else `ONEWAY`.
- **`LIST_TICKETS`**: `{offset?, limit?}` → `{tickets, offset, limit}` (coupons identify flights by `flightNumber`).
- **`CANCEL_TICKET`** (idempotent): `{ticketNumber, idempotencyKey}` → `{ticketNumber, status: "CANCELLED", balance, transaction}`.
- **`CHANGE_TICKET`** (idempotent): `{ticketNumber, idempotencyKey, booking: {flights: [...]}}` → `{bookingId, ticketNumber, status: "CONFIRMED", balance, transaction, refundTransaction}`. Requires all coupons on the original ticket to be `OPEN`.

### 2.6.5. Group D. Balance and history

- **`GET_BALANCE`**: no extra fields → `{balance}`.
- **`GET_TRANSACTION_HISTORY`**: `{offset?, limit?}` → `{balance, transactions, offset, limit}` (newest first).
- **`GET_NOTIFICATION_HISTORY`**: `{offset?, limit?}` → `{notifications, offset, limit, total, nextOffset}` (oldest first; `nextOffset` is `null` at end).

### 2.6.6. Group E. Flight administration

All Group E commands require `admin = true` (otherwise `403 E_FORBIDDEN`).

- **`GET_FLIGHT_IMPACT`**: `{flightId}` → `{flightId, status, affectedBookings, affectedTickets, affectedCoupons, estimatedRefund}`. Read-only preview before cancellation.
- **`UPDATE_FLIGHT`**: `{flightId, legs?, segmentFares?}` → `{flight}`.
  - **Only flights in `SCHEDULED` status are editable.** Any other status returns `409 E_VALIDATION` with `field: "status"`.
  - `status` cannot be changed via `UPDATE_FLIGHT` (passing a value other than `"SCHEDULED"` returns `400 E_VALIDATION`).
  - If seats have already been sold on the flight, leg count and each leg's `origin`/`destination` cannot change (`409 E_INVALID_ITINERARY`). Time changes update affected bookings and store `FLIGHT_CHANGED` notifications atomically.
- **`CANCEL_FLIGHT`**: `{flightId, reason}` → `{flightId, status: "CANCELLED", affectedBookings}`. Rejects `LANDED` flights (`409 E_NOT_CANCELLABLE`), marks already-`CANCELLED` as no-op (`affectedBookings: 0`), stores `FLIGHT_CHANGED` notifications, releases all `OPEN` coupons, and refunds affected users atomically.

### 2.6.7. Error classification and recovery

Errors return the standard `RESPONSE` envelope with a non-200 `code`, symbolic `error`, and optional `field`. For `RESERVE_BOOKING` failures, `status: "FAILED"` is also added. The client automatically retries `GET_*`, `LIST_*`, `SEARCH_FLIGHTS`, and any request carrying `idempotencyKey` after a reconnect if the original reply was not replayed.

## 2.7. Server-initiated messages

On `LOGIN` or `REGISTER`, the server queues the auth reply first, registers the session in `EventQueue` under `userId`, and drains stored notifications from `Database.notifications(userId, cursor, free)`. `EventDispatcher` polls newly committed `events` and triggers live delivery. Debug broadcasts from the server monitor (`DEBUG_NOTIFICATION`) enqueue transiently without persisting to SQLite.

## 2.8. Server processing rules

### 2.8.1. Inventory, legs, and fares

Sold seats are indexed by `flightId/cabin/legPosition`. Availability for a selected range `[startLeg..endLeg]` is the minimum remaining seat count across every covered leg against the matching `segmentFares` row. Same-purchase multi-passenger demand is accumulated in `planned` before committing `sold`.

### 2.8.2. Idempotency and retry safety

Idempotency keys are scoped as `userId/command/idempotencyKey` and persisted inside `state.outcomes` in the same `Database.transact(...)` block as the mutation. Reusing a key with identical input returns the original saved reply; reusing it with different input returns `409 E_IDEMPOTENCY_CONFLICT`.

### 2.8.3. Ticket email delivery

Confirmed bookings insert one `PENDING` job per issued ticket into `state.delivery`. `TicketDelivery` runs in a background thread when `FLIGHT_SMTP_URL` is configured (supporting `smtps://` or `smtp://` with required STARTTLS unless `FLIGHT_SMTP_LOCAL_RELAY=1`). Failed sends retry after 60 seconds without affecting the committed booking.

### 2.8.4. Notifications and event dispatch

Flight schedule updates and cancellations write `FLIGHT_CHANGED` records into `state.events` inside the **same** transaction as the flight mutation. Each session tracks its own `cursor` and `EVENT_LIMIT` (`32`), so a slow client cannot block other sessions.

## 2.9. Requests, events, and exceptions

### 2.9.1. Groups A, B, and D

- `REGISTER` reserves the username `admin` (`409 E_USERNAME_TAKEN`).
- `LOGIN` allows multiple concurrent sessions for the same user (unlike single-session games).
- `GET_NOTIFICATION_HISTORY` reads stored history independently of the live `NOTIFICATION` stream. Debug broadcasts are not persisted and do not appear in history.

### 2.9.2. Bookings, exchanges, cancellations, and admin edits

- Coupon expiry is evaluated dynamically: an `OPEN` coupon whose segment `departTime <= now` behaves as `EXPIRED`.
- Cancelling a single ticket releases all remaining `OPEN` coupons on that ticket; the parent booked flight becomes `CANCELLED` once all passengers' coupons on it are `CANCELLED`.
- `CHANGE_TICKET` runs release + refund + replacement purchase on one deep copy; failure leaves the original ticket and wallet balance untouched.
- `UPDATE_FLIGHT` rejects any flight whose status is not `SCHEDULED` (`409 E_VALIDATION`, `field: "status"`).

### 2.9.3. Disconnection and recovery limits

- Clean TCP EOF ends the session and clears its replay queue.
- Transport errors detach the socket and preserve the session for 15 minutes so the client can resume with `CONNECT`.
- A server restart clears all in-memory sessions; clients start a fresh session and sign in again (reusing `idempotencyKey` if recovering an uncertain purchase).

---

# Chapter III. Verification and testing

## 3.1. Build and packaging

The project targets Java 25 (`openjdk 25.0.5.1`). In this environment, Maven (`mvn`) was not on `PATH`, so both modules were compiled directly with `javac --release 25` against the existing Maven repository dependencies (`gson-2.13.2`, `sqlite-jdbc-3.46.1.0`, `angus-mail-2.0.2`, `jakarta.mail-api`, `jakarta.activation-api`) and repackaged into the shaded JARs preserving original manifests and `META-INF/services`:

- `src/server/target/flight-server.jar` and `build/java/flight-server.jar`
- `src/client/target/flight-client.jar` and `build/java/flight-client.jar`

Both modules compiled with exit code `0` and no errors.

## 3.2. Live verification against the source code

The following end-to-end TCP smoke tests and rendering checks were executed against temporary copies of `build/java/flight-ticket.db` (leaving the production database untouched):

| Check | Result |
|---|---|
| `CONNECT` (fresh guest session) | `code=200`, valid `sessionId` returned. |
| `LIST_AIRPORTS` (from SQLite `state.airports`) | `code=200`, `count=8`. |
| `LIST_AIRLINES` (from SQLite `state.airlines` / flights, no `note` field) | `code=200`, `hasNote=False`. |
| `SEARCH_FLIGHTS` as guest (missing `origin`/`destination`) | `code=400`, `E_VALIDATION`. |
| `SEARCH_FLIGHTS` as guest (`HAN → SGN`) | `code=200`, `hasTotal=False`, `hasStatus=False`. |
| `SEARCH_FLIGHTS` as admin (optional `operatingDate`, `airline`, `flightNumber`) | `code=200`, `hasTotal=True`, `hasStatus=True`. |
| `GET_FLIGHT` as guest vs. admin | Guest: `hasSegmentFares=False`. Admin: `hasSegmentFares=True`. Both: `hasBaggage=False`, `hasExtras=False`, `hasAirlineNote=False`. |
| Removed commands (`GET_ADMIN_FLIGHT`, `CREATE_FLIGHT`, `LIST_FLIGHTS`) | All return `code=400`, `E_UNKNOWN_TYPE`. |
| `GET_FLIGHT_IMPACT` as admin | `code=200`, returns `affectedBookings`, `affectedTickets`, `affectedCoupons`, `estimatedRefund`. |
| `UPDATE_FLIGHT` on `LANDED` flight | `code=409`, `E_VALIDATION`, `field=status`. |
| Swing e-ticket receipt (`TicketReceiptPanel`) | Rendered to `640×883` PNG; all sections, badges, and `COUPON` cards aligned with no clipping. |
| Swing customer `FlightDetails` page | Rendered to `680×844` PNG; header, summary strip, and per-leg cards aligned with no clipping. |

*Table 3.1. Verification checks performed against the current build.*

### Known limits of this verification

- No automated JUnit suite exists in the repository; checks above are targeted live TCP smoke tests and off-screen Swing layout renders.
- Gmail SMTP delivery (`smtps://smtp.gmail.com:465`) is configured in `build/java/server.config.json`, but no live email send was executed during the isolated smoke tests.
- Load testing, multi-hour soak testing, and real network-partition recovery were not benchmarked.
