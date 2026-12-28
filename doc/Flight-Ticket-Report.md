# Online Air Ticket Booking System

**Project report**  
Hanoi University of Science and Technology  
Nguyễn Ngọc Minh Hiếu (20235933) and Phạm Thanh Phong (20235987)

[1. Overview](#1-overview) · [2. Protocol](#2-protocol) · [Server implementation](#server-implementation) · [Command reference](#command-reference)

A passenger loses the connection immediately after submitting a booking. Did the server charge the account? The answer depends on when the connection failed. The system keeps a short-lived record of undelivered replies and a persistent record of completed purchases. Together they let the client recover the outcome without buying a second ticket.

## Project summary

The desktop client lets travelers compare flights, purchase tickets from an account balance and manage individual tickets. Administrators publish schedules and fares. The server makes the final decision on availability and price when it processes a purchase.

### Report structure

| Section | Scope |
|---|---|
| 01   Overview | User roles, use cases, conceptual data model and architecture. |
| 02   Protocol | Message framing, request and event handlers, server processing, recovery, booking and the Java implementation. |
| 02   Command reference | Twenty-two application commands, with formatted request and response examples grouped by function. |

### Three identifiers solve different problems

A request ID connects one reply to a waiting client operation. A sequence number tracks the order in which the client processes server messages. An idempotency key identifies a business operation, even when a retry uses a new request ID.

### Evidence and scope

The examples come from a local Java server run with test accounts. The recovery sections describe behavior found in the source code. The test run did not simulate a lost connection, a process crash or external email delivery.

*Source: Flight-Ticket-Report.pptx, slides 1–40. Local server exchange log, 26 December 2026. Java sources under src/server and src/client.*

# 1. Overview

## Travelers and administrators

A guest can search the catalog before creating an account. Signing in associates the active session with a user, which gives the server an identity for purchases, refunds and stored notifications.

```mermaid
flowchart LR
    G[Guest] --> A([Search flights and compare fares])
    G --> B([Register or sign in])
    T[Traveler] --> A
    T --> C([Book a flight])
    C --> D([Debit account and issue tickets])
    D --> E[Ticket email service]
    T --> F([View bookings and manage tickets])
    T --> H([Check balance and notifications])
    M[Administrator] --> I([Publish or change schedules])
    M --> J([Cancel a flight])
    J --> K([Refund eligible coupons])
```

*Figure 1. Travelers manage their own trips. Administrators manage the schedule. The email service delivers issued tickets.*

| Actor | Main actions | Boundary |
|---|---|---|
| Guest | List airports, compare fares and inspect flight details. | Buying a ticket requires an authenticated account. |
| Traveler | Reserve a trip, view bookings, exchange or cancel tickets and review the balance. | The server checks ownership before returning booking or ticket data. |
| Administrator | Create flights, update their schedule and fares, and cancel a service. | The administrative commands require the admin flag. |

### One cancellation can affect several people

A traveler cancels one ticket by number. An administrator cancels a scheduled service by flight ID. The server then checks every affected booking and refunds eligible coupons, including coupons belonging to different travelers.

*Source: CommandMux.java, dispatch and authenticated. Bookings.java, cancel and cancelFlight.*

## The flight ticketing model

A booking groups passengers and an ordered itinerary. The server issues one ticket per passenger. Each ticket contains one coupon for each booked segment. A coupon records the passenger’s entitlement to travel on that segment.

![Conceptual flight ticketing ERD](flight-ticketing.png)

*Figure 2. Conceptual ERD. The relationship counts show how many instances can participate. The diagram covers ticketing entities only.*

### A leg and a booked segment can differ

A leg connects consecutive airports on one flight. A segment can span several legs. On a flight from A to C via B, a passenger can travel from A to C on one coupon if the carrier offers the through fare. That passenger occupies a seat on both legs.

### Example with two passengers

A booking for two people with an outbound and a return segment produces two tickets and four coupons. Cancelling one ticket releases that passenger’s eligible seats. The second passenger can keep the original itinerary.

*Source: Catalog.java, validate and resolve. Bookings.java, purchase, addOns and release. Conceptual diagram in doc/flight-ticketing.drawio.*

## Proposed architecture

The Swing client communicates with a Java server over a persistent TCP connection. The client owns the interaction with the traveler. The server owns the catalog, account balances, seat allocations and booking decisions.

```mermaid
flowchart LR
    UI[Swing client] <-->|TCP / JSON lines| C[Connection]
    subgraph Server
      C --> M[CommandMux]
      M --> A[Accounts]
      M --> F[Catalog]
      M --> B[Bookings]
      A --> DB[(SQLite)]
      F --> DB
      B --> DB
      DB --> N[EventDispatcher]
      N --> S[Session]
      S --> C
      DB --> T[TicketDelivery]
    end
    T -->|SMTP| E[Email relay]
```

*Figure 3. The Java server coordinates the desktop client, SQLite storage and optional ticket delivery by email.*

### Where a purchase takes effect

The client sends flight and leg selections, passenger details and contact information. The server looks up the current fare and calculates the price. It saves the ticket, allocation, account debit and reusable purchase result together.

### Where the data lives

SQLite stores the application state as a JSON document in a single row. The conceptual ERD describes business relationships. The database does not implement a separate SQL table for each entity. Active sockets, sequence counters and replay buffers stay in memory.

### External delivery

TicketDelivery processes queued email work separately. A confirmed booking records a successful purchase even if the email relay has yet to deliver the ticket.

*Source: Server.java, Database.java, Bookings.java and TicketDelivery.java.*

# 2. Protocol

## Messages on the TCP connection

TCP can deliver part of a message in one read or combine several messages in a single read. The sender writes one compact UTF-8 JSON object followed by a line feed. The receiver reads through that delimiter before parsing the object. The maximum frame size is 16,384 bytes, including the delimiter.

### Why the project uses JSON lines

Each message has an explicit boundary, field names remain visible in logs, and either endpoint can validate an object independently. A newline inside a JSON string must be escaped. The indentation below is for reading. Sending that indentation as separate physical lines would break framing.

### Request and response structure

**Shared request shape**

```text
{
  "handler": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "requestId": string
}
```

**Shared application reply shape**

```text
{
  "handler": "RESPONSE",
  "sessionId": string,
  "seq": integer,
  "requestId": string,
  "code": integer,
  "error?": string,
  "field?": string
}
```

The operation contributes its own fields at the same level as this envelope. For example, a balance query needs no additional request fields. Its success reply adds `balance`.

**Example exchange**

**Request**

```json
{
  "handler": "GET_BALANCE",
  "requestId": "c-14",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 12
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-14",
  "sessionId": "s-77e0",
  "seq": 13,
  "code": 200,
  "balance": 100000000
}
```

The request acknowledges messages through sequence 12. The reply belongs to c-14 and occupies position 13 in the session stream. The next acknowledgment can advance to 13 after the client processes it.

### Mapping the slides to the implementation

| Slide notation | Java wire behavior |
|---|---|
| lastProcessReq | The client sends lastProcessedSeq. It identifies the highest processed server sequence, including events. |
| handler and seq | The common response diagram emphasizes dispatch and ordering. Application replies also carry sessionId, requestId and a numeric code. |
| error | Failures include a symbolic error and may name a field. The server normally omits error on success. |

*Source: Wire.java, frame and read. Connection.java, dispatch. Session.java, outgoing message construction.*

## Two ways to deliver a message

### Request and response

The client records a pending request under a unique requestId before transmitting it. The server chooses an operation from handler. A RESPONSE carries the same request ID, so the client can match the result even when workers complete operations in a different order.

**Request**

```json
{
  "handler": "GET_BALANCE",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 7
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "seq": 8,
  "code": 401,
  "error": "E_NOT_AUTHENTICATED"
}
```

Here the session exists but no traveler has signed in. The client can ask for authentication. Retrying the same balance request while still signed out produces the same problem.

### Server-sent event

**Event shape**

```text
{
  "handler": "NOTIFICATION",
  "sessionId": string,
  "seq": integer,
  "code": integer,
  "event": string,
  "title": string,
  "message": string,
  "createdAt?": timestamp,
  "flightId?": string,
  "status?": string,
  "departTime?": timestamp,
  "reason?": string
}
```

The server queues the authentication reply before delivering notifications. A notification can arrive without a pending request. The client selects the event handler by event and updates the relevant view.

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

The event has no `requestId`. It shares sequence numbering with replies. Stored notification history belongs to the account, while a sequence number belongs to one active session. The example above comes from the protocol specification.

*Source: doc/protocol.md, Server notifications. Session.java, authenticate and hookNotifications. Client Connection.java.*

## Server message processing

```mermaid
flowchart TB
    subgraph Receive[Receiving a request]
      direction TB
      R[Read through LF] --> P[Decode UTF-8 and parse JSON]
      P --> V[Check session and acknowledgment]
      V --> W[Admit work to the worker pool]
      W --> H[Check access and run the handler]
    end
    subgraph Send[Sending a message]
      direction TB
      O[Reply or notification] --> Q[Assign handler and sequence]
      Q --> J[Encode JSON and append LF]
      J --> A[Queue the outgoing frame]
      A --> X[Write bytes to the socket]
    end
    H --> O
```

*Figure 4. The reader admits incoming work. The writer sends replies and events in session sequence order.*

### Receiving a request

The server accepts a socket and waits up to 15 seconds for the initial handshake. Once the server binds the connection to a session, the reader checks the request ID, handler and acknowledgment. It advances the session’s acknowledgment before admitting application work.

A worker routes the request through CommandMux. Public search operations can run for a guest. Other operations require a signed-in user. The server checks the administrator flag before dispatching schedule changes.

### Sending a result

Session adds the reply or notification metadata and assigns the next sequence. It encodes the frame and keeps it until the client acknowledges it. A dedicated writer reads queued frames in order, so multiple workers never interleave their bytes on the same socket.

The reply can arrive after a later request finishes. The client therefore uses requestId for matching and seq for ordered processing.

*Source: Server.java, serve. Connection.java, run, dispatch, submit and write. Session.java, admit and outgoing.*

## Normal request and response

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server
    C->>S: LOGIN (A, lastProcessedSeq 0)
    S-->>C: RESPONSE (A, seq 1)
    C->>S: GET_BALANCE (B, lastProcessedSeq 1)
    S-->>C: RESPONSE (B, seq 2)
    S-->>C: NOTIFICATION (FLIGHT_CHANGED, seq 3)
    C->>S: GET_FLIGHT (C, lastProcessedSeq 3)
    S-->>C: RESPONSE (C, seq 4)
```

*Figure 5. A notification can arrive between a balance reply and the next client request.*

### A session with an intervening event

| Step | Exchange | Effect |
|---|---|---|
| 1 | LOGIN, request A | The server authenticates the account and queues reply 1. |
| 2 | GET_BALANCE, request B | The client acknowledges 1. The server answers B with sequence 2. |
| 3 | Flight change, sequence 3 | The event goes to the notification handler. It does not complete a pending request. |
| 4 | GET_FLIGHT, request C | After processing both messages, the client acknowledges 3. The server answers C with sequence 4. |

### Why the acknowledgment matters

The server can discard the acknowledged prefix of its replay queue. A client that receives bytes but has not applied the event should keep its previous acknowledgment. Advancing too early would tell the server that the event can be discarded.

*Source: Session.java, advance and acknowledge. Client Connection.java, message handling and transmit.*

## Recovery after a socket interruption

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server
    C->>S: GET_BALANCE (A, lastProcessedSeq 7)
    S--xC: Frame 8 interrupted
    C->>S: Resume on a new socket (session S, lastProcessedSeq 7)
    S-->>C: Session accepted
    S-->>C: Replayed RESPONSE (A, seq 8)
    C->>S: Next request (lastProcessedSeq 8)
```

*Figure 6. When the last processed sequence is 7, a successful resume allows the server to replay frame 8.*

### Recovery begins with the last processed frame

The client opens another socket and presents its existing session ID and lastProcessedSeq. The server looks up the active session. The acknowledgment must fall between the highest previously acknowledged sequence and the highest sequence the writer attempted to send.

The server first returns an unsequenced handshake reply. It then sends retained frames above the acknowledgment. A reply recovered in this way can complete the original pending request without running the operation again.

### When the session cannot resume

A clean client EOF ends the session. The server also expires sessions after 15 minutes of inactivity. A missing session produces E_SESSION_INVALID. A sequence outside the retained range produces E_INVALID_RESUME. A restart discards in-memory sessions, so the client must establish a fresh session and sign in again.

The Java client considers reads, searches and requests with an idempotency key eligible for retry. Automatically repeating an unkeyed schedule change could apply it twice.

*Source: SessionRegistry.java, connect. Session.java, attach, detach and idle. Client Connection.java, retryable.*

## A booking with a lost confirmation

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Server
    participant DB as SQLite
    C->>S: RESERVE_BOOKING (request A, key K)
    S->>DB: Save booking, tickets, debit and outcome K
    DB-->>S: Saved
    S--xC: Confirmation lost
    C->>S: Resume session and check replay
    alt Reply recovered
        S-->>C: Original confirmation for A
    else Outcome still unknown
        C->>S: RESERVE_BOOKING (request B, same key K and input)
        S->>DB: Look up saved outcome
        DB-->>S: Original booking ID and amount
        S-->>C: Confirmation for B without a second debit
    end
```

*Figure 7. The client first checks for a replayed reply. If it must retry, the new request retains the original purchase key.*

### One purchase across several attempts

A traveler submits a reservation with key K. The server validates and saves the booking, but the connection fails before the client sees the reply. A socket error alone cannot tell the traveler whether the debit happened.

The server indexes a saved result by user, operation and idempotency key. It compares the submitted booking with the recorded input. The lookup runs inside the same synchronized database transaction as the purchase.

| Stored state | Result of a retry |
|---|---|
| No previous outcome | The server evaluates availability and funds and attempts the purchase. |
| Same key and booking | The server returns the original outcome. It does not sell another seat or make another debit. |
| Same key, changed booking | The server rejects the request with E_IDEMPOTENCY_CONFLICT. A different purchase needs its own key. |

*Source: Bookings.java, reserve, operation, prior and remember. Database.java, transact.*

## Server implementation

### Threads, sessions and storage

```mermaid
flowchart LR
    L[ServerSocket] --> R[Socket reader]
    R --> W[Shared worker pool]
    W --> M[CommandMux]
    M --> D[Domain services]
    D --> DB[(SQLite store)]
    D --> S[Session]
    DB --> E[Event dispatcher]
    E --> S
    S --> Q[Replay queue]
    Q --> O[Socket writer]
```

*Figure 8. Incoming commands share a worker pool. Sessions own delivery state. Domain services use the same SQLite store.*

| Resource | Default or limit | What happens at the boundary |
|---|---|---|
| Worker pool | 8 workers | A direct handoff with no available worker returns 503 E_BUSY. |
| Active sessions | 512 | The registry rejects an additional new session while full. |
| Command window | 16 per session | Running commands and unacknowledged replies consume the window. Failed admission stops the connection loop. |
| Event queue | 32 per session | Unacknowledged notifications occupy a separate allowance. |
| Idle interval | 15 minutes | An expired session cannot resume. |

### How the server commits changes

Database.transact copies the current state under a lock. The operation updates the copy. If the state changes, SQLite saves it before the server replaces its in-memory version. A failed validation leaves the original state intact. Copying and saving a growing document makes write throughput a limitation of this design.

*Source: Server.java, SessionRegistry.java, Session.java and Database.java. SQLite uses WAL and synchronous FULL.*

## Inventory, fares and refunds

### Availability across several legs

The catalog indexes sold seats by flight, cabin and leg position. A fare covers a selected origin, destination and cabin. For each covered leg, the server subtracts the number sold from the fare’s seat count. The smallest result limits the entire segment.

| Illustrative economy fare | Seat count | Sold | Remaining |
|---|---|---|---|
| Leg 1, A to B | 120 | 116 | 4 |
| Leg 2, B to C | 120 | 119 | 1 |
| Through segment, A to C | 120 | Varies by leg | 1 |

Two passengers cannot book this through segment together. The second leg has only one place left. The server also counts allocations planned earlier in the same purchase before updating the shared inventory.

### Calculating the amount due

The server sums the selected fare for every passenger and segment. Each optional bag or service adds its catalog unit price multiplied by the chosen quantity. An add-on must identify a selected flight and its exact leg range. The client cannot set the amount charged.

### Releasing seats and reversing charges

Each ticket retains the inventory keys and amount allocated to each coupon. A cancellation releases each open coupon and restores its recorded amount. Once the departure time passes, the server treats an open coupon as expired. The segment becomes cancelled when every traveler’s coupon for it is cancelled.

An exchange requires every original coupon to be open. In one working copy, the server releases the old seats, credits the refund and attempts a new purchase. If the replacement fails, the server discards that copy, preserving the original ticket.

*Source: Catalog.java, resolve. Bookings.java, purchase, extras, status, refresh, release and change.*

## Command reference

The application exposes 22 commands in six groups. The transport handshake and acknowledgments are handled separately. The examples below use the Java wire names and include the shared envelope so that the complete message is visible.

| Area | Commands |
|---|---|
| Account access | [REGISTER](#register), [LOGIN](#login), [LOGOUT](#logout) |
| Flight catalog | [LIST_AIRPORTS](#list_airports), [LIST_AIRLINES](#list_airlines), [SEARCH_FLIGHTS](#search_flights), [GET_FLIGHT_STATS](#get_flight_stats), [GET_FLIGHT](#get_flight) |
| Bookings | [RESERVE_BOOKING](#reserve_booking), [GET_BOOKING](#get_booking), [LIST_BOOKINGS](#list_bookings) |
| Tickets | [LIST_TICKETS](#list_tickets), [CHANGE_TICKET](#change_ticket), [CANCEL_TICKET](#cancel_ticket) |
| Balance and history | [GET_BALANCE](#get_balance), [GET_TRANSACTION_HISTORY](#get_transaction_history), [GET_NOTIFICATION_HISTORY](#get_notification_history) |
| Flight administration | [LIST_FLIGHTS](#list_flights), [GET_FLIGHT_IMPACT](#get_flight_impact), [CREATE_FLIGHT](#create_flight), [UPDATE_FLIGHT](#update_flight), [CANCEL_FLIGHT](#cancel_flight) |

[Part 1. Object shapes](#part-1-object-shapes) · [Part 2. Message shapes and examples](#part-2-message-shapes-and-examples)

### Part 1. Object shapes

The shape notation separates the data inside a message from the message itself. For example, each item in `"flights": [<Flight>, ...]` follows the [Flight](#flight) definition. A search can return an empty array. A trailing `?` on a field name marks an optional field. Angle brackets, question marks and ellipses appear only in the shape notation. Concrete examples are valid JSON.

A date uses YYYY-MM-DD. A timestamp includes an offset or Z. Prices, balances and transaction amounts are integer VND in these examples. Ticket numbers are strings, even when every character is a digit.

#### Airport

Airports are stored dynamically in SQLite (`state.airports`) and seeded on initial schedule population when empty.

```text
{
  "iataCode": string,
  "name": string,
  "city": string,
  "country": string
}
```

#### FlightFilter

Origin and destination are distinct airport codes. The date matches the first departure at the origin.

```text
{
  "origin": string,
  "destination": string,
  "departDate?": date,
  "airline?": string
}
```

#### Cabin

For a search result, seatCount is the number available across the whole selected route.

```text
{
  "classType": string,
  "seatCount": integer,
  "price": integer
}
```

#### Flight

The search summary represents one scheduled service. A flight number can recur on different dates. The server uses flightId to identify one departure.

```text
{
  "flightId": string,
  "flightNumber": string,
  "airline": string,
  "origin": string,
  "destination": string,
  "departTime": timestamp,
  "arriveTime": timestamp,
  "classes": [<Cabin>, ...]
}
```

#### Leg

Positions start at 1. Consecutive legs must meet at the same airport and depart after the preceding arrival.

```text
{
  "position": integer,
  "origin": string,
  "destination": string,
  "departTime": timestamp,
  "arriveTime": timestamp
}
```

#### SegmentFare

A configured fare can cover one or several legs. Its seatCount sets capacity for this route and cabin.

```text
{
  "origin": string,
  "destination": string,
  "classType": string,
  "seatCount": integer,
  "price": integer
}
```

#### BaggageOption

```text
{
  "weightKg": integer,
  "price": integer
}
```

#### ServiceOption

```text
{
  "code": string,
  "name": string,
  "price": integer
}
```

#### FlightDetail

GET_FLIGHT adds the itinerary and available extras. The create and update replies omit airlineNote.

```text
{
  "flightId": string,
  "flightNumber": string,
  "airline": string,
  "origin": string,
  "destination": string,
  "departTime": timestamp,
  "arriveTime": timestamp,
  "classes": [<Cabin>, ...],
  "operatingDate": date,
  "status": string,
  "legs": [<Leg>, ...],
  "baggageOptions": [<BaggageOption>, ...],
  "extraServiceOptions": [<ServiceOption>, ...],
  "airlineNote?": string|null
}
```

#### AdminFlight

Administrators also receive the configured fares used for editing.

```text
{
  "flightId": string,
  "flightNumber": string,
  "airline": string,
  "origin": string,
  "destination": string,
  "departTime": timestamp,
  "arriveTime": timestamp,
  "classes": [<Cabin>, ...],
  "operatingDate": date,
  "status": string,
  "legs": [<Leg>, ...],
  "baggageOptions": [<BaggageOption>, ...],
  "extraServiceOptions": [<ServiceOption>, ...],
  "airlineNote?": string|null,
  "segmentFares": [<SegmentFare>, ...]
}
```

#### ScheduleEntry

The schedule listing includes service status and omits cabin prices.

```text
{
  "flightId": string,
  "flightNumber": string,
  "airline": string,
  "origin": string,
  "destination": string,
  "departTime": timestamp,
  "arriveTime": timestamp,
  "operatingDate": date,
  "status": string
}
```

#### Statistic

Fare results identify the cabin. DURATION uses minutes and STOPS counts intermediate stops.

```text
{
  "metric": string,
  "value": number,
  "classType?": string
}
```

#### FlightSelection

The first and last leg positions are inclusive. Selecting positions 1 through 2 consumes one seat on each leg for each traveler.

```text
{
  "flightId": string,
  "startLeg": integer,
  "endLeg": integer,
  "classType": string,
  "airline?": string
}
```

#### BaggageItem

The client selects weight and quantity. The server adds the catalog unit price to the stored purchase.

```text
{
  "weightKg": integer,
  "quantity": integer,
  "unitPrice?": integer
}
```

#### ServiceItem

```text
{
  "code": string,
  "quantity": integer,
  "unitPrice?": integer
}
```

#### AddOn

Each group belongs to one passenger and one matching segment. Quantities range from 1 to 6 per item.

```text
{
  "flightId": string,
  "startLeg": integer,
  "endLeg": integer,
  "baggage?": [<BaggageItem>, ...],
  "extraServices?": [<ServiceItem>, ...]
}
```

#### Passenger

The booking stores add-ons with the passenger. The passenger snapshot inside a ticket contains identity fields only.

```text
{
  "fullName": string,
  "birthDate": date,
  "idNumber": string,
  "addOns?": [<AddOn>, ...]
}
```

#### Contact

```text
{
  "email": string,
  "phone": string
}
```

#### BookingDraft

The client submits one to six selections and one to six passengers. The server determines the payable amount.

```text
{
  "flights": [<FlightSelection>, ...],
  "passengers": [<Passenger>, ...],
  "contact": <Contact>
}
```

#### ExchangeDraft

An exchange applies to one ticket. The server takes the passenger and contact from the original reservation.

```text
{
  "flights": [<FlightSelection>, ...],
  "addOns?": [<AddOn>, ...]
}
```

#### BookedSegment

The server records the trip as sold, including its price and cabin. A subsequent fare change does not recalculate the original charge.

```text
{
  "flightId": string,
  "flightNumber": string,
  "airline": string,
  "origin": string,
  "destination": string,
  "departTime": timestamp,
  "arriveTime": timestamp,
  "classType": string,
  "unitPrice": integer,
  "status": string
}
```

#### Booking

```text
{
  "bookingId": string,
  "userId": string,
  "passengers": [<Passenger>, ...],
  "contact": <Contact>,
  "flights": [<BookedSegment>, ...],
  "status": string,
  "total": integer,
  "createdAt": timestamp
}
```

#### BookingSummary

```text
{
  "bookingId": string,
  "type": string,
  "status": string,
  "passengerCount": integer,
  "createdAt": timestamp,
  "origin": string,
  "destination": string
}
```

#### CouponFlight

GET_BOOKING uses flightId. LIST_TICKETS substitutes the published flightNumber for that ID.

```text
{
  "flightId?": string,
  "flightNumber?": string,
  "origin": string,
  "destination": string,
  "classType": string,
  "airline": string
}
```

#### Coupon

Sequence 1 refers to the first segment of the booking. This position has no relation to the server message seq.

```text
{
  "sequence": integer,
  "status": string,
  "flight": <CouponFlight>
}
```

#### Ticket

```text
{
  "ticketNumber": string,
  "bookingId": string,
  "issuedAt": timestamp,
  "passenger": <Passenger>,
  "coupons": [<Coupon>, ...]
}
```

#### PaymentResult

The purchase and refund replies return a compact result. Transaction history carries the ledger identifiers.

```text
{
  "amount": integer,
  "status": string
}
```

#### LedgerEntry

The transaction kind distinguishes a debit for a booking from a refund. Both use positive amounts.

```text
{
  "transactionId": string,
  "kind": string,
  "amount": integer,
  "status": string,
  "bookingId": string,
  "ticketNumber?": string|null,
  "createdAt": timestamp
}
```

#### Notification

A flight change can include the new status, time or reason. The live delivery envelope adds session-specific metadata. Stored history does not carry live sequence numbers.

```text
{
  "event": string,
  "title": string,
  "message": string,
  "createdAt?": timestamp,
  "flightId?": string,
  "status?": string,
  "departTime?": timestamp,
  "reason?": string
}
```

### Part 2. Message shapes and examples

Each operation starts with the objects it uses. The request and success response shapes follow, then one example exchange from the local run. The examples shorten session IDs and replace test passwords. They preserve the business identifiers, quantities and amounts. The reference groups operations by function, so their request IDs need not increase from one example to the next.

Collections accept an optional zero-based offset and a limit of 1–50. The default page contains up to 20 items. Byte limits can shorten it. Advance by the actual count returned. For notification history, use nextOffset when present and stop when it is null.

### Account access

#### REGISTER

**Access:** Guest session.

Create a traveler account and authenticate the current guest session. Usernames allow 3–32 letters, digits, underscores or hyphens. The server reserves admin and rejects duplicate names. A normal account begins with 100,000,000 VND.

**Request shape**

```text
{
  "handler": "REGISTER",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "username": string,
  "password": string,
  "email": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "userId": string,
  "username": string,
  "admin": boolean,
  "balance": integer
}
```

**Example request**

```json
{
  "handler": "REGISTER",
  "requestId": "c-7",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 4,
  "username": "demo_traveler",
  "password": "ExampleOnly!42",
  "email": "demo@example.com"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-7",
  "sessionId": "s-traveler",
  "seq": 5,
  "code": 200,
  "userId": "u-de85a6a43f58b9b1",
  "username": "demo_traveler",
  "admin": false,
  "balance": 100000000
}
```

#### LOGIN

**Access:** Guest session.

Authenticate an existing user on a guest session. The example uses the administrator account from the schedule setup. The server checks credentials and rejects a second login on an already authenticated session.

**Request shape**

```text
{
  "handler": "LOGIN",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "username": string,
  "password": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "userId": string,
  "username": string,
  "admin": boolean,
  "balance": integer
}
```

**Example request**

```json
{
  "handler": "LOGIN",
  "requestId": "c-2",
  "sessionId": "s-admin",
  "lastProcessedSeq": 0,
  "username": "admin",
  "password": "ExampleOnly!42"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-2",
  "sessionId": "s-admin",
  "seq": 1,
  "code": 200,
  "userId": "u-bd2bda26b6fd645a",
  "username": "admin",
  "admin": true,
  "balance": 0
}
```

#### LOGOUT

**Access:** Any active session.

Clear the active identity and stop delivery of account events on that session. The session remains available for public catalog operations. A success response needs no business payload.

**Request shape**

```text
{
  "handler": "LOGOUT",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200
}
```

**Example request**

```json
{
  "handler": "LOGOUT",
  "requestId": "c-17",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 14
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-17",
  "sessionId": "s-traveler",
  "seq": 15,
  "code": 200
}
```

### Flight catalog

#### LIST_AIRLINES

**Access:** Any active session.

Read the airline directory one page at a time. Entries are aggregated dynamically from SQLite (`state.airlines`, `state.airlineNotes`, and published `state.flights`), including each airline's optional shared `note`.

**Request shape**

```text
{
  "handler": "LIST_AIRLINES",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "airlines": [{"code": string, "name?": string, "note": string|null}, ...],
  "offset": integer,
  "limit": integer
}
```

**Example request**

```json
{
  "handler": "LIST_AIRLINES",
  "requestId": "c-3b",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 1,
  "offset": 0,
  "limit": 2
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-3b",
  "sessionId": "s-traveler",
  "seq": 2,
  "code": 200,
  "airlines": [
    {
      "code": "CX",
      "name": "Cathay Pacific",
      "note": null
    },
    {
      "code": "JL",
      "name": "Japan Airlines",
      "note": null
    }
  ],
  "offset": 0,
  "limit": 2
}
```

#### LIST_AIRPORTS

**Access:** Any active session.

Read the airport directory one page at a time. Use the IATA code as the route endpoint in a search. The example returns the first directory entry.

**Object shapes:** [Airport](#airport).

**Request shape**

```text
{
  "handler": "LIST_AIRPORTS",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "airports": [<Airport>, ...],
  "offset": integer,
  "limit": integer
}
```

**Example request**

```json
{
  "handler": "LIST_AIRPORTS",
  "requestId": "c-3",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 0,
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-3",
  "sessionId": "s-traveler",
  "seq": 1,
  "code": 200,
  "airports": [
    {
      "iataCode": "BKK",
      "name": "Suvarnabhumi Airport",
      "city": "Bangkok",
      "country": "Thailand"
    }
  ],
  "offset": 0,
  "limit": 1
}
```

#### SEARCH_FLIGHTS

**Access:** Any active session.

Find future services whose first origin and final destination match the filter. The server includes scheduled and boarding flights, orders by departure time and uses the flight ID to break ties. A match does not reserve seats.

**Object shapes:** [FlightFilter](#flightfilter), [Flight](#flight).

**Request shape**

```text
{
  "handler": "SEARCH_FLIGHTS",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "filter": <FlightFilter>,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flights": [<Flight>, ...],
  "offset": integer,
  "limit": integer
}
```

**Example request**

```json
{
  "handler": "SEARCH_FLIGHTS",
  "requestId": "c-4",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 1,
  "filter": {
    "origin": "HAN",
    "destination": "SGN",
    "departDate": "2030-05-12"
  },
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-4",
  "sessionId": "s-traveler",
  "seq": 2,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-0f396b1f61f9",
      "flightNumber": "VN102",
      "airline": "VN",
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2030-05-12T10:00:00+07:00",
      "arriveTime": "2030-05-12T12:00:00+07:00",
      "classes": [
        {
          "classType": "ECONOMY",
          "seatCount": 120,
          "price": 1500000
        }
      ]
    }
  ],
  "offset": 0,
  "limit": 1
}
```

#### GET_FLIGHT_STATS

**Access:** Any active session.

Aggregate matching services with MIN, MAX or AVERAGE. Optional metrics select FARE, DURATION and STOPS. The server computes fare statistics separately by cabin and omits metrics with no observations. A minimum fare and minimum duration can describe different flights.

**Object shapes:** [FlightFilter](#flightfilter), [Statistic](#statistic).

**Request shape**

```text
{
  "handler": "GET_FLIGHT_STATS",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "filter": <FlightFilter>,
  "sampling": string,
  "metrics?": [<string>, ...]
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "sampling": string,
  "stats": [<Statistic>, ...]
}
```

**Example request**

```json
{
  "handler": "GET_FLIGHT_STATS",
  "requestId": "c-5",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 2,
  "filter": {
    "origin": "HAN",
    "destination": "SGN",
    "departDate": "2030-05-12"
  },
  "sampling": "MIN"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-5",
  "sessionId": "s-traveler",
  "seq": 3,
  "code": 200,
  "sampling": "MIN",
  "stats": [
    {
      "metric": "FARE",
      "value": 1500000,
      "classType": "ECONOMY"
    },
    {
      "metric": "DURATION",
      "value": 120
    },
    {
      "metric": "STOPS",
      "value": 0
    }
  ]
}
```

#### GET_FLIGHT

**Access:** Any active session.

Fetch one to twelve flight IDs to inspect legs, cabin availability, optional extras and the airline note. The client should use these details when constructing the selection for checkout. When called by an administrator, each returned flight also includes `segmentFares` (the full editable fare table), replacing the former `GET_ADMIN_FLIGHT` command.

**Object shapes:** [FlightDetail](#flightdetail), [AdminFlight](#adminflight).

**Request shape**

```text
{
  "handler": "GET_FLIGHT",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "flightIds": [<string>, ...]
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flights": [<FlightDetail>, ...]
}
```

**Example request**

```json
{
  "handler": "GET_FLIGHT",
  "requestId": "c-6",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 3,
  "flightIds": [
    "FL-0f396b1f61f9"
  ]
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-6",
  "sessionId": "s-traveler",
  "seq": 4,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-0f396b1f61f9",
      "flightNumber": "VN102",
      "airline": "VN",
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2030-05-12T10:00:00+07:00",
      "arriveTime": "2030-05-12T12:00:00+07:00",
      "classes": [
        {
          "classType": "ECONOMY",
          "seatCount": 120,
          "price": 1500000
        }
      ],
      "operatingDate": "2030-05-12",
      "status": "SCHEDULED",
      "legs": [
        {
          "position": 1,
          "origin": "HAN",
          "destination": "SGN",
          "departTime": "2030-05-12T10:00:00+07:00",
          "arriveTime": "2030-05-12T12:00:00+07:00"
        }
      ],
      "baggageOptions": [],
      "extraServiceOptions": [],
      "airlineNote": "Gate opens early"
    }
  ]
}
```

### Bookings

#### RESERVE_BOOKING

**Access:** Signed-in user.

Purchase the itinerary in one operation. The server checks route continuity, departure times, quantities, seats and available funds. Preserve the idempotency key and the booking input until the outcome is known. A successful response supplies the booking ID for retrieval.

**Object shapes:** [BookingDraft](#bookingdraft), [PaymentResult](#paymentresult).

**Request shape**

```text
{
  "handler": "RESERVE_BOOKING",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "idempotencyKey": string,
  "booking": <BookingDraft>
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "bookingId": string,
  "status": string,
  "balance": integer,
  "transaction": <PaymentResult>
}
```

**Example request**

```json
{
  "handler": "RESERVE_BOOKING",
  "requestId": "c-8",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 5,
  "idempotencyKey": "reserve-1",
  "booking": {
    "flights": [
      {
        "flightId": "FL-0f396b1f61f9",
        "startLeg": 1,
        "endLeg": 1,
        "classType": "ECONOMY",
        "airline": "VN"
      }
    ],
    "passengers": [
      {
        "fullName": "An Nguyen",
        "birthDate": "1998-04-12",
        "idNumber": "P1234567",
        "addOns": []
      }
    ],
    "contact": {
      "email": "demo@example.com",
      "phone": "+84901234567"
    }
  }
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-8",
  "sessionId": "s-traveler",
  "seq": 6,
  "code": 200,
  "bookingId": "DCDCE8",
  "status": "CONFIRMED",
  "balance": 98500000,
  "transaction": {
    "amount": 1500000,
    "status": "COMPLETED"
  }
}
```

#### GET_BOOKING

**Access:** Signed-in user.

Retrieve an owned booking and a page of its tickets. The server returns E_BOOKING_NOT_FOUND for an unknown booking or one belonging to another account. Only the tickets are paginated.

**Object shapes:** [Booking](#booking), [Ticket](#ticket).

**Request shape**

```text
{
  "handler": "GET_BOOKING",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "bookingId": string,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "booking": <Booking>,
  "tickets": [<Ticket>, ...],
  "offset": integer,
  "limit": integer
}
```

**Example request**

```json
{
  "handler": "GET_BOOKING",
  "requestId": "c-9",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 6,
  "bookingId": "DCDCE8",
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-9",
  "sessionId": "s-traveler",
  "seq": 7,
  "code": 200,
  "booking": {
    "bookingId": "DCDCE8",
    "userId": "u-de85a6a43f58b9b1",
    "passengers": [
      {
        "fullName": "An Nguyen",
        "birthDate": "1998-04-12",
        "idNumber": "P1234567"
      }
    ],
    "contact": {
      "email": "demo@example.com",
      "phone": "+84901234567"
    },
    "flights": [
      {
        "flightId": "FL-0f396b1f61f9",
        "flightNumber": "VN102",
        "airline": "VN",
        "origin": "HAN",
        "destination": "SGN",
        "departTime": "2030-05-12T10:00:00+07:00",
        "arriveTime": "2030-05-12T12:00:00+07:00",
        "classType": "ECONOMY",
        "unitPrice": 1500000,
        "status": "CONFIRMED"
      }
    ],
    "status": "CONFIRMED",
    "total": 1500000,
    "createdAt": "2026-12-26T04:49:59Z"
  },
  "tickets": [
    {
      "ticketNumber": "7380000000001",
      "bookingId": "DCDCE8",
      "issuedAt": "2026-12-26T04:49:59Z",
      "passenger": {
        "fullName": "An Nguyen",
        "birthDate": "1998-04-12",
        "idNumber": "P1234567"
      },
      "coupons": [
        {
          "sequence": 1,
          "status": "OPEN",
          "flight": {
            "flightId": "FL-0f396b1f61f9",
            "origin": "HAN",
            "destination": "SGN",
            "classType": "ECONOMY",
            "airline": "VN"
          }
        }
      ]
    }
  ],
  "offset": 0,
  "limit": 1
}
```

#### LIST_BOOKINGS

**Access:** Signed-in user.

List the account’s booking summaries, optionally filtering by status. A route that finishes at its starting airport has type RETURN. Use bookingId to open the full reservation.

**Object shapes:** [BookingSummary](#bookingsummary).

**Request shape**

```text
{
  "handler": "LIST_BOOKINGS",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "offset?": integer,
  "limit?": integer,
  "status?": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "bookings": [<BookingSummary>, ...],
  "offset": integer,
  "limit": integer
}
```

**Example request**

```json
{
  "handler": "LIST_BOOKINGS",
  "requestId": "c-10",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 7,
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-10",
  "sessionId": "s-traveler",
  "seq": 8,
  "code": 200,
  "bookings": [
    {
      "bookingId": "DCDCE8",
      "type": "ONEWAY",
      "status": "CONFIRMED",
      "passengerCount": 1,
      "createdAt": "2026-12-26T04:49:59Z",
      "origin": "HAN",
      "destination": "SGN"
    }
  ],
  "offset": 0,
  "limit": 1
}
```

### Tickets

#### LIST_TICKETS

**Access:** Signed-in user.

Return passenger tickets from the signed-in account, newest first. The client uses ticketNumber to manage a single traveler and the coupons to determine which segments remain open.

**Object shapes:** [Ticket](#ticket).

**Request shape**

```text
{
  "handler": "LIST_TICKETS",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "tickets": [<Ticket>, ...],
  "offset": integer,
  "limit": integer
}
```

**Example request**

```json
{
  "handler": "LIST_TICKETS",
  "requestId": "c-11",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 8,
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-11",
  "sessionId": "s-traveler",
  "seq": 9,
  "code": 200,
  "tickets": [
    {
      "ticketNumber": "7380000000001",
      "bookingId": "DCDCE8",
      "issuedAt": "2026-12-26T04:49:59Z",
      "passenger": {
        "fullName": "An Nguyen",
        "birthDate": "1998-04-12",
        "idNumber": "P1234567"
      },
      "coupons": [
        {
          "sequence": 1,
          "status": "OPEN",
          "flight": {
            "origin": "HAN",
            "destination": "SGN",
            "classType": "ECONOMY",
            "airline": "VN",
            "flightNumber": "VN102"
          }
        }
      ]
    }
  ],
  "offset": 0,
  "limit": 1
}
```

#### CHANGE_TICKET

**Access:** Signed-in user.

Exchange one ticket when every coupon is open. The server refunds the original allocation and charges the new itinerary together. The replacement has a new ticket number and booking ID. In the example, both amounts are equal.

**Object shapes:** [ExchangeDraft](#exchangedraft), [PaymentResult](#paymentresult).

**Request shape**

```text
{
  "handler": "CHANGE_TICKET",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "ticketNumber": string,
  "idempotencyKey": string,
  "booking": <ExchangeDraft>
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "bookingId": string,
  "status": string,
  "balance": integer,
  "transaction": <PaymentResult>,
  "ticketNumber": string,
  "refundTransaction": <PaymentResult>|null
}
```

**Example request**

```json
{
  "handler": "CHANGE_TICKET",
  "requestId": "c-12",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 9,
  "ticketNumber": "7380000000001",
  "idempotencyKey": "change-1",
  "booking": {
    "flights": [
      {
        "flightId": "FL-e4e62fc6db39",
        "startLeg": 1,
        "endLeg": 1,
        "classType": "ECONOMY",
        "airline": "VN"
      }
    ],
    "addOns": []
  }
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-12",
  "sessionId": "s-traveler",
  "seq": 10,
  "code": 200,
  "bookingId": "B5022D",
  "status": "CONFIRMED",
  "balance": 98500000,
  "transaction": {
    "amount": 1500000,
    "status": "COMPLETED"
  },
  "ticketNumber": "7380000000002",
  "refundTransaction": {
    "amount": 1500000,
    "status": "COMPLETED"
  }
}
```

#### CANCEL_TICKET

**Access:** Signed-in user.

Release the open coupons of one ticket and credit their stored amounts. If no coupon is open, the server returns E_NOT_CANCELLABLE. A retry with the original key retrieves the previous successful result.

**Object shapes:** [PaymentResult](#paymentresult).

**Request shape**

```text
{
  "handler": "CANCEL_TICKET",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "ticketNumber": string,
  "idempotencyKey": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "ticketNumber": string,
  "status": string,
  "balance": integer,
  "transaction": <PaymentResult>|null
}
```

**Example request**

```json
{
  "handler": "CANCEL_TICKET",
  "requestId": "c-13",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 10,
  "ticketNumber": "7380000000002",
  "idempotencyKey": "cancel-1"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-13",
  "sessionId": "s-traveler",
  "seq": 11,
  "code": 200,
  "ticketNumber": "7380000000002",
  "status": "CANCELLED",
  "balance": 100000000,
  "transaction": {
    "amount": 1500000,
    "status": "COMPLETED"
  }
}
```

### Balance and history

#### GET_BALANCE

**Access:** Signed-in user.

Return the current balance of the authenticated account. The example follows cancellation of the replacement ticket and shows that the original balance has been restored.

**Request shape**

```text
{
  "handler": "GET_BALANCE",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "balance": integer
}
```

**Example request**

```json
{
  "handler": "GET_BALANCE",
  "requestId": "c-14",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 11
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-14",
  "sessionId": "s-traveler",
  "seq": 12,
  "code": 200,
  "balance": 100000000
}
```

#### GET_TRANSACTION_HISTORY

**Access:** Signed-in user.

Return the account’s ledger entries in reverse insertion order and include the current balance. The example retrieves only the latest refund. Its booking ID and ticket number identify the replacement purchase.

**Object shapes:** [LedgerEntry](#ledgerentry).

**Request shape**

```text
{
  "handler": "GET_TRANSACTION_HISTORY",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "transactions": [<LedgerEntry>, ...],
  "offset": integer,
  "limit": integer,
  "balance": integer
}
```

**Example request**

```json
{
  "handler": "GET_TRANSACTION_HISTORY",
  "requestId": "c-15",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 12,
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-15",
  "sessionId": "s-traveler",
  "seq": 13,
  "code": 200,
  "transactions": [
    {
      "transactionId": "TX-1bcf8cf13c9eadda",
      "kind": "REFUND",
      "amount": 1500000,
      "status": "COMPLETED",
      "bookingId": "B5022D",
      "ticketNumber": "7380000000002",
      "createdAt": "2026-12-26T04:49:59Z"
    }
  ],
  "offset": 0,
  "limit": 1,
  "balance": 100000000
}
```

#### GET_NOTIFICATION_HISTORY

**Access:** Signed-in user.

Read stored account events from oldest to newest. This ordering keeps earlier pages stable when new events arrive. The example account had no stored events at the time of the request. A live notification example appears in the handler section.

**Object shapes:** [Notification](#notification).

**Request shape**

```text
{
  "handler": "GET_NOTIFICATION_HISTORY",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "notifications": [<Notification>, ...],
  "offset": integer,
  "limit": integer,
  "total": integer,
  "nextOffset": integer|null
}
```

**Example request**

```json
{
  "handler": "GET_NOTIFICATION_HISTORY",
  "requestId": "c-16",
  "sessionId": "s-traveler",
  "lastProcessedSeq": 13,
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-16",
  "sessionId": "s-traveler",
  "seq": 14,
  "code": 200,
  "notifications": [],
  "offset": 0,
  "limit": 1,
  "total": 0,
  "nextOffset": null
}
```

### Flight administration

#### LIST_FLIGHTS

**Access:** Administrator.

Inspect scheduled services across all statuses. Administrators may filter by `operatingDate`, `airline` (exact code match, case-insensitive), and `flightNumber` (substring match, case-insensitive). The returned total counts all matching services before pagination.

**Object shapes:** [ScheduleEntry](#scheduleentry).

**Request shape**

```text
{
  "handler": "LIST_FLIGHTS",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "operatingDate?": date,
  "airline?": string,
  "flightNumber?": string,
  "offset?": integer,
  "limit?": integer
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flights": [<ScheduleEntry>, ...],
  "offset": integer,
  "limit": integer,
  "total": integer
}
```

**Example request**

```json
{
  "handler": "LIST_FLIGHTS",
  "requestId": "c-5",
  "sessionId": "s-admin",
  "lastProcessedSeq": 3,
  "operatingDate": "2030-05-12",
  "offset": 0,
  "limit": 1
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-5",
  "sessionId": "s-admin",
  "seq": 4,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-0f396b1f61f9",
      "flightNumber": "VN102",
      "airline": "VN",
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2030-05-12T10:00:00+07:00",
      "arriveTime": "2030-05-12T12:00:00+07:00",
      "status": "SCHEDULED",
      "operatingDate": "2030-05-12"
    }
  ],
  "offset": 0,
  "limit": 1,
  "total": 2
}
```

#### GET_FLIGHT_IMPACT

**Access:** Administrator.

Preview the impact of cancelling a scheduled flight without modifying state. The admin UI calls this command before displaying the cancellation confirmation dialog.

**Request shape**

```text
{
  "handler": "GET_FLIGHT_IMPACT",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "flightId": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flightId": string,
  "status": string,
  "affectedBookings": integer,
  "affectedTickets": integer,
  "affectedCoupons": integer,
  "estimatedRefund": integer
}
```

**Example request**

```json
{
  "handler": "GET_FLIGHT_IMPACT",
  "requestId": "c-6",
  "sessionId": "s-admin",
  "lastProcessedSeq": 4,
  "flightId": "FL-VN8100-2026-12-28"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-6",
  "sessionId": "s-admin",
  "seq": 5,
  "code": 200,
  "flightId": "FL-VN8100-2026-12-28",
  "status": "SCHEDULED",
  "affectedBookings": 0,
  "affectedTickets": 0,
  "affectedCoupons": 0,
  "estimatedRefund": 0
}
```

#### CREATE_FLIGHT

**Access:** Administrator.

Publish a service with ordered legs and at least one priced segment. The server assigns a flight ID and the initial SCHEDULED status. A service may contain up to 12 legs and 72 segment fares. Each route and cabin combination must be unique.

**Object shapes:** [Leg](#leg), [SegmentFare](#segmentfare), [BaggageOption](#baggageoption), [ServiceOption](#serviceoption), [FlightDetail](#flightdetail).

**Request shape**

```text
{
  "handler": "CREATE_FLIGHT",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "flightNumber": string,
  "airline": string,
  "operatingDate": date,
  "legs": [<Leg>, ...],
  "segmentFares": [<SegmentFare>, ...],
  "baggageOptions?": [<BaggageOption>, ...],
  "extraServiceOptions?": [<ServiceOption>, ...],
  "airlineNote?": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flight": <FlightDetail>
}
```

**Example request**

```json
{
  "handler": "CREATE_FLIGHT",
  "requestId": "c-3",
  "sessionId": "s-admin",
  "lastProcessedSeq": 1,
  "flightNumber": "VN102",
  "airline": "VN",
  "operatingDate": "2030-05-12",
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2030-05-12T10:00:00+07:00",
      "arriveTime": "2030-05-12T12:00:00+07:00"
    }
  ],
  "segmentFares": [
    {
      "origin": "HAN",
      "destination": "SGN",
      "classType": "ECONOMY",
      "price": 1500000,
      "seatCount": 120
    }
  ]
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-3",
  "sessionId": "s-admin",
  "seq": 2,
  "code": 200,
  "flight": {
    "flightId": "FL-0f396b1f61f9",
    "flightNumber": "VN102",
    "airline": "VN",
    "origin": "HAN",
    "destination": "SGN",
    "departTime": "2030-05-12T10:00:00+07:00",
    "arriveTime": "2030-05-12T12:00:00+07:00",
    "classes": [
      {
        "classType": "ECONOMY",
        "seatCount": 120,
        "price": 1500000
      }
    ],
    "operatingDate": "2030-05-12",
    "status": "SCHEDULED",
    "legs": [
      {
        "position": 1,
        "origin": "HAN",
        "destination": "SGN",
        "departTime": "2030-05-12T10:00:00+07:00",
        "arriveTime": "2030-05-12T12:00:00+07:00"
      }
    ],
    "baggageOptions": [],
    "extraServiceOptions": []
  }
}
```

#### UPDATE_FLIGHT

**Access:** Administrator.

Apply a partial change to an existing service. After seats have been sold, the server protects the number and endpoints of the legs. Cancellation has a dedicated operation. The example updates the airline note, which the traveler later sees through GET_FLIGHT.

**Object shapes:** [BaggageOption](#baggageoption), [ServiceOption](#serviceoption), [Leg](#leg), [SegmentFare](#segmentfare), [FlightDetail](#flightdetail).

**Request shape**

```text
{
  "handler": "UPDATE_FLIGHT",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "flightId": string,
  "airlineNote?": string|null,
  "baggageOptions?": [<BaggageOption>, ...],
  "extraServiceOptions?": [<ServiceOption>, ...],
  "status?": string,
  "legs?": [<Leg>, ...],
  "segmentFares?": [<SegmentFare>, ...]
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flight": <FlightDetail>
}
```

**Example request**

```json
{
  "handler": "UPDATE_FLIGHT",
  "requestId": "c-7",
  "sessionId": "s-admin",
  "lastProcessedSeq": 5,
  "flightId": "FL-0f396b1f61f9",
  "airlineNote": "Gate opens early"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-7",
  "sessionId": "s-admin",
  "seq": 6,
  "code": 200,
  "flight": {
    "flightId": "FL-0f396b1f61f9",
    "flightNumber": "VN102",
    "airline": "VN",
    "origin": "HAN",
    "destination": "SGN",
    "departTime": "2030-05-12T10:00:00+07:00",
    "arriveTime": "2030-05-12T12:00:00+07:00",
    "classes": [
      {
        "classType": "ECONOMY",
        "seatCount": 120,
        "price": 1500000
      }
    ],
    "operatingDate": "2030-05-12",
    "status": "SCHEDULED",
    "legs": [
      {
        "position": 1,
        "origin": "HAN",
        "destination": "SGN",
        "departTime": "2030-05-12T10:00:00+07:00",
        "arriveTime": "2030-05-12T12:00:00+07:00"
      }
    ],
    "baggageOptions": [],
    "extraServiceOptions": []
  }
}
```

#### CANCEL_FLIGHT

**Access:** Administrator.

Withdraw the service and refund open coupons that reference it. The response counts affected bookings. A landed service cannot be cancelled. The example returns zero because the original ticket had already been exchanged.

**Request shape**

```text
{
  "handler": "CANCEL_FLIGHT",
  "requestId": string,
  "sessionId": string,
  "lastProcessedSeq": integer,
  "flightId": string,
  "reason": string
}
```

**Success response shape**

```text
{
  "handler": "RESPONSE",
  "requestId": string,
  "sessionId": string,
  "seq": integer,
  "code": 200,
  "flightId": string,
  "status": string,
  "affectedBookings": integer
}
```

**Example request**

```json
{
  "handler": "CANCEL_FLIGHT",
  "requestId": "c-8",
  "sessionId": "s-admin",
  "lastProcessedSeq": 6,
  "flightId": "FL-0f396b1f61f9",
  "reason": "Maintenance"
}
```

**Example response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-8",
  "sessionId": "s-admin",
  "seq": 7,
  "code": 200,
  "flightId": "FL-0f396b1f61f9",
  "status": "CANCELLED",
  "affectedBookings": 0
}
```

## Failure handling

The server returns an error name for the client to interpret. Validation failures may also identify the input field. A failed reservation additionally carries a FAILED status. The following example illustrates a conflict after a booking key was reused with a different itinerary.

```json
{
  "handler": "RESPONSE",
  "requestId": "c-18",
  "sessionId": "s-traveler",
  "seq": 16,
  "code": 409,
  "status": "FAILED",
  "error": "E_IDEMPOTENCY_CONFLICT"
}
```

| Code | Example error | What the client should do |
|---|---|---|
| 400 | E_VALIDATION | Correct the reported field before resubmitting. |
| 400 | E_INVALID_RESUME | Stop using the invalid sequence position and establish a valid session. |
| 401 | E_BAD_CREDENTIALS | Ask for valid credentials. |
| 401 | E_SESSION_INVALID | Start a fresh session and restore the user identity. |
| 402 | E_INSUFFICIENT_BALANCE | Review the account balance and the selected fare. |
| 403 | E_FORBIDDEN | Keep schedule editing restricted to administrators. |
| 404 | E_BOOKING_NOT_FOUND | Check the reference and the signed-in account. |
| 409 | E_SOLD_OUT | Refresh availability and select a different fare or flight. |
| 409 | E_IDEMPOTENCY_CONFLICT | Reconcile the earlier purchase before starting a different one. |
| 500 | E_RESPONSE_TOO_LARGE | Reduce page size or split a multi-flight lookup when possible. |
| 503 | E_BUSY | Wait before retrying. Preserve the original operation key for a purchase. |

## Project sources

The presentation determines the chapter order. The Java sources determine field names, validation, state transitions and response behavior.

- [Presentation](Flight-Ticket-Report.pptx)
- [Conceptual ERD](flight-ticketing.drawio)
- [Protocol and event example](protocol.md)
- [Command documentation](commands.md)
- [Domain requirements](flight_req.md)
- [Architecture notes](architecture.md)
- [Server Server.java](../src/server/src/main/java/flight/server/Server.java)
- [Server Connection.java](../src/server/src/main/java/flight/server/Connection.java)
- [Server SessionRegistry.java](../src/server/src/main/java/flight/server/SessionRegistry.java)
- [Server Session.java](../src/server/src/main/java/flight/server/Session.java)
- [Server Wire.java](../src/server/src/main/java/flight/server/Wire.java)
- [Server CommandMux.java](../src/server/src/main/java/flight/server/CommandMux.java)
- [Server Accounts.java](../src/server/src/main/java/flight/server/Accounts.java)
- [Server Catalog.java](../src/server/src/main/java/flight/server/Catalog.java)
- [Server Bookings.java](../src/server/src/main/java/flight/server/Bookings.java)
- [Server Database.java](../src/server/src/main/java/flight/server/Database.java)
- [Server Notifications.java](../src/server/src/main/java/flight/server/Notifications.java)
- [Server EventDispatcher.java](../src/server/src/main/java/flight/server/EventDispatcher.java)
- [Server TicketDelivery.java](../src/server/src/main/java/flight/server/TicketDelivery.java)
- [Client Connection.java](../src/client/src/main/java/flight/client/Connection.java)
- [Maven project](../pom.xml)
