# Server Architecture

The server accepts TCP connections and dispatches commands by request type. Business rules are defined in [flight_req.md](flight_req.md). Storage design is separate. This architecture describes the proposed connection and delivery model. [Protocol](protocol.md) and [commands](commands.md) still need to be aligned with it.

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

On NOTIFICATION_SUB: SSE listener reads backlog from the database.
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
- A handler requires a live session. Its Reader is disposed of when the handler finishes. The session builds the response envelope after the handler returns, using the request ID captured at dispatch. The session writer sends it independently of the command workers.
- The client uses the echoed request ID to match a reply to its command. Concurrent handlers can complete in a different order. Clients await a reply before issuing commands that depend on its result.
- Commands that can return large collections use pagination. A request can supply a page cursor and a page size within a server-defined limit. The handler uses a stable sort order and returns a continuation cursor when more results remain. Each complete serialized reply, including its envelope and cursor, must fit the maximum frame size used to reserve replay capacity. If an individual result cannot fit in a frame, return a bounded error. SSE backlog delivery continues to stream all stored events.
- Each session has a configured limit on outstanding commands. A client holds a slot from sending a command until it processes the reply. CONNECT and KEEPALIVE use no command slots. The limit bounds replay capacity for command replies, including busy replies.

## Outgoing sequence and replay

- The session writer assigns each command reply or SSE event a session-wide seq starting at 1. It assigns the sequence and appends the complete frame to the replay queue in one synchronized operation. The writer sends frames directly from the replay queue through the OS TCP send buffer. It continues partial writes on the same socket and waits for writability independently of command workers.
- Each request carries lastProcessedSeq, the highest consecutive server sequence the client has processed. A fresh CONNECT uses 0. The server applies this cumulative acknowledgment before attempting worker admission. The client sends a nondecreasing cursor for the life of the session. The server ignores stale acknowledgments on ordinary requests and rejects values above the highest sequence it has attempted to send. A resume cursor below the highest acknowledgment the server already accepted is invalid. The server rejects that CONNECT before replacing the current socket.
- A successful socket write leaves the frame in the replay queue. An acknowledgment removes frames only through the reported sequence.
- On reconnect, the client discards any incomplete frame from the failed socket. After CONNECT succeeds, the writer replays every retained response and SSE event above lastProcessedSeq in sequence order, then sends newer frames. Delivery is at least once while the session remains resumable and the client eventually reconnects or stays connected. A frame can be replayed if its acknowledgment was lost. The client filters duplicates by seq before dispatching replies or events. A fresh session has its own sequence. The client refreshes state or retries unanswered commands as appropriate, reusing the original purchase idempotency key for a purchase retry.
- The bounded replay queue retains unacknowledged frames for the lifetime of the session. Reserve replay capacity for each outstanding command reply, including busy replies, until the client acknowledges it. Size the reply budget for the per-session command limit and maximum reply frame size. SSE events use a separate capacity budget in the same ordered queue. Pause SSE intake when that budget fills and resume when acknowledgments free space. The reader continues applying piggybacked acknowledgments and KEEPALIVE while SSE intake is paused or all workers are busy.

## Notifications

- Notifications cover flight changes only. Every notification event is written to the database with the affected recipient userId. The database is the source of truth for live delivery and backlog. The dispatcher routes only committed events. When the flight update and its notification records use the same database, the server writes them in one transaction. A rollback leaves neither change visible, and the dispatcher can route the events only after the transaction commits.
- The server uses one shared event queue and dispatcher for live routing. For an authenticated NOTIFICATION_SUB, the SSE task registers through listen(userId) using the session's authenticated userId. The dispatcher routes each event to every active matching listener that can accept it. Each session assigns its own sequence number and retains its copy in its own replay queue. A listener that cannot accept the event catches up from the database independently, without delaying delivery to other sessions.
- On each new NOTIFICATION_SUB, the SSE task streams all flight-change events stored for that user in database event order before switching to live delivery. The replay capacity limit controls how many frames can be queued at once. The task waits for space and continues reading until it has streamed the full backlog. When delivery pauses for replay capacity, it checks the database backlog again before resuming live delivery. The dispatcher coordinates each switch so an event committed during the transition remains eligible for delivery.
- The subscription acknowledgment and event frames carry the subscription request ID. Each frame receives a session sequence number when it enters the session replay queue. Enqueuing a frame leaves the database event intact. Database retention is specified separately.
- The subscription task uses an interruptible blocking wait for live events and submits output to the session writer. It occupies no command worker and holds no session lock while waiting.
- During an SSE subscription, the client periodically sends KEEPALIVE carrying lastProcessedSeq, including while no commands are running. The session reader applies the acknowledgment immediately. Each valid KEEPALIVE renews the 15-minute session idle timeout. KEEPALIVE uses no command worker and produces no queued reply.
- A successful session resume retains any existing subscription and its request ID. The client does not retry NOTIFICATION_SUB. A new session opens its own subscription. Logout or expiry stops the subscription. Notification recipient identity is based on userId. Multiple sessions for the same user share one recipient and the same stored flight-change history. Each active subscription receives the live changes independently.
