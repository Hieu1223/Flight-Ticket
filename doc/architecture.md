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
                       [Request queue]              |
                              |                     |
                              v                     |
                       [Fixed worker pool] ---------+

Per-user event queue --> SSE task --> Same session replay queue
```

The mux uses the request type to select a handler. The worker pool is shared across sessions. The session writer assigns sequence numbers when replies and SSE events enter its replay queue. It alone writes to the current socket.

## Sessions and connections

- The first request on a new TCP socket is CONNECT. Without a sessionId, CONNECT creates a guest session. With a valid sessionId, it resumes that session using the client's lastProcessedSeq. An unknown or expired ID returns an error. An open socket alone creates no session.
- The connection layer handles CONNECT before dispatching session commands. The CONNECT result is a connection-control reply outside the replay sequence. On resume, it precedes replay. LOGIN authenticates the existing guest session and retains its session ID. A session represents at most one user.
- The session owns its reader, writer, replay queue, and current socket. During reconnect, it stops writes, retires the old socket, and completes the handoff before resuming the writer. Late callbacks from the old socket cannot affect the replacement.
- A socket error preserves the session, its active handlers, and queued frames. A clean close logs the user out and discards queued frames. The server treats orderly TCP EOF as a clean close and transport errors and I/O timeouts as socket failures.
- A session expires after 15 consecutive minutes without a session read, session write, or held session lock. Releasing a held lock starts a fresh idle interval. Logout and expiry stop new dispatch, cancel queued work, signal running handlers to stop, and release connection resources. A completed business transaction remains committed when its session ends.

## Request handling

- The session's socket reader reads complete frames. For each command it creates a Reader containing only that parsed request. The mux sends it to the matching session handler through a bounded request queue and a fixed, configurable pool shared by sessions.
- A handler requires a live session. Its Reader is disposed of when the handler finishes. The session builds the response envelope after the handler returns, using the request ID captured at dispatch. The session writer sends it independently of the command workers.
- The client uses the echoed request ID to match a reply to its command. Concurrent handlers can complete in a different order. Clients await a reply before issuing commands that depend on its result.

## Outgoing sequence and replay

- The session writer assigns each command reply or SSE event a session-wide seq starting at 1. It assigns the sequence and appends the complete frame to the replay queue in one synchronized operation.
- Each request carries lastProcessedSeq, the highest consecutive server sequence the client has processed. A fresh CONNECT uses 0. The server applies this cumulative acknowledgment before admitting work to the request queue. It ignores older acknowledgments and rejects values above the highest sequence it has attempted to send.
- A successful socket write leaves the frame in the replay queue. An acknowledgment removes frames only through the reported sequence.
- On reconnect, the client discards any incomplete frame from the failed socket. After CONNECT succeeds, the writer replays every retained response and SSE event above lastProcessedSeq in sequence order, then sends newer frames. The client filters duplicates before dispatching replies or events.
- The replay queue retains unacknowledged frames for the lifetime of the session. If capacity is limited, reserve space for replies from admitted work and pause new command admission and SSE intake when space runs out. The reader continues applying piggybacked acknowledgments while command admission is paused.

## Notifications

- Each user has one queue named `<user_id>-event_queue`. An authenticated client starts an SSE-style stream with NOTIFICATION_SUB. Its acknowledgment and events carry the subscription request ID, and each gets its own session sequence number.
- The subscription task uses an interruptible blocking wait on the event queue and submits output to the session writer. It occupies no command worker and holds no session lock while waiting.
- During an SSE subscription, the client periodically sends KEEPALIVE carrying lastProcessedSeq, including while no commands are running. The session reader applies the acknowledgment immediately. KEEPALIVE uses no command worker and produces no queued reply.
- A successful session resume retains the subscription and its request ID. Logout or expiry stops the subscription. Event queue persistence is specified separately.
