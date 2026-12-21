# Flight Ticket Protocol

The client and server exchange UTF-8 JSON objects over TCP. Each frame ends with a single LF byte. The maximum frame size is 16,384 bytes including LF. The reader assembles complete frames across socket reads. See [architecture.md](architecture.md) for server behavior and [flight_req.md](flight_req.md) for business rules. [commands.md](commands.md) describes domain commands. This document defines their common wire envelope.

## Point-to-Point Protocol diagram

```text
CLIENT                                                                SERVER
  |                                                                        |
  |  CONNECT requestId=c1, lastProcessedSeq=0                              |
  |----------------------------------------------------------------------->|
  |                 CONNECT reply requestId=c1, sessionId=S (no seq)       |
  |<-----------------------------------------------------------------------|
  |                                                                        |
  |  LOGIN requestId=c2, sessionId=S, lastProcessedSeq=0                   |
  |----------------------------------------------------------------------->|
  |                                      LOGIN reply requestId=c2, seq=1   |
  |<-----------------------------------------------------------------------|
  |                                                                        |
  |  NOTIFICATION_SUB requestId=c3, sessionId=S, lastProcessedSeq=1        |
  |----------------------------------------------------------------------->|
  |                                Subscription ACK requestId=c3, seq=2    |
  |<-----------------------------------------------------------------------|
  |                               Stored flight change requestId=c3, seq=3 |
  |<-----------------------------------------------------------------------|
  |                                 Live flight change requestId=c3, seq=4 |
  |<-----------------------------------------------------------------------|
  |                                                                        |
  |  KEEPALIVE requestId=c4, sessionId=S, lastProcessedSeq=4               |
  |----------------------------------------------------------------------->|
  |                                         No reply to KEEPALIVE          |
  |                                                                        |
  |                                 Live flight change requestId=c3, seq=5 |
  X<--- TCP connection fails before client processes frame 5 ------        |
  |                                                                        |
  |  CONNECT requestId=c5, sessionId=S, lastProcessedSeq=4 (new socket)    |
  |----------------------------------------------------------------------->|
  |                 CONNECT reply requestId=c5, sessionId=S (no seq)       |
  |<-----------------------------------------------------------------------|
  |                             Replay live change requestId=c3, seq=5     |
  |<-----------------------------------------------------------------------|
```

The subscription keeps request ID c3 across the reconnect. Each outgoing session frame has its own sequence number. After the client processes a frame, it includes the latest consecutive sequence in its next request or KEEPALIVE.

## Request and reply envelope

| Field | Request | Reply or event |
|---|---|---|
| `type` | Required command name. | Omitted. |
| `requestId` | Required client-generated request ID. | Echoes the initiating request ID. SSE events echo the subscription request ID. |
| `sessionId` | Required after CONNECT. Omit it on a fresh CONNECT and send the existing ID on resume. | Identifies the session. A rejected CONNECT may return null. |
| `lastProcessedSeq` | Required nonnegative integer. Use 0 for a fresh CONNECT. | Omitted. |
| `seq` | Omitted. | Positive integer assigned by the session writer. Omitted on connection-control replies. |
| `code` | Omitted. | Integer status code. 200 means success. |
| `event` | Omitted. | Present only on SSE event frames and names the event kind. |

Command inputs, reply values, event details, and error details are fields at the root of the same JSON object. Commands with no inputs and replies with no additional values carry only their envelope fields. The names in the table are reserved at the root. Arrays and records may still be values of named fields.

The client uses `requestId` to correlate replies, including when concurrent commands finish out of order. It keeps request IDs distinct while requests are outstanding and keeps the subscription request ID reserved for the life of that subscription. The sequence number orders outbound session frames across commands and SSE. Clients await a reply before sending a command that depends on its outcome.

## CONNECT

The first request on every TCP socket must be CONNECT. A fresh CONNECT creates a guest session. The reply is a connection-control frame and has no `seq`.

```json
{"type":"CONNECT","requestId":"c-1","lastProcessedSeq":0}
```

```json
{"requestId":"c-1","sessionId":"s-77e0","code":200,"maxOutstandingCommands":16}
```

The server advertises the configured outstanding-command limit. A command holds a slot until the client processes its reply, including a busy reply. CONNECT and KEEPALIVE use no command slots.

To resume after a socket error, send CONNECT with the existing session ID and the highest consecutive sequence already processed. The request ID in this example identifies the CONNECT attempt.

```json
{"type":"CONNECT","requestId":"c-8","sessionId":"s-77e0","lastProcessedSeq":12}
```

```json
{"requestId":"c-8","sessionId":"s-77e0","code":200,"maxOutstandingCommands":16}
```

The server sends the CONNECT reply before replay. It rejects unknown or expired sessions and invalid resume sequences without replacing the current socket. A client that loses its session ID or processed sequence starts a fresh session.

## Session activity and replay

- The session writer assigns `seq` from 1 in queue order. Command replies, busy replies, subscription acknowledgments, and SSE events use the same sequence.
- Every request piggybacks `lastProcessedSeq`, the highest **consecutive** server sequence the client has processed. The server discards retained frames through that number. Ordinary requests carrying a stale acknowledgment cannot move the acknowledged position backward.
- A resume value below the last acknowledged sequence or above the highest sequence the server has attempted to send is invalid. Messages with higher sequences are replayed in order before new ones.
- Delivery is at least once while the session is resumable. The client discards an incomplete frame when the socket fails and suppresses duplicates by sequence within that session. Replaying a response never reruns its command handler.
- An orderly close of the current socket logs the user out and discards session replay frames. A transport error preserves the session until its 15-minute idle timeout. An old socket's close or error cannot revoke the replacement connection.
- If a session is lost, a fresh session starts a new sequence. A purchase retry uses the same purchase idempotency key. Its request ID identifies the new request attempt.

## KEEPALIVE

During an SSE subscription, the client periodically sends KEEPALIVE with its current `lastProcessedSeq`, including during periods without other commands. A valid KEEPALIVE renews the 15-minute idle timeout. The server applies the acknowledgment in the session layer and sends no reply.

```json
{"type":"KEEPALIVE","requestId":"c-9","sessionId":"s-77e0","lastProcessedSeq":14}
```

## NOTIFICATION_SUB

An authenticated client opens an SSE-style stream over the same TCP connection. The server derives the recipient userId from the session. One request starts both history and live delivery.

```json
{"type":"NOTIFICATION_SUB","requestId":"c-5","sessionId":"s-77e0","lastProcessedSeq":9}
```

The acknowledgment uses the normal reply envelope.

```json
{"requestId":"c-5","sessionId":"s-77e0","seq":10,"code":200}
```

The server first registers the subscription with the shared event queue, then streams all stored flight-change events for the user in database order. After the backlog, it sends live flight changes on the same stream and request ID. Every event is persisted before dispatch. Each active subscription for the same user receives its own copy and uses its own session sequence. Flight-change events identify the flight and its status. Delays use `DELAYED`. An event can include a new departure time or a cancellation reason.

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 11,
  "code": 200,
  "event": "FLIGHT_CHANGED",
  "flightId":"FL-3d9a02c7","status":"CANCELLED"
}
```

On successful session resume, the existing stream keeps its request ID. The client does not retry NOTIFICATION_SUB. A new session starts its own subscription and receives the full stored history.

## REGISTER and LOGIN

REGISTER creates an account from a guest session. LOGIN authenticates a guest session. These commands use the session created by CONNECT. The authenticated reply carries the same session ID.

```json
{
  "type": "REGISTER",
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 0,
  "username":"wire_traveler","password":"secretpw","email":"traveler@example.com"
}
```

```json
{
  "type": "LOGIN",
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 0,
  "username":"wire_traveler","password":"secretpw"
}
```

A successful reply to either request includes the account details.

```json
{
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "userId":"u-5684c31060f74af8","username":"wire_traveler","balance":100000000
}
```

## GET_BALANCE

Role: customer.

```json
{"type":"GET_BALANCE","requestId":"c-3","sessionId":"s-77e0","lastProcessedSeq":1}
```

```json
{"requestId":"c-3","sessionId":"s-77e0","seq":2,"code":200,"balance":66200000}
```

## Pagination

Collection commands accept an optional zero-based `offset` and a positive `limit` within the server's configured bounds. The defaults are offset 0 and the server's default page limit. Replies echo the applied `offset` and `limit`. Continue with the same filters and set the next offset to the current offset plus the number of items returned. An empty page ends the traversal. A page can contain fewer items than the limit when required by the frame size. Results use a stable sort order. Notification history streams on one subscription and uses no client pagination.

### GET_TRANSACTION_HISTORY

Role: customer. Transaction amounts reflect booking charges and refunds recorded in the ledger.

```json
{
  "type": "GET_TRANSACTION_HISTORY",
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 2,
  "offset": 0, "limit": 1
}
```

```json
{
  "requestId": "c-4",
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

Correlated errors use the usual reply envelope. `error` identifies the failure. Errors produced within a session are sequenced. CONNECT errors are connection-control replies. A malformed frame without a usable request ID is logged without a reply.

```json
{
  "requestId": "c-4",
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
| 401 | `E_SESSION_INVALID` | The session ID is missing, unknown, expired, or revoked. |
| 401 | `E_BAD_CREDENTIALS` | Authentication failed. |
| 403 | `E_ALREADY_LOGGED_IN` | A guest-only command was sent on an authenticated session. |
| 403 | `E_FORBIDDEN` | The current role cannot use the command. |
| 409 | `E_USERNAME_TAKEN` | The username is taken or reserved. |
| 500 | `E_RESPONSE_TOO_LARGE` | An individual result cannot fit in one reply frame. |
| 500 | `E_INTERNAL` | A server operation failed. |
| 503 | `E_BUSY` | All workers were busy. The handler did not start and the client may retry after a delay. |

Money values use integer VND. Timestamps use ISO 8601 with a UTC offset.
