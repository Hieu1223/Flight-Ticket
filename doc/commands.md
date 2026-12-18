# Flight Ticket Commands

Transports, framing and envelope rules:

- TCP, one JSON object per line (`\n` terminated), UTF-8, max 16384 bytes per line.
- Request: `{type, id, sessionId, data}`. Response: `{id, sessionId, code, data}`.
- A request must carry a client-generated `id`. Each command reply echoes it. A server notification omits `id`. The request may omit `sessionId` for guest commands. REGISTER and LOGIN return a fresh session ID.
- `code` is an integer; 200 means success, failures use the error table at the bottom. `data` can be any JSON data type or null.
- Malformed lines only need logging at the server.

Value conventions:

```text
money           integer VND
timestamps      YYYY-MM-DDTHH:MM:SS±HH:MM
ids             u-…, s-…, FL-…, TX-…
PNR locator     6 uppercase alphanumeric chars, e.g. "ABC123"
ticket number   13 digits, e.g. "9992154378234"
airport codes   IATA, 3 uppercase letters
```

Roles: **guest** (no session), **customer** (logged in), **admin** (staff session).

## Command index

| Type | Role | Purpose |
|---|---|---|
| `REGISTER` | guest | Create account |
| `LOGIN` | guest | Start session, receive rotated `sessionId` |
| `LOGOUT` | customer | Clean socket close (no command) |
| `GET_BALANCE` | customer | Current balance |
| `GET_TRANSACTION_HISTORY` | customer | Ledger entries |
| `LIST_AIRPORTS` | guest | All known airports |
| `SEARCH_FLIGHTS` | guest | List bookable flights (single origin-destination) |
| `GET_FLIGHT` | guest | Flight detail |
| `BOOK_FLIGHT` | customer | Create PNR, charge balance, issue tickets |
| `GET_PNR` | customer | One PNR with its tickets |
| `LIST_PNRS` | customer | PNR history |
| `CANCEL_PNR` | customer | Cancel whole PNR + refund |
| `CANCEL_TICKET` | customer | Refund one passenger's ticket (OPEN coupons) |
| `LIST_TICKETS` | customer | Issued tickets |
| `CREATE_FLIGHT` | admin | Add a scheduled flight with classes/seats |
| `UPDATE_FLIGHT` | admin | Schedule, price, inventory changes |
| `CANCEL_FLIGHT` | admin | Ground a flight, auto-refund affected coupons |

## Shared shapes

```text
Flight      { id, flightNumber, origin, destination, departTime, arriveTime, status, classes: FlightClass[] }
              // one scheduled service = one bookable segment; status: SCHEDULED | BOARDING | DEPARTED | LANDED | CANCELLED
FlightClass { type, seatCount, price }          // type: ECONOMY | BUSINESS | FIRST; price: integer VND, per person, this segment
PNR         { locator, userId, status, passengers: Passenger[], itinerary: OriginDestination[], amount, createdAt }
              // status: PENDING | CONFIRMED | CANCELLED
OriginDestination { direction, segments: Segment[] }   // direction: OUTBOUND | INBOUND
Segment     { seq, flightId, flightNumber, origin, destination, departTime, arriveTime, classType }
              // snapshot of the flight at booking time; seq is global order across the itinerary
Ticket      { ticketNumber, locator, passengerRef, coupons: Coupon[] }
              // ticketNumber: 13 digits; one ticket per passenger
Coupon      { seq, flightNumber, status }       // one per segment; status: OPEN | USED | CANCELLED
Passenger   { ref, fullName, birthDate, idNumber }   // ref assigned P1..Pn in request order
Transaction { transactionId, kind, amount, status, locator, ticketNumber, createdAt }
              // kind: BOOKING | REFUND; ticketNumber set only for per-ticket refunds, else null
Airport     { iataCode, name, city, country }
```

PNRs whose charge is still settling return `status: PENDING`; the ledger charge and the CONFIRMED transition (tickets issued, coupons OPEN) are announced by server push.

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

A clean socket close revokes the session. A socket error preserves the session until its idle timeout. On reconnect, send an authenticated request with the existing session ID to resume it.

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
  "data": 34400000 //balance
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
    "balance": 34400000,
    "transactions": [
      {
        "transactionId": "TX-421bb2994f747ad2",
        "kind": "BOOKING",
        "amount": 65600000,
        "status": "COMPLETED",
        "locator": "ABC123",
        "ticketNumber": null,
        "createdAt": "2026-12-11T15:38:00+07:00"
      }
    ]
  }
}
```

## Push notifications

The server pushes notifications automatically to the authenticated connection. Each notification uses the response envelope with the `id` field omitted entirely.

```json
{
  "sessionId": "s-77e0…",
  "code": 200,
  "data": { "kind": "PNR_CONFIRMED", "locator": "ABC123", "transactionId": "TX-421bb2994f747ad2" }
}
```


Other notification payloads:

```json
{ "kind": "PNR_CANCELLED", "locator": "ABC123", "refundTransactionId": "TX-9f02c7aa13d5e8b4" }
```

```json
{ "kind": "TICKET_CANCELLED", "ticketNumber": "9992154378235", "locator": "ABC123", "refundTransactionId": "TX-2c71de40a9b8f5e3" }
```

```json
{ "kind": "FLIGHT_CANCELLED", "flightId": "FL-3d9a02c7", "flightNumber": "VN310", "locator": "ABC123" }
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
      { "iataCode": "HAN", "name": "Noi Bai International Airport", "city": "Hanoi", "country": "Vietnam" },
      { "iataCode": "NRT", "name": "Narita International Airport", "city": "Tokyo", "country": "Japan" },
      { "iataCode": "SGN", "name": "Tan Son Nhat International Airport", "city": "Ho Chi Minh City", "country": "Vietnam" }
    ]
  }
}
```

## SEARCH_FLIGHTS

Role: guest. Searches one origin-destination at a time; a round trip is two searches (OUTBOUND then INBOUND), then a single `BOOK_FLIGHT` across both picks. Only `SCHEDULED` and `BOARDING` flights are returned. `origin`/`destination` required; the rest optional. A flight is returned only if its class has `seatCount >= passengerCount`.

Request:

```json
{
  "type": "SEARCH_FLIGHTS",
  "id": "c-10",
  "sessionId": null,
  "data": {
    "origin": "HAN",
    "destination": "NRT",
    "departAfter": "2026-12-20T00:00:00+07:00",
    "departBefore": "2026-12-20T23:59:59+07:00",
    "classType": "ECONOMY",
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
        "flightNumber": "VN310",
        "origin": "HAN",
        "destination": "NRT",
        "departTime": "2026-12-20T21:30:00+07:00",
        "arriveTime": "2026-12-21T06:10:00+09:00",
        "status": "SCHEDULED",
        "classes": [
          { "type": "ECONOMY", "seatCount": 132, "price": 16400000 },
          { "type": "BUSINESS", "seatCount": 18, "price": 41000000 }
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

Role: customer. Books one or more segments (one per pick, tagged `direction`) into a single PNR. Each segment is priced at its own class price × passenger count; `amount` is the sum, frozen at booking. Validates `seatCount` on every segment, decrements inventory per segment, charges the balance in one transaction, and issues one ticket per passenger with one OPEN coupon per segment. PNRs start `PENDING` and become `CONFIRMED` when the ledger charge completes.

Request:

```json
{
  "type": "BOOK_FLIGHT",
  "id": "c-12",
  "sessionId": "s-77e0…",
  "data": {
    "segments": [
      { "flightId": "FL-3d9a02c7", "classType": "ECONOMY", "direction": "OUTBOUND" },
      { "flightId": "FL-7f21be04", "classType": "ECONOMY", "direction": "INBOUND" }
    ],
    "passengers": [
      { "fullName": "John Smith", "birthDate": "1990-04-18", "idNumber": "079200001234" },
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
    "pnr": {
      "locator": "ABC123",
      "userId": "u-5684c31060f74af8",
      "status": "PENDING",
      "passengers": [
        { "ref": "P1", "fullName": "John Smith", "birthDate": "1990-04-18", "idNumber": "079200001234" },
        { "ref": "P2", "fullName": "Tran Thi B", "birthDate": "1992-11-02", "idNumber": "079192005678" }
      ],
      "itinerary": [
        {
          "direction": "OUTBOUND",
          "segments": [
            { "seq": 1, "flightId": "FL-3d9a02c7", "flightNumber": "VN310", "origin": "HAN", "destination": "NRT", "departTime": "2026-12-20T21:30:00+07:00", "arriveTime": "2026-12-21T06:10:00+09:00", "classType": "ECONOMY" }
          ]
        },
        {
          "direction": "INBOUND",
          "segments": [
            { "seq": 2, "flightId": "FL-7f21be04", "flightNumber": "VN311", "origin": "NRT", "destination": "HAN", "departTime": "2026-12-30T10:00:00+09:00", "arriveTime": "2026-12-30T15:05:00+07:00", "classType": "ECONOMY" }
          ]
        }
      ],
      "amount": 65600000,
      "createdAt": "2026-12-11T15:38:00+07:00"
    },
    "tickets": [
      {
        "ticketNumber": "9992154378234",
        "locator": "ABC123",
        "passengerRef": "P1",
        "coupons": [
          { "seq": 1, "flightNumber": "VN310", "status": "OPEN" },
          { "seq": 2, "flightNumber": "VN311", "status": "OPEN" }
        ]
      },
      {
        "ticketNumber": "9992154378235",
        "locator": "ABC123",
        "passengerRef": "P2",
        "coupons": [
          { "seq": 1, "flightNumber": "VN310", "status": "OPEN" },
          { "seq": 2, "flightNumber": "VN311", "status": "OPEN" }
        ]
      }
    ],
    "balance": 34400000
  }
}
```

## GET_PNR

Role: customer. Own PNR only.

Request:

```json
{
  "type": "GET_PNR",
  "id": "c-13",
  "sessionId": "s-77e0…",
  "data": { "locator": "ABC123" }
}
```

Response: `data` → `{pnr, tickets}`. `E_PNR_NOT_FOUND` when unknown or owned by another user.

## LIST_PNRS

Role: customer. Newest first; optional `status` filter.

Request:

```json
{
  "type": "LIST_PNRS",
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
  "data": { "pnrs": [ /* PNR[] */ ] }
}
```

## CANCEL_PNR

Role: customer. Allowed while no coupon is `USED`. Refunds the value of all `OPEN` coupons (per policy), sets every OPEN coupon `CANCELLED`, restores one seat per coupon's segment, marks the PNR `CANCELLED`, and pushes a `PNR_CANCELLED` event.

Request:

```json
{
  "type": "CANCEL_PNR",
  "id": "c-15",
  "sessionId": "s-77e0…",
  "data": { "locator": "ABC123" }
}
```

Response:

```json
{
  "id": "c-15",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "pnr": { /* PNR with status CANCELLED, coupons CANCELLED */ },
    "refundTransaction": { "transactionId": "TX-9f02c7aa13d5e8b4", "kind": "REFUND", "amount": 65600000, "status": "COMPLETED", "locator": "ABC123", "ticketNumber": null, "createdAt": "2026-12-12T09:14:00+07:00" },
    "balance": 100000000
  }
}
```

## CANCEL_TICKET

Role: customer. Cancels one passenger's ticket inside an active PNR. Refund = sum of that ticket's `OPEN` coupons at their frozen segment prices (segment price = booked class price); USED coupons are never refundable. The OPEN coupons become `CANCELLED`, one seat is restored per cancelled coupon, the passenger is removed from the PNR, and a `TICKET_CANCELLED` event is pushed. If every ticket in the PNR is cancelled this way, the PNR becomes `CANCELLED`.

Request:

```json
{
  "type": "CANCEL_TICKET",
  "id": "c-17",
  "sessionId": "s-77e0…",
  "data": { "ticketNumber": "9992154378235" }
}
```

Response:

```json
{
  "id": "c-17",
  "sessionId": "s-77e0…",
  "code": 200,
  "data": {
    "ticket": { /* Ticket with all coupons CANCELLED */ },
    "pnr": { /* PNR with reduced amount, P2 removed, status CONFIRMED */ },
    "refundTransaction": { "transactionId": "TX-2c71de40a9b8f5e3", "kind": "REFUND", "amount": 32800000, "status": "COMPLETED", "locator": "ABC123", "ticketNumber": "9992154378235", "createdAt": "2026-12-12T09:14:00+07:00" },
    "balance": 67200000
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

Role: admin. Creates one scheduled service (segment); repeat the call per flight of a round trip.

Request:

```json
{
  "type": "CREATE_FLIGHT",
  "id": "c-20",
  "sessionId": "s-admin…",
  "data": {
    "flightNumber": "VN310",
    "origin": "HAN",
    "destination": "NRT",
    "departTime": "2026-12-20T21:30:00+07:00",
    "arriveTime": "2026-12-21T06:10:00+09:00",
    "classes": [
      { "type": "ECONOMY", "seatCount": 150, "price": 16400000 },
      { "type": "BUSINESS", "seatCount": 24, "price": 41000000 }
    ]
  }
}
```

Response: `data` → the created `Flight` with `status: SCHEDULED` and a new `FL-…` id. Unknown airport codes fail with `E_VALIDATION` (`data.field` names the field).

## UPDATE_FLIGHT

Role: admin. Partial update; only listed fields change. Price changes never rewrite existing PNR amounts or coupon values. Reducing `seatCount` below already-booked seats is rejected.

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

Role: admin. Sets `status: CANCELLED`, and for every PNR holding a segment on this flight: cancels that segment's coupons, refunds their frozen prices, restores no inventory (flight is out of service), and pushes `FLIGHT_CANCELLED` per affected PNR. A PNR whose only remaining OPEN coupons were all on this flight becomes `CANCELLED`. Cannot be undone with `UPDATE_FLIGHT`.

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
    "affectedPnrs": 37,
    "fullyCancelledPnrs": 12,
    "refundedTotal": 492800000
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
| 400 | `E_INVALID_ITINERARY` | Duplicate `direction`, empty segment list, or flight OD does not match the requested route. |
| 401 | `E_NOT_AUTHENTICATED` | No session, or a stale `sessionId`. |
| 401 | `E_BAD_CREDENTIALS` | Login password mismatch. |
| 402 | `E_INSUFFICIENT_BALANCE` | `amount` exceeds balance; nothing charged. |
| 403 | `E_ALREADY_LOGGED_IN` | Guest-only command on an authenticated session. |
| 403 | `E_FORBIDDEN` | Logged in with a role the command does not accept. |
| 404 | `E_FLIGHT_NOT_FOUND` | Unknown `flightId`. |
| 404 | `E_PNR_NOT_FOUND` | Unknown `locator`, or it belongs to another user. |
| 404 | `E_TICKET_NOT_FOUND` | Unknown `ticketNumber`, or it belongs to another user. |
| 409 | `E_USERNAME_TAKEN` | Registration collision, including the reserved name. |
| 409 | `E_SOLD_OUT` | Requested class lacks seats for `passengerCount` on a segment. |
| 409 | `E_FLIGHT_NOT_BOOKABLE` | Flight is `DEPARTED`, `LANDED`, or `CANCELLED`. |
| 409 | `E_PNR_NOT_CANCELLABLE` | A coupon is already `USED`, or the PNR is `CANCELLED`. |
| 409 | `E_TICKET_NOT_CANCELLABLE` | Ticket has no `OPEN` coupons left. |
| 409 | `E_SEAT_REDUCE_INVALID` | New `seatCount` is below already-booked seats. |
| 500 | `E_INTERNAL` | Database or server failure; nothing was charged. |
