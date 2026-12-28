# Server Architecture

The server accepts TCP connections and dispatches commands by request type. Business rules are defined in [flight_req.md](flight_req.md). Storage design is separate. The Java server implements the TCP transport described in [protocol.md](protocol.md) and dispatches the commands in [commands.md](commands.md).

The client and server Maven modules compile for Java 25. Build and run them with JDK 25 or newer.

## Runtime configuration

Copy [server.config.example.json](../server.config.example.json) to `server.config.json` beside `flight-server.jar` and [client.config.example.json](../client.config.example.json) to `client.config.json` beside `flight-client.jar`. The server file configures its listener, database, logging, initial admin account, and mail delivery. The client file configures the server host and port. The server resolves relative data paths from its JAR directory. When running loose classes, place the config at the classpath root containing the application's compiled classes.

An environment variable with the same name overrides a JSON setting. If a file or setting is absent, the application uses its default. The local config files are ignored by Git. To create the initial admin account, set `FLIGHT_ADMIN_PASSWORD` in the server config before startup, then sign in as `admin`.

## Server components

```text
                       +---------------------+
                       | Connection acceptor |
                       +----------+----------+
                                  |
                           CONNECT
                                  v
                       +---------------------+
                       | Session registry    |
                       +----------+----------+
                                  |
                                 owns
                                  v
        requests       +---------------------------------------+
Client --------------> | SESSION (one current TCP socket)      |
       <-------------- |                                       |
        replies and    | Socket reader        Socket writer    |
        SSE events     |      |                     ^          |
                       |      |                Replay queue    |
                       |      |                     ^          |
                       +------|---------------------|----------+
                              |                     |
                        parsed Reader        command results
                              v                     |
                            [Mux]                   |
                              |                     |
                              v                     |
                       [Worker admission]              |
                              |                     |
                              v                     |
                       [Fixed worker pool] ---------+

Flight change --> Database event store (events keyed by userId)
                              |
                   committed event available
                              v
                     Shared event dispatcher
                              |
                    all active listeners for userId
                              v
                         SSE listener --> Session replay queue

On NOTIFICATION_SUB: register with the shared queue, read DB backlog, then send live events.
```

The OS buffers TCP bytes for each connection. The mux dispatches directly to the shared worker pool when a worker is available. The session writer reads frames from the replay queue and is the sole writer to the current socket.

## Sessions and connections

- The first request on a new TCP socket is CONNECT. Without a sessionId, CONNECT creates a guest session. With a valid sessionId, it resumes that session using the client's lastProcessedSeq. An unknown or expired ID returns an error. An open socket alone creates no session. A client resumes only while it retains the session ID and its latest processed sequence. If it loses that cursor, it starts a fresh session.
- The connection layer handles CONNECT before dispatching session commands. The CONNECT result is a connection-control reply outside the replay sequence. On resume, it precedes replay. LOGIN authenticates the existing guest session and retains its session ID. A session represents at most one user.
- The session owns its reader, writer, replay queue, and current socket. During reconnect, it stops writes, retires the old socket, and completes the handoff before resuming the writer. Late callbacks from the old socket cannot affect the replacement.
- A socket error preserves the session, its active handlers, and queued frames. A clean close logs the user out and discards queued frames. The server treats orderly TCP EOF as a clean close and transport errors and I/O timeouts as socket failures.
- A session expires after 15 consecutive minutes without a session read, session write, or held session lock. Releasing a held lock starts a fresh idle interval. Logout and expiry stop new dispatch, signal running handlers to stop, and release connection resources. A completed business transaction remains committed when its session ends.

## Request handling

- The OS TCP receive buffer holds incoming bytes. The session reader assembles one bounded frame at a time and creates a Reader containing only the parsed command.
- The mux dispatches directly to an available worker in a fixed, configurable pool shared by sessions. It applies the acknowledgment before admission. If all workers are busy, the server returns a bounded busy reply with the request ID and the client can retry after a delay. A busy reply means the command handler never started. The reader remains available for KEEPALIVE and other acknowledgments.
- A handler requires a live session. Its Reader is disposed of when the handler finishes. The session builds the response envelope after the handler returns, using the `requestId` captured at dispatch. The session writer sends it independently of the command workers.
- The client uses the echoed `requestId` to match a reply to its command. Concurrent handlers can complete in a different order. Clients await a reply before issuing commands that depend on its result.
- Commands that can return large collections use pagination. A request can supply a zero-based offset and a limit within the server's configured bounds. The handler uses stable ordering and echoes the applied offset and limit in the reply. Each complete serialized reply must fit the maximum frame size used to reserve replay capacity. If an individual result cannot fit in a frame, return a bounded error. SSE backlog delivery continues to stream all stored events.
- Each session has a configured limit on outstanding commands. A client holds a slot from sending a command until it processes the reply. CONNECT and KEEPALIVE use no command slots. The limit bounds replay capacity for command replies, including busy replies.

## Outgoing sequence and replay

- The session writer assigns each command reply or SSE event a session-wide seq starting at 1. It assigns the sequence and appends the complete frame to the replay queue in one synchronized operation. The writer sends frames directly from the replay queue through the OS TCP send buffer. It continues partial writes on the same socket and waits for writability independently of command workers.
- Each request carries lastProcessedSeq, the highest consecutive server sequence the client has processed. A fresh CONNECT uses 0. The server applies this cumulative acknowledgment before attempting worker admission. The client sends a nondecreasing cursor for the life of the session. The server ignores stale acknowledgments on ordinary requests and rejects values above the highest sequence it has attempted to send. A resume cursor below the highest acknowledgment the server already accepted is invalid. The server rejects that CONNECT before replacing the current socket.
- A successful socket write leaves the frame in the replay queue. An acknowledgment removes frames only through the reported sequence.
- On reconnect, the client discards any incomplete frame from the failed socket. After CONNECT succeeds, the writer replays every retained response and SSE event above lastProcessedSeq in sequence order, then sends newer frames. Delivery is at least once while the session remains resumable and the client eventually reconnects or stays connected. A frame can be replayed if its acknowledgment was lost. The client filters duplicates by seq before dispatching replies or events. A fresh session has its own sequence. The client refreshes state or retries unanswered commands as appropriate, reusing the original purchase idempotency key for a purchase retry.
- The bounded replay queue retains unacknowledged frames for the lifetime of the session. Reserve replay capacity for each outstanding command reply, including busy replies, until the client acknowledges it. Size the reply budget for the per-session command limit and maximum reply frame size. SSE events use a separate capacity budget in the same ordered queue. Pause SSE intake when that budget fills and resume when acknowledgments free space. The reader continues applying piggybacked acknowledgments and KEEPALIVE while SSE intake is paused or all workers are busy.

## Notifications

Successful bookings queue one electronic ticket email per passenger for the booking contact. The ticket and its email job commit together. The SMTP worker wakes after commit and retries failed deliveries independently of checkout. A booking retry with the same idempotency key reuses the original ticket and delivery job.

Set `FLIGHT_SMTP_URL` and `FLIGHT_SMTP_FROM` in the server JSON config to enable delivery. Use an `smtps://host:port` relay or an `smtp://host:port` relay with STARTTLS. Set `FLIGHT_SMTP_USER` and `FLIGHT_SMTP_PASSWORD` if the relay requires authentication.

- Events carry a set of routing keys and a payload. The event queue looks up listeners by key. A session registers under its authenticated user ID and revokes its listener on logout or termination. A reconnect keeps the same session listener.
- A persistence listener saves new account notifications for their user IDs. Flight updates save their notifications in the same database transaction as the update. The dispatcher reads the committed notification log with one cursor and publishes each record under its recipient key. Matching sessions read their own indexed history and queue frames for delivery and replay. The server monitor's debug broadcast queues notifications directly on active sessions for testing.
- One authenticated NOTIFICATION_SUB opens one stream. The SSE task first registers with the shared event queue through listen(userId), using the session's authenticated userId. It then reads and streams all stored flight-change events for that user in database order. When the backlog is complete, the same task sends live events it receives from the shared queue's dispatcher.
- The dispatcher routes live events to all active matching subscriptions. Each session sequences its own frames in its existing replay queue. If a session reaches its replay capacity, it waits for room and can catch up from the database independently of other sessions.
- The subscription acknowledgment and event frames carry the subscription request ID. Each frame receives a session sequence number when it enters the session replay queue. Enqueuing a frame leaves the database event intact. Database retention is specified separately.
- The subscription task uses an interruptible blocking wait for live events and submits output to the session writer. It occupies no command worker and holds no session lock while waiting.
- During an SSE subscription, the client periodically sends KEEPALIVE carrying lastProcessedSeq, including while no commands are running. The session reader applies the acknowledgment immediately. Each valid KEEPALIVE renews the 15-minute session idle timeout. KEEPALIVE uses no command worker and produces no queued reply.
- A successful session resume retains any existing subscription and its request ID. The client does not retry NOTIFICATION_SUB. A new session opens its own subscription. Logout or expiry stops the subscription. Notification recipient identity is based on userId. Multiple sessions for the same user share one recipient and the same stored flight-change history. Each active subscription receives the live changes independently.

## Server monitoring

```text
TCP connections ----> Connection registry ----> Connections tab
      |
      +-------------> Per-connection log -----> Message log

Sessions -----------> Session registry -------> Sessions tab
      |
      +-------------> Replay queue -----------> Sequence inspection
```

The Swing monitor lists open and closed connections for the current server run. Select a connection to inspect its peer address, session, message counts, last sent sequence, acknowledgments, and full message history. Replayed sends are marked in the connection log. The JSONL file also records connection open and close events.

The Sessions tab shows active, detached, expired, and signed-out sessions. A selected session exposes its authenticated user, socket, activity, subscription, running commands, sequence counters, and retained frames. Inspection reads snapshots and does not acknowledge or remove frames.
