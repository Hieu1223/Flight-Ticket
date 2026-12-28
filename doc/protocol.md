# Flight Ticket Protocol

This document specifies the planned wire format shared by all Flight Ticket commands. See [commands.md](commands.md) for command-specific fields, [architecture.md](architecture.md) for server behavior, and [flight_req.md](flight_req.md) for business rules.

## General protocol shape

### Framing

The client and server exchange UTF-8 JSON objects on a bidirectional TCP connection. Each frame consists of one serialized JSON object followed by one LF byte (`0x0A`). The 16,384-byte limit includes the LF, leaving up to 16,383 bytes for the JSON object. Measure the encoded bytes because a UTF-8 character can occupy multiple bytes.

A socket read can contain part of a frame, a whole frame, or several frames. Buffer incoming bytes until LF, then decode and parse the preceding bytes as one JSON object. Use escaped newlines such as `\n` inside JSON strings and keep the serialized object on a single line. If the connection fails before the LF arrives, discard the incomplete frame.

### Message flow

Every server frame carries a required `handler`. The value is `RESPONSE` for a reply, including CONNECT replies and errors, or `NOTIFICATION` for a server-pushed event.

| Frame | Direction | How to interpret it |
|---|---|---|
| CONNECT request | Client to server | Opens or resumes a session. It is the first frame on each new socket. |
| CONNECT reply | Server to client | Reports the handshake outcome in `code`. A successful reply includes the session ID and command limit. It has no `seq`. |
| Session command | Client to server | Names the command in `handler`, uses the session bound to the socket, carries the processed sequence, and adds any command inputs at the root. |
| Session reply | Server to client | Completes a command. It has a `code` and a `seq`. |
| Server notification | Server to client | Carries an `event` name and its own `seq`. It omits `requestId` and can arrive between command replies. |
| KEEPALIVE | Client to server | Renews the session and acknowledges processed frames. A valid KEEPALIVE produces no reply. |

After CONNECT succeeds, the client can send multiple independent commands up to the advertised limit. The server emits command replies in request order, including error and busy replies. The client matches each sequenced frame with `handler: RESPONSE` to its oldest pending command. Frames with `handler: NOTIFICATION` can arrive between replies and do not advance the pending command queue. A CONNECT reply is matched to the handshake on its socket. KEEPALIVE has no entry in the pending command queue.

### Identifiers and acknowledgment

- `sessionId` identifies the logical session across socket replacements. Successful resume keeps the same session ID and sequence space.
- `requestId` identifies a client request. All server frames omit this field.
- `seq` identifies a server frame within a session. It starts at 1 and increases in the order the session writer queues frames for delivery.
- `lastProcessedSeq` acknowledges every server frame through that sequence. Start at 0 and advance it only through the highest consecutive sequence the client has processed. Include that value in the next request. On resume, the server sends the unacknowledged frames after the successful CONNECT reply.

## Point-to-Point Protocol diagram

```text
CLIENT                                                                SERVER
  |                                                                        |
  |  CONNECT requestId=c1, lastProcessedSeq=0                              |
  |----------------------------------------------------------------------->|
  |                 CONNECT reply, sessionId=S (no seq)       |
  |<-----------------------------------------------------------------------|
  |                                                                        |
  |  LOGIN requestId=c2, lastProcessedSeq=0                   |
  |----------------------------------------------------------------------->|
  |                                      LOGIN reply, seq=1   |
  |<-----------------------------------------------------------------------|
  |                                                                        |
  |                            Stored flight change event, seq=2           |
  |<-----------------------------------------------------------------------|
  |                              Live flight change event, seq=3           |
  |<-----------------------------------------------------------------------|
  |                                                                        |
  |  KEEPALIVE requestId=c3, lastProcessedSeq=3               |
  |----------------------------------------------------------------------->|
  |                                         No reply to KEEPALIVE          |
  |                                                                        |
  |                              Live flight change event, seq=4           |
  X<--- TCP connection fails before client processes frame 4 --------------|
  |                                                                        |
  |  CONNECT requestId=c4, sessionId=S, lastProcessedSeq=3 (new socket)    |
  |----------------------------------------------------------------------->|
  |                 CONNECT reply, sessionId=S (no seq)       |
  |<-----------------------------------------------------------------------|
  |                       Replay flight change event, seq=4                 |
  |<-----------------------------------------------------------------------|
```

The server sends flight-change notifications without a request ID, including during replay. Each outgoing session frame has its own sequence number. After the client processes a frame, it includes the latest consecutive sequence in its next request or KEEPALIVE.

## Request and reply envelope

| Field | Request | Reply or notification |
|---|---|---|
| `handler` | Required command name. | Required. `RESPONSE` for replies and errors, `NOTIFICATION` for server notifications. |
| `requestId` | Required client-generated request ID. | Omitted. |
| `sessionId` | Required on resume CONNECT. Omitted on fresh CONNECT and on subsequent requests. | Identifies the session. A rejected CONNECT may return null. |
| `lastProcessedSeq` | Required nonnegative integer. Use 0 for a fresh CONNECT. | Omitted. |
| `seq` | Omitted. | Positive integer assigned by the session writer. Omitted on connection-control replies. |
| `code` | Omitted. | Integer status code. 200 means success. |
| `event` | Omitted. | Present only on server notifications and names the notification kind. |

Command inputs, reply values, event details, and error details are fields at the root of the same JSON object. Commands with no inputs and replies with no additional values carry only their envelope fields. The names in the table are reserved at the root. Arrays and records may still be values of named fields.

The sequence number orders outbound session frames across commands and notifications. Clients await a reply before sending a command that depends on its outcome.

## CONNECT

The first request on every TCP socket must be CONNECT. A fresh CONNECT creates a guest session and binds it to the socket. Subsequent requests use that binding. The reply is a connection-control frame and has no `seq`.

```json
{"handler":"CONNECT","requestId":"c-1","lastProcessedSeq":0}
```

```json
{"handler":"RESPONSE","sessionId":"s-77e0","code":200,"maxOutstandingCommands":16}
```

The server advertises the configured outstanding-command limit. A command holds a slot until the client processes its reply, including a busy reply. CONNECT and KEEPALIVE use no command slots.

To resume after a socket error, send CONNECT with the existing session ID and the highest consecutive sequence already processed.

```json
{"handler":"CONNECT","requestId":"c-8","sessionId":"s-77e0","lastProcessedSeq":12}
```

```json
{"handler":"RESPONSE","sessionId":"s-77e0","code":200,"maxOutstandingCommands":16}
```

On successful resume, the server binds the session to the new socket and invalidates the previous socket's binding. The server sends the CONNECT reply before replay. It rejects unknown or expired sessions and invalid resume sequences without replacing the current socket. A client that loses its session ID or processed sequence starts a fresh session.

## Session activity and replay

- The session writer assigns `seq` from 1 in queue order. Command replies, busy replies, and server notifications use the same sequence.
- Every request piggybacks `lastProcessedSeq`, the highest **consecutive** server sequence the client has processed. The server discards retained frames through that number. Ordinary requests carrying a stale acknowledgment cannot move the acknowledged position backward.
- A resume value below the last acknowledged sequence or above the highest sequence the server has attempted to send is invalid. Messages with higher sequences are replayed in order before new ones.
- Delivery is at least once while the session is resumable. The client discards an incomplete frame when the socket fails and suppresses duplicates by sequence within that session. Replaying a response never reruns its command handler.
- An orderly close of the current socket logs the user out and discards session replay frames. A transport error preserves the session until its 15-minute idle timeout. An old socket's close or error cannot revoke the replacement connection.
- If a session is lost, a fresh session starts a new sequence. A purchase retry uses the same purchase idempotency key.

## KEEPALIVE

During periods without commands, the client periodically sends KEEPALIVE with its current `lastProcessedSeq` to keep receiving notifications. A valid KEEPALIVE renews the 15-minute idle timeout. The server applies the acknowledgment in the session layer and sends no reply.

```json
{"handler":"KEEPALIVE","requestId":"c-9","lastProcessedSeq":14}
```

## Server notifications

Use `GET_NOTIFICATION_HISTORY` to retrieve stored notifications. This command reads the authenticated user's history independently of the live stream.

The server starts account notification delivery automatically after a successful LOGIN or REGISTER. It derives the recipient from the authenticated session and queues the authentication reply before sending notifications. It sends stored notifications in database order, followed by live notifications. Each account notification is persisted before dispatch. Each authenticated session for the same user receives its own copy with a sequence number from that session. The monitor can also broadcast a debug notification directly to active sessions for testing.

A notification uses the same TCP framing and server sequence as command replies. It includes `handler: NOTIFICATION`, `sessionId`, `seq`, `code`, and `event`. It omits `requestId`. New notifications include a display `title`, `message`, and `createdAt`. Older stored notifications may lack a timestamp. Event-specific fields can accompany the display text. For example, a flight change includes the flight ID and status and may include a new departure time or cancellation reason.

```json
{
  "handler": "NOTIFICATION",
  "sessionId": "s-77e0",
  "seq": 11,
  "code": 200,
  "event": "FLIGHT_CHANGED",
  "title": "Flight update",
  "message": "FL-3d9a02c7 · CANCELLED",
  "createdAt": "2026-12-11T08:38:00Z",
  "flightId": "FL-3d9a02c7",
  "status": "CANCELLED"
}
```

The client processes notifications in sequence and acknowledges them through `lastProcessedSeq` along with command replies. On successful resume, the server replays unacknowledged notifications before delivering new frames. A new session receives the stored history after authentication.

## REGISTER and LOGIN

REGISTER creates an account from a guest session. LOGIN authenticates a guest session. These commands use the session created by CONNECT. The authenticated reply carries the same session ID.

```json
{
  "handler": "REGISTER",
  "requestId": "c-2",
  "lastProcessedSeq": 0,
  "username":"wire_traveler","password":"secretpw","email":"traveler@example.com"
}
```

```json
{
  "handler": "LOGIN",
  "requestId": "c-2",
  "lastProcessedSeq": 0,
  "username":"wire_traveler","password":"secretpw"
}
```

A successful reply to either request includes the account details.

```json
{
  "handler": "RESPONSE",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "userId":"u-5684c31060f74af8","username":"wire_traveler","balance":100000000
}
```

## GET_BALANCE

Role: customer.

```json
{"handler":"GET_BALANCE","requestId":"c-3","lastProcessedSeq":1}
```

```json
{"handler":"RESPONSE","sessionId":"s-77e0","seq":2,"code":200,"balance":66200000}
```

## Pagination

Collection commands accept an optional zero-based `offset` and a positive `limit` within the server's configured bounds. The defaults are offset 0 and the server's default page limit. Replies echo the applied `offset` and `limit`. Continue with the same filters and set the next offset to the current offset plus the number of items returned. An empty page ends the traversal. A page can contain fewer items than the limit when required by the frame size. Results use a stable sort order. `GET_NOTIFICATION_HISTORY` also provides `nextOffset`, which is null at the end. Automatic notification delivery runs independently of these requests.

### GET_TRANSACTION_HISTORY

Role: customer. Transaction amounts reflect booking charges and refunds recorded in the ledger.

```json
{
  "handler": "GET_TRANSACTION_HISTORY",
  "requestId": "c-4",
  "lastProcessedSeq": 2,
  "offset": 0, "limit": 1
}
```

```json
{
  "handler": "RESPONSE",
  "sessionId": "s-77e0",
  "seq": 3,
  "code": 200,
  "balance": 66200000,
  "transactions": [
    {
      "transactionId": "TX-421bb2994f747ad2",
      "kind": "BOOKING",
      "amount": 33800000,
      "status": "COMPLETED",
      "bookingId": "ABC123",
      "ticketNumber": null,
      "createdAt": "2026-12-11T15:38:00+07:00"
    }
  ],
  "offset": 0, "limit": 1
}
```

## Errors

Errors for commands use the usual reply envelope and occupy the corresponding position in reply order. `error` identifies the failure. Errors produced within a session are sequenced. CONNECT errors are connection-control replies. A malformed frame without a usable request ID is logged. The server closes the connection if it cannot preserve reply order.

```json
{
  "handler": "RESPONSE",
  "sessionId": "s-77e0",
  "seq": 3,
  "code": 503,
  "error":"E_BUSY"
}
```

| Code | Error | Meaning |
|---|---|---|
| 400 | `E_VALIDATION` | A request field is invalid. `field` may identify it. |
| 400 | `E_UNKNOWN_TYPE` | The command type is unknown. |
| 400 | `E_INVALID_RESUME` | The supplied resume sequence is outside the accepted range. |
| 401 | `E_NOT_AUTHENTICATED` | This command requires an authenticated session. |
| 401 | `E_SESSION_INVALID` | The resume session ID is invalid, or the socket has no active session binding. |
| 401 | `E_BAD_CREDENTIALS` | Authentication failed. |
| 403 | `E_ALREADY_LOGGED_IN` | A guest-only command was sent on an authenticated session. |
| 403 | `E_FORBIDDEN` | The current role cannot use the command. |
| 409 | `E_USERNAME_TAKEN` | The username is taken or reserved. |
| 409 | `E_VALIDATION` | A flight update was rejected because the flight is not in `SCHEDULED` status (only `SCHEDULED` flights are editable via `UPDATE_FLIGHT`). |
| 500 | `E_RESPONSE_TOO_LARGE` | An individual result cannot fit in one reply frame. |
| 500 | `E_INTERNAL` | A server operation failed. |
| 503 | `E_BUSY` | All workers were busy. The handler did not start and the client may retry after a delay. |

Money values use integer VND. Timestamps use ISO 8601 with a UTC offset.
