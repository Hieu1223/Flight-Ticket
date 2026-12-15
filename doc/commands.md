# Flight Ticket Commands

Transports, framing and envelope rules:

- TCP, one JSON object per line (`\n` terminated), UTF-8, max 16384 bytes per line.
- Request: `{type, id, sessionId, data}`. Response: `{id, sessionId, code, data}`.
- `id` and `sessionId` are optional on the request and echoed back when present. `sessionId` is null until REGISTER or LOGIN, which rotate it, so clients take the `sessionId` from the response.
- `code` is an integer; 200 means success, failures use the error table at the bottom. `data` can be any JSON data type or null.
- Malformed lines only need logging at the server.

Value conventions:

```text
money          integer VND
timestamps     YYYY-MM-DDTHH:MM:SS±HH:MM
ids            u-…, s-…, FL-…, BK-…, TK-…, TX-…
airport codes  IATA, 3 uppercase letters
```

Roles: **guest** (no session), **customer** (logged in), **admin** (staff session).

## Command index

| Type | Role | Purpose |
|---|---|---|
| `REGISTER` | guest | Create account |
| `LOGIN` | guest | Start session, receive rotated `sessionId` |
| `LOGOUT` | customer | Close socket (no command) |
| `GET_BALANCE` | customer | Current balance |
| `GET_TRANSACTION_HISTORY` | customer | Ledger entries |
| `NOTIFICATION_SUB` | customer | Subscribe to an event queue |
| `LIST_AIRPORTS` | guest | All known airports |
| `SEARCH_FLIGHTS` | guest | List bookable flights |
| `GET_FLIGHT` | guest | Flight detail |
| `BOOK_FLIGHT` | customer | Create booking, charge balance, issue tickets |
| `GET_BOOKING` | customer | One booking with its tickets |
| `LIST_BOOKINGS` | customer | Booking history |
| `CANCEL_BOOKING` | customer | Cancel + refund before departure |
| `CANCEL_TICKET` | customer | Refund one passenger's ticket |
| `LIST_TICKETS` | customer | Issued tickets |
| `CREATE_FLIGHT` | admin | Add a flight with legs, classes, seats |
| `UPDATE_FLIGHT` | admin | Schedule, price, inventory changes |
| `CANCEL_FLIGHT` | admin | Ground a flight, auto-refund bookings |

## Shared shapes

```text
Flight      { id, origin, destination, status, classes: FlightClass[], itinerary: FlightLeg[] }
              // status: SCHEDULED | BOARDING | DEPARTED | LANDED | CANCELLED
FlightClass { type, seatCount, price }          // type: ECONOMY | BUSINESS | FIRST; price: integer VND, whole trip
FlightLeg   { origin, destination, departTime, arriveTime, direction }  // direction: OUTBOUND | INBOUND
Booking     { id, userId, flightId, classType, passengers: Passenger[], amount, status, createdAt }
              // status: PENDING | CONFIRMED | CANCELLED
Ticket      { id, bookingId, passenger, flightId, seat, status, createdAt }
              // seat: null until assigned; status: ISSUED | CANCELLED
Passenger   { fullName, birthDate, idNumber }
Transaction { transactionId, kind, amount, status, bookingId, ticketId, createdAt }
              // kind: BOOKING | REFUND; ticketId is set only for per-ticket refunds, else null
Airport     { iataCode, name, city, country }
```

Bookings whose charge is still settling return `status: PENDING`; the ledger charge and the CONFIRMED transition are announced on the `BackLog` notification queue.

---

## REGISTER

Role: guest. New accounts start with a welcome balance. Rotates `sessionId`.

Request:

```json
{
  "type": "REGISTER",
  "id": "c-1",
  "sessionId": null,
  "data": {
    "username": "wire_traveler",
    "password": "secretpw",
    "email": "traveler@example.com"
  }
}
```

Response:

```json
{
  "id": "c-1",
  "sessionId": "s-41ab…",
  "code": 200,
  "data": {
    "userId": "u-5684c31060f74af8",
    "username": "wire_traveler",
    "balance": 100000000
  }
}
```

## LOGIN

Role: guest. Rotates `sessionId`.

Request:

```json
{
  "type": "LOGIN",
  "id": "c-2",
  "sessionId": null,
  "data": {
    "username": "wire_traveler",
    "password": "secretpw"
  }
}
```

Response:

```json
{
  "id": "c-2",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "userId": "u-5684c31060f74af8",
    "username": "wire_traveler",
    "balance": 100000000
  }
}
```

## LOGOUT

No command; the client closes the socket.

## GET_BALANCE

Role: customer.

Request:

```json
{
  "type": "GET_BALANCE",
  "id": "c-8",
  "sessionId": "s-77e0…",
  "data": null
}
```

Response:

```json
{
  "id": "c-8",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": 67200000 //balance
}
```

## GET_TRANSACTION_HISTORY

Role: customer. The ledger keeps the amount actually charged at booking time.

Request:

```json
{
  "type": "GET_TRANSACTION_HISTORY",
  "id": "c-9",
  "sessionId": "s-77e0…",
  "data": null
}
```

Response:

```json
{
  "id": "c-9",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "balance": 67200000,
    "transactions": [
      {
        "transactionId": "TX-421bb2994f747ad2",
        "kind": "BOOKING",
        "amount": 32800000,
        "status": "COMPLETED",
        "bookingId": "BK-84cf61e9c6ef1319",
        "createdAt": "2026-12-11T15:38:00+07:00"
      }
    ]
  }
}
```

## NOTIFICATION_SUB

Role: customer. `data` names the queue; events stream back as responses routed to the same request `id`. Current queues: `BackLog` (booking/charge/refund/flight-cancel events for this user).

Request:

```json
{
  "type": "NOTIFICATION_SUB",
  "id": "c-3",
  "sessionId": "s-77e0…",
  "data": "BackLog"
}
```

ACK:

```json
{
  "id": "c-3",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": null
}
```

5s later...

```json
{
  "id": "c-3",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": { "kind": "BOOKING_CONFIRMED", "bookingId": "BK-84cf61e9c6ef1319", "transactionId": "TX-421bb2994f747ad2" }
}
```

Other `BackLog` event payloads:

```json
{ "kind": "BOOKING_CANCELLED", "bookingId": "BK-84cf61e9c6ef1319", "refundTransactionId": "TX-9f02c7aa13d5e8b4" }
```

```json
{ "kind": "TICKET_CANCELLED", "ticketId": "TK-55ee66ff77aa88bb", "bookingId": "BK-84cf61e9c6ef1319", "refundTransactionId": "TX-2c71de40a9b8f5e3" }
```

```json
{ "kind": "FLIGHT_CANCELLED", "flightId": "FL-3d9a02c7", "bookingId": "BK-84cf61e9c6ef1319" }
```

---

## LIST_AIRPORTS

Role: guest. The full airport catalogue; clients use it to populate origin/destination pickers for search.

Request:

```json
{
  "type": "LIST_AIRPORTS",
  "id": "c-4",
  "sessionId": null,
  "data": null
}
```

Response:

```json
{
  "id": "c-4",
  "sessionId": null,
  "code": 200,
  "data": {
    "airports": [
      { "iataCode": "SGN", "name": "Tan Son Nhat International Airport", "city": "Ho Chi Minh City", "country": "Vietnam" },
      { "iataCode": "NRT", "name": "Narita International Airport", "city": "Tokyo", "country": "Japan" },
      { "iataCode": "DAD", "name": "Da Nang International Airport", "city": "Da Nang", "country": "Vietnam" }
    ]
  }
}
```

## SEARCH_FLIGHTS

Role: guest. Only `SCHEDULED` and `BOARDING` flights are returned. `origin`/`destination` required; the rest optional. Results include a flight only if every class has `seatCount >= passengerCount`.

Request:

```json
{
  "type": "SEARCH_FLIGHTS",
  "id": "c-10",
  "sessionId": null,
  "data": {
    "origin": "SGN",
    "destination": "NRT",
    "departAfter": "2026-12-20T00:00:00+07:00",
    "departBefore": "2026-12-22T23:59:59+07:00",
    "passengerCount": 2
  }
}
```

Response:

```json
{
  "id": "c-10",
  "sessionId": null,
  "code": 200,
  "data": {
    "flights": [
      {
        "id": "FL-3d9a02c7",
        "origin": "SGN",
        "destination": "NRT",
        "status": "SCHEDULED",
        "classes": [
          { "type": "ECONOMY", "seatCount": 132, "price": 16400000 },
          { "type": "BUSINESS", "seatCount": 18, "price": 41000000 }
        ],
        "itinerary": [
          { "origin": "SGN", "destination": "NRT", "departTime": "2026-12-20T21:30:00+07:00", "arriveTime": "2026-12-21T06:10:00+09:00", "direction": "OUTBOUND" },
          { "origin": "NRT", "destination": "SGN", "departTime": "2026-12-28T10:00:00+09:00", "arriveTime": "2026-12-28T15:05:00+07:00", "direction": "INBOUND" }
        ]
      }
    ]
  }
}
```

## GET_FLIGHT

Role: guest.

Request:

```json
{
  "type": "GET_FLIGHT",
  "id": "c-11",
  "sessionId": null,
  "data": { "flightId": "FL-3d9a02c7" }
}
```

Response: `data` → one full `Flight` object. `E_FLIGHT_NOT_FOUND` when the id is unknown.

## BOOK_FLIGHT

Role: customer. One booking per flight per call, priced at the whole-trip class price × passenger count. Validates `seatCount` across every class, decrements inventory for every leg, charges the balance, and freezes `amount`. Bookings start `PENDING` and become `CONFIRMED` when the ledger charge completes.

Request:

```json
{
  "type": "BOOK_FLIGHT",
  "id": "c-12",
  "sessionId": "s-77e0…",
  "data": {
    "flightId": "FL-3d9a02c7",
    "classType": "ECONOMY",
    "passengers": [
      { "fullName": "Nguyen Van A", "birthDate": "1990-04-18", "idNumber": "079200001234" },
      { "fullName": "Tran Thi B", "birthDate": "1992-11-02", "idNumber": "079192005678" }
    ]
  }
}
```

Response:

```json
{
  "id": "c-12",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "booking": {
      "id": "BK-84cf61e9c6ef1319",
      "userId": "u-5684c31060f74af8",
      "flightId": "FL-3d9a02c7",
      "classType": "ECONOMY",
      "passengers": [
        { "fullName": "Nguyen Van A", "birthDate": "1990-04-18", "idNumber": "079200001234" },
        { "fullName": "Tran Thi B", "birthDate": "1992-11-02", "idNumber": "079192005678" }
      ],
      "amount": 32800000,
      "status": "PENDING",
      "createdAt": "2026-12-11T15:38:00+07:00"
    },
    "tickets": [
      { "id": "TK-11aa22bb33cc44dd", "bookingId": "BK-84cf61e9c6ef1319", "passenger": { "fullName": "Nguyen Van A", "birthDate": "1990-04-18", "idNumber": "079200001234" }, "flightId": "FL-3d9a02c7", "seat": null, "status": "ISSUED", "createdAt": "2026-12-11T15:38:00+07:00" },
      { "id": "TK-55ee66ff77aa88bb", "bookingId": "BK-84cf61e9c6ef1319", "passenger": { "fullName": "Tran Thi B", "birthDate": "1992-11-02", "idNumber": "079192005678" }, "flightId": "FL-3d9a02c7", "seat": null, "status": "ISSUED", "createdAt": "2026-12-11T15:38:00+07:00" }
    ],
    "balance": 67200000
  }
}
```

## GET_BOOKING

Role: customer. Own booking only.

Request:

```json
{
  "type": "GET_BOOKING",
  "id": "c-13",
  "sessionId": "s-77e0…",
  "data": { "bookingId": "BK-84cf61e9c6ef1319" }
}
```

Response: `data` → `{booking, tickets}`. `E_BOOKING_NOT_FOUND` when unknown or owned by another user.

## LIST_BOOKINGS

Role: customer. Newest first; optional `status` filter.

Request:

```json
{
  "type": "LIST_BOOKINGS",
  "id": "c-14",
  "sessionId": "s-77e0…",
  "data": { "status": "CONFIRMED" }
}
```

Response:

```json
{
  "id": "c-14",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": { "bookings": [ /* Booking[] */ ] }
}
```

## CANCEL_BOOKING

Role: customer. Allowed while no leg has departed and status is `PENDING` or `CONFIRMED`. Full refund at the frozen `amount` (per policy), tickets become `CANCELLED`, seats are restored, and a `BOOKING_CANCELLED` event is pushed.

Request:

```json
{
  "type": "CANCEL_BOOKING",
  "id": "c-15",
  "sessionId": "s-77e0…",
  "data": { "bookingId": "BK-84cf61e9c6ef1319" }
}
```

Response:

```json
{
  "id": "c-15",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "booking": { /* Booking with status CANCELLED */ },
    "refundTransaction": { "transactionId": "TX-9f02c7aa13d5e8b4", "kind": "REFUND", "amount": 32800000, "status": "COMPLETED", "bookingId": "BK-84cf61e9c6ef1319", "createdAt": "2026-12-12T09:14:00+07:00" },
    "balance": 100000000
  }
}
```

## CANCEL_TICKET

Role: customer. Cancels one passenger's ticket inside an active booking. Refund amount is the ticket's share of the frozen booking price: per-person price = `booking.amount ÷ passenger count` at booking time. The ticket becomes `CANCELLED`, one seat is restored to the class, the booking's `amount` and passenger list shrink, and a `TICKET_CANCELLED` event is pushed. Allowed while no leg has departed; if every ticket in the booking is cancelled this way, the booking becomes `CANCELLED`. Use CANCEL_BOOKING to refund the whole booking in one call.

Request:

```json
{
  "type": "CANCEL_TICKET",
  "id": "c-17",
  "sessionId": "s-77e0…",
  "data": { "ticketId": "TK-55ee66ff77aa88bb" }
}
```

Response:

```json
{
  "id": "c-17",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "ticket": { /* Ticket with status CANCELLED */ },
    "booking": { /* Booking with reduced amount, passenger removed, status CONFIRMED */ },
    "refundTransaction": { "transactionId": "TX-2c71de40a9b8f5e3", "kind": "REFUND", "amount": 16400000, "status": "COMPLETED", "bookingId": "BK-84cf61e9c6ef1319", "ticketId": "TK-55ee66ff77aa88bb", "createdAt": "2026-12-12T09:14:00+07:00" },
    "balance": 83600000
  }
}
```

## LIST_TICKETS

Role: customer. Own tickets only.

Request:

```json
{
  "type": "LIST_TICKETS",
  "id": "c-16",
  "sessionId": "s-77e0…",
  "data": null
}
```

Response: `data` → `{tickets: Ticket[]}`.

---

## CREATE_FLIGHT

Role: admin. Legs must chain (each leg's destination is the next leg's origin) and cover both `OUTBOUND` and `INBOUND`.

Request:

```json
{
  "type": "CREATE_FLIGHT",
  "id": "c-20",
  "sessionId": "s-admin…",
  "data": {
    "origin": "SGN",
    "destination": "NRT",
    "itinerary": [
      { "origin": "SGN", "destination": "NRT", "departTime": "2026-12-20T21:30:00+07:00", "arriveTime": "2026-12-21T06:10:00+09:00", "direction": "OUTBOUND" },
      { "origin": "NRT", "destination": "SGN", "departTime": "2026-12-28T10:00:00+09:00", "arriveTime": "2026-12-28T15:05:00+07:00", "direction": "INBOUND" }
    ],
    "classes": [
      { "type": "ECONOMY", "seatCount": 150, "price": 16400000 },
      { "type": "BUSINESS", "seatCount": 24, "price": 41000000 }
    ]
  }
}
```

Response: `data` → the created `Flight` with `status: SCHEDULED` and a new `FL-…` id. Unknown airport codes fail with `E_VALIDATION` (`data.field` names the field).

## UPDATE_FLIGHT

Role: admin. Partial update; only listed fields change. Price changes never rewrite existing booking `amount`s. Reducing `seatCount` below already-booked seats is rejected.

Request:

```json
{
  "type": "UPDATE_FLIGHT",
  "id": "c-21",
  "sessionId": "s-admin…",
  "data": {
    "flightId": "FL-3d9a02c7",
    "status": "BOARDING",
    "classes": [
      { "type": "ECONOMY", "seatCount": 120, "price": 17900000 }
    ]
  }
}
```

Response: `data` → the updated `Flight`.

## CANCEL_FLIGHT

Role: admin. Sets `status: CANCELLED`, cancels every `PENDING`/`CONFIRMED` booking, refunds each frozen `amount`, and pushes `FLIGHT_CANCELLED` events. Cannot be undone with `UPDATE_FLIGHT`.

Request:

```json
{
  "type": "CANCEL_FLIGHT",
  "id": "c-22",
  "sessionId": "s-admin…",
  "data": { "flightId": "FL-3d9a02c7", "reason": "crew unavailable" }
}
```

Response:

```json
{
  "id": "c-22",
  "sessionId": "s-admin…",
  "code": 200,
  "data": {
    "flightId": "FL-3d9a02c7",
    "cancelledBookings": 37,
    "refundedTotal": 987600000
  }
}
```

---

## Errors

Errors use the response shape with a non-200 `code`; `data` carries details when available.

| Code | Name | Meaning |
|---|---|---|
| 400 | `E_VALIDATION` | A field is missing, malformed or unknown; `data.field` names it. |
| 400 | `E_BAD_JSON` | The line is not valid JSON. |
| 400 | `E_UNKNOWN_TYPE` | No mux entry for `type`. |
| 401 | `E_NOT_AUTHENTICATED` | No session, or a stale `sessionId`. |
| 401 | `E_BAD_CREDENTIALS` | Login password mismatch. |
| 402 | `E_INSUFFICIENT_BALANCE` | `amount` exceeds balance; nothing charged. |
| 403 | `E_ALREADY_LOGGED_IN` | Guest-only command on an authenticated session. |
| 403 | `E_FORBIDDEN` | Logged in with a role the command does not accept. |
| 404 | `E_FLIGHT_NOT_FOUND` | Unknown `flightId`. |
| 404 | `E_BOOKING_NOT_FOUND` | Unknown `bookingId`, or it belongs to another user. |
| 404 | `E_TICKET_NOT_FOUND` | Unknown `ticketId`, or it belongs to another user. |
| 409 | `E_USERNAME_TAKEN` | Registration collision, including the reserved name. |
| 409 | `E_SOLD_OUT` | Requested class lacks seats for `passengerCount`. |
| 409 | `E_FLIGHT_NOT_BOOKABLE` | Flight is `DEPARTED`, `LANDED`, or `CANCELLED`. |
| 409 | `E_BOOKING_NOT_CANCELLABLE` | A leg already departed, or booking is already `CANCELLED`. |
| 409 | `E_TICKET_NOT_CANCELLABLE` | Ticket is not `ISSUED`, or a leg already departed. |
| 409 | `E_SEAT_REDUCE_INVALID` | New `seatCount` is below already-booked seats. |
| 500 | `E_INTERNAL` | Database or server failure; nothing was charged. |

`E_INVALID_ITINERARY` (400) covers legs that do not chain or miss `OUTBOUND`/`INBOUND`.
