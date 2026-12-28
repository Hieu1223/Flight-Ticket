# Flight Ticket Commands

Reference for all wire commands implemented by the current Java server (`Connection.java`, `CommandMux.java`, `Accounts.java`, `Catalog.java`, `Bookings.java`, `Database.java`, `Notifications.java`, `Wire.java`).

## Wire envelope & conventions

- Transport: UTF-8 JSON object followed by `\n` (`0x0A`), maximum **16,384 bytes** including LF.
- Every client request carries `handler`, `requestId`, and `lastProcessedSeq`. `sessionId` is sent **only on resume `CONNECT`**.
- Every server reply carries `handler: "RESPONSE"`, `requestId`, `sessionId`, `code`, and (except `CONNECT`) a monotonically increasing `seq` starting at `1`.
- Notifications are pushed automatically after `LOGIN` / `REGISTER` with `handler: "NOTIFICATION"`, `sessionId`, `seq`, and `code` (no `requestId`, no `NOTIFICATION_SUB` command).
- Money values are integer VND. Dates use `YYYY-MM-DD`. Timestamps use ISO 8601 with UTC offset.
- Pagination: optional zero-based `offset` (default `0`, max `10,000,000`) and `limit` (default `20`, max `50`).
- Valid cabin classes: `ECONOMY`, `BUSINESS`, `FIRST`.
- Valid flight statuses: `SCHEDULED`, `DELAYED`, `CANCELLED`.
- Valid booking statuses: `CONFIRMED`, `PARTIALLY_CANCELLED`, `CANCELLED`.
- Valid ticket statuses (derived): `OPEN`, `CANCELLED`, `EXPIRED`, `PARTIAL`.
- Valid coupon statuses: `OPEN`, `EXPIRED`, `CANCELLED`.

## Command inventory (23 client handlers)

- **Transport & session:** [CONNECT](#connect), [KEEPALIVE](#keepalive)
- **Accounts:** [REGISTER](#register), [LOGIN](#login), [LOGOUT](#logout)
- **Flight catalog & search:** [LIST_AIRPORTS](#list_airports), [LIST_AIRLINES](#list_airlines), [SEARCH_FLIGHTS](#search_flights), [GET_FLIGHT_STATS](#get_flight_stats), [GET_FLIGHT](#get_flight)
- **Bookings & tickets:** [RESERVE_BOOKING](#reserve_booking), [GET_BOOKING](#get_booking), [LIST_BOOKINGS](#list_bookings), [LIST_TICKETS](#list_tickets), [GET_TICKET](#get_ticket), [CANCEL_TICKET](#cancel_ticket), [CHANGE_TICKET](#change_ticket)
- **Balance & history:** [GET_BALANCE](#get_balance), [GET_TRANSACTION_HISTORY](#get_transaction_history), [GET_NOTIFICATION_HISTORY](#get_notification_history)
- **Flight administration:** [GET_FLIGHT_IMPACT](#get_flight_impact), [UPDATE_FLIGHT](#update_flight), [CANCEL_FLIGHT](#cancel_flight)

---

## Transport & session

### CONNECT

**Access** · Any socket (must be the first frame on every new TCP connection)

Creates a guest session when `sessionId` is omitted, or resumes an active session when `sessionId` is provided. The reply is unsequenced (no `seq`) and precedes any replayed frames. `maxOutstandingCommands` is not returned.

**Fresh request**

```json
{
  "handler": "CONNECT",
  "requestId": "c-1",
  "lastProcessedSeq": 0
}
```

**Resume request**

```json
{
  "handler": "CONNECT",
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 12
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-1",
  "sessionId": "s-77e0",
  "code": 200
}
```

### KEEPALIVE

**Access** · Connected client

Applies `lastProcessedSeq` and renews the 15-minute idle timeout. Produces **no reply**.

```json
{
  "handler": "KEEPALIVE",
  "requestId": "c-k",
  "lastProcessedSeq": 12
}
```

---

## Accounts

### REGISTER

**Access** · Guest

Creates a customer account (starting balance `100,000,000 VND`), authenticates the current session, and automatically begins delivering stored/live notifications. `username` cannot be `admin` (`409 E_USERNAME_TAKEN`).

**Request**

```json
{
  "handler": "REGISTER",
  "requestId": "c-2",
  "lastProcessedSeq": 0,
  "username": "wire_traveler",
  "password": "secretpw",
  "email": "traveler@example.com"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "username": "wire_traveler",
  "admin": false,
  "balance": 100000000
}
```

### LOGIN

**Access** · Guest

Authenticates the current session and automatically begins delivering stored/live notifications.

**Request**

```json
{
  "handler": "LOGIN",
  "requestId": "c-2",
  "lastProcessedSeq": 0,
  "username": "wire_traveler",
  "password": "secretpw"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "username": "wire_traveler",
  "admin": false,
  "balance": 100000000
}
```

### LOGOUT

**Access** · Any active session

Revokes the session's notification listener and clears the authenticated user (keeps the session as a guest).

**Request**

```json
{
  "handler": "LOGOUT",
  "requestId": "c-9",
  "lastProcessedSeq": 5
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 200
}
```

---

## Flight catalog & search

### LIST_AIRPORTS

**Access** · Any active session

Lists airports ordered by `iataCode`. Each entry contains only `iataCode` and `city`.

**Request**

```json
{
  "handler": "LIST_AIRPORTS",
  "requestId": "c-3",
  "lastProcessedSeq": 0,
  "offset": 0,
  "limit": 20
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-3",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "airports": [
    { "iataCode": "HAN", "city": "Hanoi" },
    { "iataCode": "SGN", "city": "Ho Chi Minh City" }
  ],
  "offset": 0,
  "limit": 20
}
```

### LIST_AIRLINES

**Access** · Any active session

Lists airlines dynamically derived from `state.airlines` and `state.flights`, ordered by `code`. Does not include `note`.

**Request**

```json
{
  "handler": "LIST_AIRLINES",
  "requestId": "c-4",
  "lastProcessedSeq": 1,
  "offset": 0,
  "limit": 20
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "seq": 2,
  "code": 200,
  "airlines": [
    { "code": "CX", "name": "Cathay Pacific" },
    { "code": "VN", "name": "Vietnam Airlines" }
  ],
  "offset": 0,
  "limit": 20
}
```

### SEARCH_FLIGHTS

**Access** · Any active session *(role-aware)*

Ordered by first-leg `departTime` ascending, then `flightId` ascending.

- **Guest / customer:** `filter` is required with valid distinct `origin` and `destination`. Optional: `departDate`, `airline`. Returns only sellable future flights (`status` in `SCHEDULED`/`DELAYED` and `departTime > now`). Each row includes `classes` (available `seatCount` and `price`). No `status` or `total`.
- **Admin:** `filter` and all fields (`origin`, `destination`, `departDate`, `operatingDate`, `airline`, `flightNumber` substring, `status`) are optional. Returns all statuses and past/future flights. Each row is a slim summary (route + `status`, no `classes` or `operatingDate`), plus top-level `total`.

**Customer request**

```json
{
  "handler": "SEARCH_FLIGHTS",
  "requestId": "c-5",
  "lastProcessedSeq": 2,
  "filter": {
    "origin": "HAN",
    "destination": "SGN",
    "departDate": "2026-12-29",
    "airline": "VN"
  },
  "offset": 0,
  "limit": 8
}
```

**Customer response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 3,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-VN8100-2026-12-29",
      "flightNumber": "VN8100",
      "airline": "VN",
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2026-12-29T08:20:00+07:00",
      "arriveTime": "2026-12-29T10:30:00+07:00",
      "classes": [
        { "classType": "BUSINESS", "seatCount": 24, "price": 3450000 },
        { "classType": "ECONOMY", "seatCount": 132, "price": 1500000 }
      ]
    }
  ],
  "offset": 0,
  "limit": 8
}
```

**Admin request**

```json
{
  "handler": "SEARCH_FLIGHTS",
  "requestId": "c-5a",
  "lastProcessedSeq": 2,
  "filter": {
    "operatingDate": "2026-12-29",
    "airline": "VN",
    "flightNumber": "8100",
    "status": "SCHEDULED"
  },
  "offset": 0,
  "limit": 20
}
```

**Admin response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-5a",
  "sessionId": "s-admin",
  "seq": 3,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-VN8100-2026-12-29",
      "flightNumber": "VN8100",
      "airline": "VN",
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2026-12-29T08:20:00+07:00",
      "arriveTime": "2026-12-29T10:30:00+07:00",
      "status": "SCHEDULED"
    }
  ],
  "offset": 0,
  "limit": 20,
  "total": 1
}
```

### GET_FLIGHT_STATS

**Access** · Any active session

Computes `MIN`, `MAX`, or `AVERAGE` across customer-mode matching flights (`filter.origin` and `filter.destination` required). Supported `metrics` (default all, max 2): `FARE` (per cabin) and `DURATION` (elapsed minutes). `STOPS` is not supported.

**Request**

```json
{
  "handler": "GET_FLIGHT_STATS",
  "requestId": "c-stats",
  "lastProcessedSeq": 3,
  "filter": {
    "origin": "HAN",
    "destination": "SGN",
    "departDate": "2026-12-29"
  },
  "sampling": "AVERAGE",
  "metrics": ["FARE", "DURATION"]
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-stats",
  "sessionId": "s-77e0",
  "seq": 4,
  "code": 200,
  "sampling": "AVERAGE",
  "stats": [
    { "metric": "FARE", "classType": "ECONOMY", "value": 1620000 },
    { "metric": "DURATION", "value": 137.5 }
  ]
}
```

### GET_FLIGHT

**Access** · Any active session *(role-aware)*

Returns full details for 1–12 `flightIds` in request order. Includes `operatingDate`, `status`, `legs`, and `classes`. **Admins also receive `segmentFares`.** Does not include `baggageOptions`, `extraServiceOptions`, or `airlineNote`.

**Request**

```json
{
  "handler": "GET_FLIGHT",
  "requestId": "c-6",
  "lastProcessedSeq": 4,
  "flightIds": ["FL-VN8100-2026-12-29"]
}
```

**Response (admin adds `segmentFares`)**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-6",
  "sessionId": "s-admin",
  "seq": 5,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-VN8100-2026-12-29",
      "flightNumber": "VN8100",
      "airline": "VN",
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2026-12-29T08:20:00+07:00",
      "arriveTime": "2026-12-29T10:30:00+07:00",
      "classes": [
        { "classType": "BUSINESS", "seatCount": 24, "price": 3450000 },
        { "classType": "ECONOMY", "seatCount": 132, "price": 1500000 }
      ],
      "operatingDate": "2026-12-29",
      "status": "SCHEDULED",
      "legs": [
        {
          "position": 1,
          "origin": "HAN",
          "destination": "SGN",
          "departTime": "2026-12-29T08:20:00+07:00",
          "arriveTime": "2026-12-29T10:30:00+07:00"
        }
      ],
      "segmentFares": [
        {
          "origin": "HAN",
          "destination": "SGN",
          "classType": "ECONOMY",
          "seatCount": 132,
          "price": 1500000
        }
      ]
    }
  ]
}
```

---

## Bookings & tickets

### RESERVE_BOOKING

**Access** · Authenticated *(idempotent)*

Validates the itinerary, checks overlapping per-leg seat availability and balance, reserves seats, debits balance, saves booking and normalized tickets, records a `BOOKING` transaction, and enqueues SMTP ticket delivery in one atomic transaction. `contact` uses `email` only. No `addOns`.

**Request**

```json
{
  "handler": "RESERVE_BOOKING",
  "requestId": "c-7",
  "lastProcessedSeq": 5,
  "idempotencyKey": "reserve-157f",
  "booking": {
    "passengers": [
      {
        "fullName": "Nguyen Van A",
        "birthDate": "1990-04-18",
        "idNumber": "P1234567"
      }
    ],
    "contact": {
      "email": "traveler@example.com"
    },
    "flights": [
      {
        "flightId": "FL-VN8100-2026-12-29",
        "startLeg": 1,
        "endLeg": 1,
        "classType": "ECONOMY",
        "airline": "VN"
      }
    ]
  }
}
```

**Success response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 200,
  "bookingId": "ABC123",
  "ticketNumbers": ["7380000000001"],
  "status": "CONFIRMED",
  "balance": 98500000,
  "transaction": { "amount": 1500000, "status": "COMPLETED" }
}
```

**Failure response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 402,
  "status": "FAILED",
  "error": "E_INSUFFICIENT_BALANCE"
}
```

### GET_BOOKING

**Access** · Authenticated

Returns the booking (without `userId` or `ticketNumbers`) and summary entries for its issued tickets (not paginated). Use [GET_TICKET](#get_ticket) to inspect full coupons.

**Request**

```json
{
  "handler": "GET_BOOKING",
  "requestId": "c-8",
  "lastProcessedSeq": 6,
  "bookingId": "ABC123"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "seq": 7,
  "code": 200,
  "booking": {
    "bookingId": "ABC123",
    "contact": { "email": "traveler@example.com" },
    "flights": [
      {
        "flightId": "FL-VN8100-2026-12-29",
        "flightNumber": "VN8100",
        "airline": "VN",
        "origin": "HAN",
        "destination": "SGN",
        "departTime": "2026-12-29T08:20:00+07:00",
        "arriveTime": "2026-12-29T10:30:00+07:00",
        "classType": "ECONOMY",
        "unitPrice": 1500000,
        "status": "CONFIRMED"
      }
    ],
    "status": "CONFIRMED",
    "total": 1500000,
    "createdAt": "2026-12-28T10:00:00Z"
  },
  "tickets": [
    {
      "ticketNumber": "7380000000001",
      "passengerName": "Nguyen Van A",
      "status": "OPEN",
      "total": 1500000,
      "issuedAt": "2026-12-28T10:00:00Z"
    }
  ]
}
```

### LIST_BOOKINGS

**Access** · Authenticated

Lists booking previews newest first (tie-breaker `bookingId`). Optional `status` filter (`CONFIRMED`, `PARTIALLY_CANCELLED`, `CANCELLED`). For round-trip bookings (`flights.size() >= 2` and `first.origin == last.destination`), `type` is `RETURN` and `destination` is the first flight's destination (turnaround airport).

**Request**

```json
{
  "handler": "LIST_BOOKINGS",
  "requestId": "c-9",
  "lastProcessedSeq": 7,
  "status": "CONFIRMED",
  "offset": 0,
  "limit": 12
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "seq": 8,
  "code": 200,
  "bookings": [
    {
      "bookingId": "ABC123",
      "type": "ONEWAY",
      "status": "CONFIRMED",
      "passengerCount": 1,
      "total": 1500000,
      "createdAt": "2026-12-28T10:00:00Z",
      "origin": "HAN",
      "destination": "SGN"
    }
  ],
  "offset": 0,
  "limit": 12
}
```

### LIST_TICKETS

**Access** · Authenticated

Lists issued ticket summaries newest first (tie-breaker `ticketNumber`). Use [GET_TICKET](#get_ticket) to fetch full coupon details.

**Request**

```json
{
  "handler": "LIST_TICKETS",
  "requestId": "c-10",
  "lastProcessedSeq": 8,
  "offset": 0,
  "limit": 12
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-10",
  "sessionId": "s-77e0",
  "seq": 9,
  "code": 200,
  "tickets": [
    {
      "ticketNumber": "7380000000001",
      "bookingId": "ABC123",
      "passengerName": "Nguyen Van A",
      "classes": "ECONOMY",
      "status": "OPEN",
      "total": 1500000,
      "issuedAt": "2026-12-28T10:00:00Z"
    }
  ],
  "offset": 0,
  "limit": 12
}
```

### GET_TICKET

**Access** · Authenticated

Returns the full ticket including `passenger`, `contact`, `total`, derived `status` (`OPEN`, `CANCELLED`, `EXPIRED`, `PARTIAL`), and full `coupons` (with `unitPrice` and flight timestamps). Omits `userId` and internal `seatKeys`.

**Request**

```json
{
  "handler": "GET_TICKET",
  "requestId": "c-11",
  "lastProcessedSeq": 9,
  "ticketNumber": "7380000000001"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-11",
  "sessionId": "s-77e0",
  "seq": 10,
  "code": 200,
  "ticket": {
    "ticketNumber": "7380000000001",
    "bookingId": "ABC123",
    "issuedAt": "2026-12-28T10:00:00Z",
    "contact": { "email": "traveler@example.com" },
    "passenger": {
      "fullName": "Nguyen Van A",
      "birthDate": "1990-04-18",
      "idNumber": "P1234567"
    },
    "total": 1500000,
    "status": "OPEN",
    "coupons": [
      {
        "sequence": 1,
        "status": "OPEN",
        "unitPrice": 1500000,
        "flight": {
          "flightId": "FL-VN8100-2026-12-29",
          "flightNumber": "VN8100",
          "airline": "VN",
          "origin": "HAN",
          "destination": "SGN",
          "departTime": "2026-12-29T08:20:00+07:00",
          "arriveTime": "2026-12-29T10:30:00+07:00",
          "classType": "ECONOMY"
        }
      }
    ]
  }
}
```

### CANCEL_TICKET

**Access** · Authenticated *(idempotent)*

Cancels all remaining `OPEN` coupons on the ticket, releases their seats, updates booking status (`CANCELLED` or `PARTIALLY_CANCELLED`), and credits the refund atomically.

**Request**

```json
{
  "handler": "CANCEL_TICKET",
  "requestId": "c-12",
  "lastProcessedSeq": 10,
  "ticketNumber": "7380000000001",
  "idempotencyKey": "refund-57c2"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-12",
  "sessionId": "s-77e0",
  "seq": 11,
  "code": 200,
  "ticketNumber": "7380000000001",
  "status": "CANCELLED",
  "balance": 100000000,
  "transaction": { "amount": 1500000, "status": "COMPLETED" }
}
```

### CHANGE_TICKET

**Access** · Authenticated *(idempotent)*

Replaces an entirely unused ticket (every coupon must be `OPEN`). Cancels/refunds the old ticket and books the replacement in one atomic transaction. No `addOns`.

**Request**

```json
{
  "handler": "CHANGE_TICKET",
  "requestId": "c-13",
  "lastProcessedSeq": 11,
  "ticketNumber": "7380000000001",
  "idempotencyKey": "exchange-38c",
  "booking": {
    "flights": [
      {
        "flightId": "FL-VN8102-2026-12-30",
        "startLeg": 1,
        "endLeg": 1,
        "classType": "ECONOMY",
        "airline": "VN"
      }
    ]
  }
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-13",
  "sessionId": "s-77e0",
  "seq": 12,
  "code": 200,
  "bookingId": "FE129C",
  "ticketNumber": "7380000000002",
  "status": "CONFIRMED",
  "balance": 99910000,
  "transaction": { "amount": 1590000, "status": "COMPLETED" },
  "refundTransaction": { "amount": 1500000, "status": "COMPLETED" }
}
```

---

## Balance & history

### GET_BALANCE

**Access** · Authenticated

**Request**

```json
{
  "handler": "GET_BALANCE",
  "requestId": "c-14",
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
  "balance": 99910000
}
```

### GET_TRANSACTION_HISTORY

**Access** · Authenticated

Lists charges and refunds newest first. Each entry carries `ticketNumbers` (array) instead of a single `ticketNumber`.

**Request**

```json
{
  "handler": "GET_TRANSACTION_HISTORY",
  "requestId": "c-15",
  "lastProcessedSeq": 13,
  "offset": 0,
  "limit": 12
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-15",
  "sessionId": "s-77e0",
  "seq": 14,
  "code": 200,
  "balance": 99910000,
  "transactions": [
    {
      "transactionId": "TX-421bb2994f747ad2",
      "kind": "BOOKING",
      "amount": 1500000,
      "status": "COMPLETED",
      "bookingId": "ABC123",
      "ticketNumbers": ["7380000000001"],
      "createdAt": "2026-12-28T10:00:00Z"
    }
  ],
  "offset": 0,
  "limit": 12
}
```

### GET_NOTIFICATION_HISTORY

**Access** · Authenticated

Lists stored notifications oldest first. Currently returns `notifications`, `offset`, `limit`, `total`, and `nextOffset` (`null` when no more pages remain).

**Request**

```json
{
  "handler": "GET_NOTIFICATION_HISTORY",
  "requestId": "c-16",
  "lastProcessedSeq": 14,
  "offset": 0,
  "limit": 20
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-16",
  "sessionId": "s-77e0",
  "seq": 15,
  "code": 200,
  "notifications": [
    {
      "title": "Flight update",
      "message": "FL-VN8100-2026-12-29 · DELAYED · Departure 2026-12-29T09:00:00+07:00",
      "createdAt": "2026-12-28T10:15:00Z"
    }
  ],
  "offset": 0,
  "limit": 20,
  "total": 1,
  "nextOffset": null
}
```

### Server-pushed `NOTIFICATION` frame

Delivered automatically after `LOGIN` / `REGISTER` without a client subscription command.

```json
{
  "handler": "NOTIFICATION",
  "sessionId": "s-77e0",
  "seq": 16,
  "code": 200,
  "title": "Flight update",
  "message": "FL-VN8100-2026-12-29 · CANCELLED · Maintenance",
  "createdAt": "2026-12-28T10:20:00Z"
}
```

---

## Flight administration

All commands in this section require `admin: true` (`403 E_FORBIDDEN` otherwise).

### GET_FLIGHT_IMPACT

**Access** · Admin

Read-only preview of bookings, tickets, coupons, and refund total that would be affected by cancelling `flightId`. *(Currently counts coupons whose stored status is `"OPEN"`.)*

**Request**

```json
{
  "handler": "GET_FLIGHT_IMPACT",
  "requestId": "c-17",
  "lastProcessedSeq": 15,
  "flightId": "FL-VN8100-2026-12-29"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-17",
  "sessionId": "s-admin",
  "seq": 16,
  "code": 200,
  "flightId": "FL-VN8100-2026-12-29",
  "status": "SCHEDULED",
  "affectedBookings": 1,
  "affectedTickets": 1,
  "affectedCoupons": 1,
  "estimatedRefund": 1500000
}
```

### UPDATE_FLIGHT

**Access** · Admin

Updates the flight schedule (`legs`) only on a flight with status `SCHEDULED`. Attempting to update a `DELAYED` or `CANCELLED` flight returns `409 E_VALIDATION` (`field: "status"`). Passing `status` or `segmentFares` returns `400 E_VALIDATION`. If any leg's `departTime` moves later, status automatically transitions to `DELAYED`. When seats are already sold, leg count and each leg's `origin`/`destination` cannot change (`409 E_INVALID_ITINERARY`); time updates propagate to both booking flights and ticket coupons and store `FLIGHT_CHANGED` notifications.

**Request**

```json
{
  "handler": "UPDATE_FLIGHT",
  "requestId": "c-18",
  "lastProcessedSeq": 16,
  "flightId": "FL-VN8100-2026-12-29",
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "SGN",
      "departTime": "2026-12-29T09:00:00+07:00",
      "arriveTime": "2026-12-29T11:10:00+07:00"
    }
  ]
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-18",
  "sessionId": "s-admin",
  "seq": 17,
  "code": 200,
  "flight": {
    "flightId": "FL-VN8100-2026-12-29",
    "flightNumber": "VN8100",
    "airline": "VN",
    "origin": "HAN",
    "destination": "SGN",
    "departTime": "2026-12-29T08:20:00+07:00",
    "arriveTime": "2026-12-29T10:30:00+07:00",
    "status": "DELAYED"
  }
}
```

### CANCEL_FLIGHT

**Access** · Admin

Marks the flight `CANCELLED`, stores `FLIGHT_CHANGED` notifications for affected users, releases all stored `OPEN` coupons, credits refunds, and refreshes booking statuses atomically. Already-`CANCELLED` flights return `affectedBookings: 0`.

**Request**

```json
{
  "handler": "CANCEL_FLIGHT",
  "requestId": "c-19",
  "lastProcessedSeq": 17,
  "flightId": "FL-VN8100-2026-12-29",
  "reason": "Aircraft unavailable"
}
```

**Response**

```json
{
  "handler": "RESPONSE",
  "requestId": "c-19",
  "sessionId": "s-admin",
  "seq": 18,
  "code": 200,
  "flightId": "FL-VN8100-2026-12-29",
  "status": "CANCELLED",
  "affectedBookings": 1
}
```

---

## Errors

| Code | Error | Meaning |
|---|---|---|
| 400 | `E_VALIDATION` | Invalid or missing request field (`field` may identify it). |
| 400 | `E_UNKNOWN_TYPE` | Unknown `handler` name (includes removed commands: `GET_ADMIN_FLIGHT`, `CREATE_FLIGHT`, `LIST_FLIGHTS`). |
| 400 | `E_INVALID_RESUME` | `lastProcessedSeq` outside `[acknowledged, attempted]`, or nonzero on fresh `CONNECT`. |
| 400 | `E_INVALID_BOOKING` | Empty flights/passengers or invalid birth date. |
| 400 | `E_INVALID_ITINERARY` | Invalid leg range, airline mismatch, disconnected route, or invalid timestamps. |
| 401 | `E_NOT_AUTHENTICATED` | Authentication required. |
| 401 | `E_SESSION_INVALID` | Invalid/expired session ID or command before `CONNECT`. |
| 401 | `E_BAD_CREDENTIALS` | Wrong username or password. |
| 402 | `E_INSUFFICIENT_BALANCE` | Wallet balance cannot cover total fare. |
| 403 | `E_ALREADY_LOGGED_IN` | `REGISTER` or `LOGIN` sent on an authenticated session. |
| 403 | `E_FORBIDDEN` | Admin role required. |
| 404 | `E_FLIGHT_NOT_FOUND` | Unknown `flightId`. |
| 404 | `E_BOOKING_NOT_FOUND` | Unknown or unauthorized `bookingId`. |
| 404 | `E_TICKET_NOT_FOUND` | Unknown or unauthorized `ticketNumber`. |
| 409 | `E_USERNAME_TAKEN` | Username already registered or reserved (`admin`). |
| 409 | `E_IDEMPOTENCY_CONFLICT` | Same idempotency key reused with different input. |
| 409 | `E_SOLD_OUT` | Flight not sellable, already departed, missing fare, or insufficient seats. |
| 409 | `E_NOT_CANCELLABLE` | Ticket has no remaining `OPEN` coupons. |
| 409 | `E_NOT_CHANGEABLE` | At least one coupon on the ticket is no longer `OPEN`. |
| 409 | `E_VALIDATION` | `UPDATE_FLIGHT` attempted on a `CANCELLED` flight (`field: "status"`). |
| 409 | `E_INVALID_ITINERARY` | `UPDATE_FLIGHT` attempted to alter leg count or endpoints after seats were sold. |
| 500 | `E_RESPONSE_TOO_LARGE` | Serialized frame exceeds `16,384` bytes. |
| 500 | `E_INTERNAL` | Unexpected server/database failure. |
| 503 | `E_BUSY` | Max sessions (512) reached or all workers occupied. |
