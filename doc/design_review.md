# Flight Ticket design review

This review covers the current architecture, protocol, command, and domain documents. The planning document is empty. Each confirmed inconsistency includes a question to resolve it. The remaining questions cover decisions the current documents leave open.

## Confirmed inconsistencies

| Area | Evidence | Decision question |
|---|---|---|
| Booking completion | The command response shows a PENDING PNR with OPEN tickets and a reduced balance. The command introduction and domain rules tie ticket issuance to charge completion and confirmation. The architecture says seats and money are reserved in one transaction before the response. [Commands](commands.md#book_flight), [domain](flight_req.md#rules), [architecture](architecture.md#concurrency-model) | Is booking synchronous or asynchronous? At the first successful response, which of inventory, ledger charge, balance, PNR status, and tickets are committed and visible? |
| Streaming blocks the command loop | The architecture reads the next request after the handler finishes. The subscription runs until socket or session closure, yet the client subscribes before issuing commands on that same socket. [Request flow](architecture.md#request-flow), [client](architecture.md#client) | What owns the subscription after its ACK, and how does the connection continue reading commands and detect disconnects? |
| Event wire shape | Commands show events with code 200 and a data object. Protocol shows a top-level event field with no code. Architecture describes a payload with code omitted. The ACK omits data in protocol but includes data null in commands and architecture. [Commands](commands.md#notification_sub), [protocol](protocol.md#server-sent-event), [writer](architecture.md#responsewriter) | What are the exact schemas for ACK, event, and stream termination, and how does a client distinguish them? |
| Notification ownership | Protocol ties notifications to session disposal. Architecture persists unacked events per user and queue across sessions. The architecture also specifies both user-based and session-based uniqueness for active subscribers. [Protocol](protocol.md#server-sent-event), [sessions](architecture.md#sessions), [notifications](architecture.md#notifications) | Which state survives logout, and is subscriber exclusivity keyed by user or session? |
| Delivery guarantee | Architecture deletes or acknowledges events after writing to the socket while promising at-least-once delivery. A successful server write can precede a disconnect before client processing. [Notifications](architecture.md#notifications) | Is delivery measured at socket write, client receipt, or client processing? If clients acknowledge events, where is the event ID carried and how does replay work? |
| Session wire behavior | Commands treat guest as no session, protocol permits an omitted session ID, and architecture creates guest session objects. The writer echoes the request session ID, while login and registration must return a new one. [Commands](commands.md#register), [envelope](protocol.md#envelope), [writer](architecture.md#responsewriter), [sessions](architecture.md#sessions) | How is guest state identified, and which response field carries the rotated ID when it differs from the request? |
| Malformed requests and errors | Protocol says malformed commands need only server logging yet lists E_BAD_JSON. Error tables assign several names to the same numeric code, while the envelope defines no machine-readable discriminator. Protocol also omits the flight-domain errors in commands. [Protocol envelope](protocol.md#envelope), [protocol errors](protocol.md#errors), [command errors](commands.md#errors) | Which failures produce replies, what ID is used when parsing fails, and where is the symbolic error name encoded? Which table is authoritative? |
| Envelope and JSON examples | Commands make id optional and show explicit nulls. Protocol relies on id for correlation, omits fields in several examples, and uses trailing commas or comments in JSON samples. [Command envelope](commands.md), [protocol envelope](protocol.md#envelope), [balance](protocol.md#get_balance) | Which fields must be present, which accept null, and is a request ID mandatory for subscriptions or pipelining? Can all wire examples be made valid JSON? |
| Ledger identity and sample history | Protocol associates a transaction with bookingId and shows a 32,800,000 VND charge. Commands use locator and nullable ticketNumber and show 65,600,000 VND for the same transaction ID. [Protocol history](protocol.md#get_transaction_history), [command history](commands.md#get_transaction_history) | What is the public transaction schema? Do these examples describe one account history or independent scenarios? |
| Flight and PNR models | Domain puts legs and OUTBOUND/RETURN direction on Flight and sketches Booking with Flight[]. Commands omit legs from Flight, use OUTBOUND/INBOUND on itinerary groups, and expose a locator-based PNR. Storage mentions legs, bookingId and ticketId. [Domain](flight_req.md#entities), [command shapes](commands.md#shared-shapes), [storage](architecture.md#storage) | What is the canonical model, where does direction belong, and how do internal keys relate to public identifiers? |
| Connecting itineraries | A direction contains a segment array, and each booking pick carries direction. E_INVALID_ITINERARY rejects duplicate direction and refers to a requested route that BOOK_FLIGHT does not take. [Command shapes](commands.md#shared-shapes), [booking](commands.md#book_flight), [errors](commands.md#errors) | Are connections supported? If so, how are picks grouped and which route is checked? |
| Booked price and passenger history | The domain freezes the booking amount and describes passenger snapshots. CANCEL_TICKET removes the passenger and shows a reduced PNR amount while the ticket still references that passenger. CANCEL_PNR puts cancelled coupons in the PNR response even though coupons belong to tickets. [Domain](flight_req.md#relationships), [domain rules](flight_req.md#rules), [command shapes](commands.md#shared-shapes), [cancellation](commands.md#cancel_pnr) | Which values are immutable history, which represent current itinerary and net charges, and where can callers retrieve cancelled tickets, coupons, and their passenger snapshots? |
| Inventory updates | Booking decrements seatCount as available inventory. UPDATE_FLIGHT rejects a seatCount below the number already booked, which reads like a capacity constraint. [Domain rules](flight_req.md#rules), [update](commands.md#update_flight) | Does the admin set total capacity or remaining availability, and how is the other value derived? |
| Cross-resource writes | Architecture calls booking the only cross-resource write but also mentions refund locking. All three cancellation commands can touch multiple stores, and flight cancellation can touch many users. [Architecture concurrency](architecture.md#concurrency-model), [storage](architecture.md#storage), [flight cancellation](commands.md#cancel_flight) | What transaction boundaries and lock order apply to every write path, including commands that affect several flights or users? |
| Airport listing | Domain calls for a filtered airport list. LIST_AIRPORTS takes null and returns the full catalogue. [Domain flow](flight_req.md#flow), [airport command](commands.md#list_airports) | Is filtering performed by the client or the server, and does the catalogue require pagination? |

## Open design questions

### Scope, roles, and identity

- Which features and user journeys must ship first? What scenarios define acceptance for guest search, purchase, boarding, cancellation, and recovery?
- Which document owns each schema or rule, and how will duplicate examples stay consistent with it?
- Are airport and flight reads public for authenticated customers and admins? Are REGISTER and LOGIN the only commands restricted to unauthenticated guests?
- How is an admin provisioned, what username is reserved, and which actions require audit records?
- Can a user have multiple active connections or sessions? Is a session ID socket-bound, and what happens when another socket presents it?
- What triggers expiry, rotation, revocation, idle timeout, and cleanup? Can a request already in flight finish after logout or rotation?
- What username, email, and password limits and normalization rules apply? Is email unique or verified? What authentication rate limits and credential storage rules apply?
- How is the welcome balance configured and recorded? Are top-ups, external payments, or account recovery in scope?
- What protects credentials, session IDs, and passenger data in transit, at rest, and in diagnostic logs? How are reconnect credentials stored by the client?
- Which passenger documents are supported, who can view them, and what are the masking, retention, and deletion rules?

### Transport, client, and notifications

- Does the 16,384-byte limit apply to requests, responses, and events, and does it include the newline? How are oversized frames, partial reads, invalid UTF-8, CRLF, and partial writes handled?
- How do list responses fit the frame limit? What pagination, stable sort keys, and maximum page sizes apply to airports, flights, PNRs, tickets, and history?
- Can pipelined handlers run concurrently? Are replies ordered, and what happens when requests duplicate an ID while a response or stream is outstanding?
- How are read timeouts, backpressure, slow clients, keepalive, and per-connection resource limits handled? Does an idle stream use heartbeats?
- What is the protocol versioning policy for new fields, event kinds, command names, and error codes? Are unknown fields rejected by default?
- Which commands are safe to retry, and how does the client recover a committed result after disconnect or response loss? What key and scope prevent duplicate charges, refunds, and flight creation?
- Can a client unsubscribe or replace a subscription without closing the connection? What error is returned for an unknown queue or an occupied subscription?
- Can events arrive before their related command response? What ordering guarantee holds across backlog and live events, and how does a subscriber avoid missing events at the transition?
- Are events committed with the underlying business change? What are the queue retention, backlog limits, replay, deduplication, and subscriber cleanup rules?
- What information must each event carry so the client can identify affected PNRs, tickets, segments, ledger entries, and current statuses without guessing?

### Flight catalogue, search, and inventory

- What uniquely identifies a scheduled service? Can administrators create the same flight number and departure more than once?
- Are flight legs supported? If so, how do legs, aircraft, class capacity, stops, and boardable segments relate? What does GET_FLIGHT return?
- Which airport codes and time zones are canonical? How are airport-local dates, time-window endpoints, overnight travel, and time zone normalization handled?
- Which default passenger count, class behavior, search window, and sorting apply? With a class filter, does each returned flight include all classes or only matching classes?
- Is search direct-only or can it build connections? Is a BOARDING flight visible and purchasable all the way to departure, or is there a sales cutoff?
- Does search return an indicative price or a guaranteed quote? What happens if the price, schedule, class availability, or status changes before booking?
- Which fields can admins patch? Does a classes patch merge or replace entries? Can admins add or remove classes with existing bookings?
- What are the allowed flight state transitions and who performs them? Can UPDATE_FLIGHT set CANCELLED directly or bypass flight cancellation side effects?
- What does rescheduling do to existing reservations and boarding validation when the original ticket snapshots remain fixed?
- What inventory invariants apply to capacity changes, per-class allocations, restores after cancellation, and concurrent updates?

### Booking, payment, and tickets

- Are one-way, return, multi-city, open-jaw, and mixed-class itineraries supported? What validates continuity, minimum connection times, chronology, duplicate flights, and direction order?
- What minimum and maximum passenger and segment counts apply? How are duplicate passengers, infants, different document types, and invalid birth dates handled?
- If PENDING is observable, how are its inventory holds, expiry, settlement failures, cancellation, and restart recovery handled? Which external operation, if any, settles the charge?
- Where are frozen prices stored per coupon or segment? How are taxes, fees, discounts, rounding, and partial refunds represented if they are in scope?
- What are the numerical bounds for price, balance, totals, and aggregated refunds? What ensures overflow cannot produce an invalid charge or balance?
- Which ledger statuses are valid, how are refunds linked to the original debit, and does history return a consistent balance and transaction snapshot?
- How are PNR locators and ticket numbers generated, collision-checked, and exposed? Are they case-sensitive or ever reused?
- Who checks a ticket at boarding, through which command or interface, and which role is authorized to mark a coupon USED?
- Does itinerary order apply per passenger ticket? Can cancelled coupons be skipped, and how are no-shows, duplicate scans, and scans for the wrong scheduled flight handled?
- What states represent partial use, partial cancellation, failed payment, and completed travel? What should GET_PNR, LIST_PNRS, and LIST_TICKETS return for each state?

### Cancellations and refunds

- What does the PNR refund policy allow, including time cutoffs, fees, and refunds against partially used itineraries? Does a ticket-level refund use the same policy?
- Can CANCEL_TICKET cancel future OPEN coupons after earlier coupons were USED? What becomes of the ticket and passenger history, and what state applies when no OPEN coupons remain?
- What does a repeated cancellation return? What prevents a ticket cancellation, whole-PNR cancellation, and flight cancellation from refunding the same coupon or restoring the same seat twice?
- Can a flight be cancelled during boarding, after departure, or after any coupon is USED? Which coupon states are eligible for an admin refund?
- If a flight cancellation leaves a disconnected itinerary, what happens to the remaining segments, seats, and refund or rebooking options?
- When a flight affects many PNRs, is cancellation atomic across all affected records or processed as a resumable job? What do the response counters count, and when are they final?
- Is the cancellation reason retained, shown to customers, or included in events? What should a customer see when an affected refund fails or is still pending?

### Concurrency, persistence, and operations

- Who owns parsed request buffers, sessions, and response writers during coroutine suspension? How are retired sessions and outstanding handlers kept safe?
- Is the server single-threaded or multi-threaded? Where do blocking SQLite and mutex operations run, and can a session, socket, or database lock be held through a suspension?
- What deterministic order applies to locking multiple flights and users? How do booking, updates, boarding, and refunds avoid races near a status transition?
- Which database constraints enforce nonnegative inventory and balance, unique locators and tickets, referential integrity, and one refund per eligible coupon?
- Which records are separate tables versus embedded snapshots, including itinerary groups, segments, coupons, and notifications? What indexing and migrations are required?
- Is the server limited to one process per database file? If multiple instances are supported, how are session state, queue ownership, and inventory synchronized across instances?
- How are database contention, crashes between commit and reply, and interrupted notifications recovered? What does E_INTERNAL mean when the business transaction may already have committed?
- What throughput, connection count, response latency, backlog size, and data growth targets should the implementation support?
- How are the database and catalogue initialized, backed up, restored, and migrated? Which operational logs and metrics identify failed booking, refund, or delivery flows?
