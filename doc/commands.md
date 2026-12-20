# Flight Ticket Commands

[protocol.md](protocol.md) defines framing, envelopes, session lifecycle, replay, and pagination. [flight_req.md](flight_req.md) defines booking, itinerary, ticket, and refund rules. Each command shows its full request and response envelope. Examples are independent. Clients use their actual session ID, request ID, and last processed sequence.

## Command inventory

### Session and transport

| Command | Actor | Purpose |
|---|---|---|
| `CONNECT` | Any client | Create a guest session or resume an existing session. |
| `REGISTER` | Guest | Create an account and authenticate the current session. |
| `LOGIN` | Guest | Authenticate the current session. |
| `KEEPALIVE` | Connected client | Acknowledge processed frames and renew the session idle timeout. |

### Flight discovery

| Command | Actor | Purpose |
|---|---|---|
| `LIST_AIRPORTS` | Any connected user, including guests | List airports for origin and destination selection. |
| `SEARCH_FLIGHTS` | Any connected user, including guests | Find flights using multiple filter objects in one request. |
| `GET_FLIGHT` | Any connected user, including guests | Read full records for a list of flight IDs, including ordered legs and classes. |

### Booking, tickets, and account

| Command | Actor | Purpose |
|---|---|---|
| `BOOK_FLIGHT` | Customer | Purchase a booking of type ONEWAY or RETURN and issue one ticket per passenger per booked flight. |
| `GET_BOOKING` | Customer | Read an owned booking and its tickets. |
| `LIST_BOOKINGS` | Customer | List previews of owned bookings. |
| `LIST_TICKETS` | Customer | List owned tickets, including historical statuses. |
| `CANCEL_TICKET` | Customer | Cancel one eligible open ticket and apply the refund policy. |
| `GET_BALANCE` | Customer | Read the available balance. |
| `GET_TRANSACTION_HISTORY` | Customer | List charges and refunds. |
| `NOTIFICATION_SUB` | Customer | Stream stored and live flight changes on one request. |

### Flight administration and boarding

| Command | Actor | Purpose |
|---|---|---|
| `CREATE_FLIGHT` | Admin | Create a scheduled flight with ordered legs, class prices, and available seats. |
| `UPDATE_FLIGHT` | Admin | Update a flight's schedule, status, or class inventory. |
| `CANCEL_FLIGHT` | Admin | Cancel a flight and refund its affected open tickets. |
| `BOARD_TICKET` | Boarding staff | Validate a passenger's ticket for the scheduled flight and record boarding. |

## Session and notification commands

### CONNECT

Send CONNECT as the first request on each socket. The response is a connection-control frame and omits `seq`. An orderly close logs the user out.

**New session request**

```json
{
  "type": "CONNECT",
  "requestId": "c-1",
  "lastProcessedSeq": 0
}
```

**New session response**

```json
{
  "requestId": "c-1",
  "sessionId": "s-77e0",
  "code": 200,
  "maxOutstandingCommands": 16
}
```

**Resume request after a socket error**

```json
{
  "type": "CONNECT",
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 12
}
```

**Resume response**

```json
{
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "code": 200,
  "maxOutstandingCommands": 16
}
```

The server sends the resume response before replaying remaining frames.

### REGISTER

Creates an account and authenticates the guest session created by CONNECT.

**Request**

```json
{
  "type": "REGISTER",
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 0,
  "username": "wire_traveler",
  "password": "secretpw",
  "email": "traveler@example.com"
}
```

**Response**

```json
{
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "userId": "u-5684c31060f74af8",
  "username": "wire_traveler",
  "balance": 100000000
}
```

### LOGIN

Authenticates the guest session. The session ID stays the same.

**Request**

```json
{
  "type": "LOGIN",
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 0,
  "username": "wire_traveler",
  "password": "secretpw"
}
```

**Response**

```json
{
  "requestId": "c-2",
  "sessionId": "s-77e0",
  "seq": 1,
  "code": 200,
  "userId": "u-5684c31060f74af8",
  "username": "wire_traveler",
  "balance": 100000000
}
```

### KEEPALIVE

**Request**

```json
{
  "type": "KEEPALIVE",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 14
}
```

**Response**

KEEPALIVE sends no response frame. A valid request renews the session idle timeout and acknowledges frames through `lastProcessedSeq`.

### NOTIFICATION_SUB

One authenticated request opens one stream. The server registers the listener, sends the user's complete stored flight-change history, and then sends live flight changes. Each subscribed session receives its own copy. Resume retains the existing subscription.

**Request**

```json
{
  "type": "NOTIFICATION_SUB",
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 9
}
```

**Response acknowledgment**

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 10,
  "code": 200
}
```

**Response event**

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 11,
  "code": 200,
  "event": "FLIGHT_CHANGED",
  "flightId": "FL-3d9a02c7",
  "status": "CANCELLED"
}
```

Stored and live event frames have this same shape. Each frame gets its own session sequence and echoes the original subscription request ID.

## Result shapes and pagination

Command inputs and reply values are root JSON fields alongside the protocol envelope. The commands use the [domain entity fields](flight_req.md#entities). A single-flight reply puts the Flight fields at the root and uses `flightId` for the flight's ID, leaving `requestId` for request correlation. A ticket identifies its booked flight by `bookedFlightPosition` within its booking. Use `flightId` to identify a scheduled flight. Published `flightNumber` values may repeat.

LIST_AIRPORTS, SEARCH_FLIGHTS, GET_TRANSACTION_HISTORY, GET_BOOKING, LIST_BOOKINGS, and LIST_TICKETS accept optional `offset` and `limit`. Replies echo the applied values. Continue with the same filters, advancing `offset` by the number of items returned. An empty page ends the traversal. For list commands ordered by time, ties are broken by the entity's unique identifier. See [pagination](protocol.md#pagination) for defaults and the frame-size constraint.

## LIST_AIRPORTS

Returns `{airports: Airport[], offset, limit}`, ordered by IATA code. Clients filter the results for origin and destination selection.

**Request**

```json
{
  "type": "LIST_AIRPORTS",
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 3,
  "offset": 0, "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "seq": 4,
  "code": 200,
  "airports": [
    {
      "iataCode": "HAN",
      "name": "Noi Bai International Airport",
      "city": "Hanoi",
      "country": "Vietnam"
    }
  ],
  "offset": 0, "limit": 1
}
```

**Next page request**

The first page returned one airport at offset 0. Request offset 1 with the same limit.

```json
{
  "type": "LIST_AIRPORTS",
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 4,
  "offset": 1, "limit": 1
}
```

**Next page response**

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 5,
  "code": 200,
  "airports": [
    {
      "iataCode": "NRT",
      "name": "Narita International Airport",
      "city": "Tokyo",
      "country": "Japan"
    }
  ],
  "offset": 1,
  "limit": 1
}
```

## SEARCH_FLIGHTS

Returns `{flights: FlightPreview[], offset, limit}`, ordered by departure time with flight ID as an internal tie-breaker. Each preview contains exactly `destination`, `flightNumber`, `origin`, `departTime`, `arriveTime`, and `classes`. The request contains a nonempty `filters` array. Each filter object requires `origin` and `destination`. A flight must match all fields in at least one filter object. The server combines the matches, removes duplicates by scheduled flight ID, and sorts before applying the request's `offset` and `limit`. Results are SCHEDULED or BOARDING flights that can be sold.

| Field in each filter object | Match |
|---|---|
| `origin`, `destination` | Required airport codes for the route. |
| `departAfter`, `departBefore` | Lower and upper bounds for departure time. Supply either or both. |
| `airline` | Airline designator in the published flight number, such as VN. |
| `classType` | Flight has the selected class. |
| `passengerCount` | The selected class has enough available seats. If no class filter is supplied, at least one class must have enough seats for the whole party. |

Include one filter object for each route you want to search. Set OUTBOUND or RETURN on the flight picks when booking.

**Request**

```json
{
  "type": "SEARCH_FLIGHTS",
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 4,
  "filters": [
    {
      "origin": "HAN",
      "destination": "NRT",
      "airline": "VN",
      "departAfter": "2026-12-20T00:00:00+07:00",
      "departBefore": "2026-12-21T00:00:00+07:00",
      "classType": "ECONOMY",
      "passengerCount": 2
    },
    {
      "origin": "NRT",
      "destination": "HAN",
      "airline": "VN",
      "departAfter": "2026-12-28T00:00:00+09:00",
      "departBefore": "2026-12-29T00:00:00+09:00",
      "classType": "ECONOMY",
      "passengerCount": 2
    }
  ],
  "offset": 0,
  "limit": 2
}
```

**Response**

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 5,
  "code": 200,
  "flights": [
    {
      "destination": "NRT",
      "flightNumber": "VN310",
      "origin": "HAN",
      "departTime": "2026-12-20T21:30:00+07:00",
      "arriveTime": "2026-12-21T06:10:00+09:00",
      "classes": [
        {
          "type": "ECONOMY",
          "seatCount": 150,
          "price": 16400000
        }
      ]
    },
    {
      "destination": "HAN",
      "flightNumber": "VN311",
      "origin": "NRT",
      "departTime": "2026-12-28T10:15:00+09:00",
      "arriveTime": "2026-12-28T14:10:00+07:00",
      "classes": [
        {
          "type": "ECONOMY",
          "seatCount": 140,
          "price": 15600000
        }
      ]
    }
  ],
  "offset": 0,
  "limit": 2
}
```

## GET_FLIGHT

Accepts a nonempty `flightIds` array and returns `{flights: Flight[]}` in request order. Each record contains the full flight, including its ordered legs and classes. The flight record's `id` identifies the scheduled flight. The reply's root `requestId` echoes the request ID.

If any requested flight ID is unknown, the command returns E_FLIGHT_NOT_FOUND. The complete reply must fit one protocol frame.

**Request**

```json
{
  "type": "GET_FLIGHT",
  "requestId": "c-6",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 5,
  "flightIds": [
    "FL-3d9a02c7",
    "FL-68b27e10"
  ]
}
```

**Response**

```json
{
  "requestId": "c-6",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 200,
  "flights": [
    {
      "id": "FL-3d9a02c7",
      "flightNumber": "VN310",
      "origin": "HAN",
      "destination": "NRT",
      "departTime": "2026-12-20T21:30:00+07:00",
      "arriveTime": "2026-12-21T06:10:00+09:00",
      "status": "SCHEDULED",
      "legs": [
        {
          "position": 1,
          "origin": "HAN",
          "destination": "NRT",
          "departTime": "2026-12-20T21:30:00+07:00",
          "arriveTime": "2026-12-21T06:10:00+09:00"
        }
      ],
      "classes": [
        {
          "type": "ECONOMY",
          "seatCount": 150,
          "price": 16400000
        }
      ]
    },
    {
      "id": "FL-68b27e10",
      "flightNumber": "VN311",
      "origin": "NRT",
      "destination": "HAN",
      "departTime": "2026-12-28T10:15:00+09:00",
      "arriveTime": "2026-12-28T14:10:00+07:00",
      "status": "SCHEDULED",
      "legs": [
        {
          "position": 1,
          "origin": "NRT",
          "destination": "HAN",
          "departTime": "2026-12-28T10:15:00+09:00",
          "arriveTime": "2026-12-28T14:10:00+07:00"
        }
      ],
      "classes": [
        {
          "type": "ECONOMY",
          "seatCount": 140,
          "price": 15600000
        }
      ]
    }
  ]
}
```

## GET_BALANCE

Returns the customer's available balance in VND.

**Request**

```json
{
  "type": "GET_BALANCE",
  "requestId": "c-3",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 1
}
```

**Response**

```json
{
  "requestId": "c-3",
  "sessionId": "s-77e0",
  "seq": 2,
  "code": 200,
  "balance": 67200000
}
```

## GET_TRANSACTION_HISTORY

Returns the balance and ledger entries, newest first with transaction ID as the tie-breaker. The request supports pagination.

**Request**

```json
{
  "type": "GET_TRANSACTION_HISTORY",
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 2,
  "offset": 0, "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "seq": 3,
  "code": 200,
  "balance": 67200000,
  "transactions": [
    {
      "transactionId": "TX-421bb2994f747ad2",
      "kind": "BOOKING",
      "amount": 32800000,
      "status": "COMPLETED",
      "bookingId": "ABC123",
      "ticketNumber": null,
      "createdAt": "2026-12-11T15:38:00+07:00"
    }
  ],
  "offset": 0, "limit": 1
}
```

## BOOK_FLIGHT

Accepts `bookingType`, ordered flight picks, passengers, and a customer-scoped idempotency key. Each pick identifies a scheduled flight, direction, and class. ONEWAY picks are OUTBOUND. RETURN bookings have all OUTBOUND picks first, followed by RETURN picks. A direction can contain multiple connecting flights.

The server reserves one seat per passenger in the selected class of each booked flight. It freezes the prices, charges once, and issues one OPEN ticket for every passenger and booked-flight pair. A failed purchase leaves no charge, issued tickets, or unreleased seat reservations. A successful purchase reply includes the root-level fields `status` (CONFIRMED), `balance` (the balance after the charge), and `transaction` (the booking charge summary containing only its `amount` and `status`). Use LIST_BOOKINGS, GET_BOOKING, or LIST_TICKETS to retrieve purchase details. PENDING is an internal purchase state in this command contract. An identical retry returns the original purchase result or error once it is available. Reusing the key with different purchase details returns E_IDEMPOTENCY_CONFLICT. The retry's request ID can differ from the original.

**Request**

```json
{
  "type": "BOOK_FLIGHT",
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 6,
  "idempotencyKey": "purchase-4cf21",
  "bookingType": "ONEWAY",
  "flights": [
    {
      "flightId": "FL-3d9a02c7",
      "direction": "OUTBOUND",
      "classType": "ECONOMY"
    }
  ],
  "passengers": [
    {
      "fullName": "John Smith",
      "birthDate": "1990-04-18",
      "idNumber": "079200001234"
    },
    {
      "fullName": "Jane Smith",
      "birthDate": "1992-06-12",
      "idNumber": "079200005678"
    }
  ]
}
```

**Response**

```json
{
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 7,
  "code": 200,
  "status": "CONFIRMED",
  "balance": 67200000,
  "transaction": {
    "amount": 32800000,
    "status": "COMPLETED"
  }
}
```

## GET_BOOKING

Returns the customer's own `{booking, tickets, offset, limit}`. The booking is returned in full, and its tickets may be paginated with `offset` and `limit`. Tickets are ordered by booked-flight position and ticket number. Unknown or unowned bookings return E_BOOKING_NOT_FOUND.

**Request**

```json
{
  "type": "GET_BOOKING",
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 7,
  "bookingId": "ABC123",
  "offset": 0, "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "seq": 8,
  "code": 200,
  "booking": {
    "bookingId": "ABC123",
    "userId": "u-5684c31060f74af8",
    "type": "ONEWAY",
    "status": "CONFIRMED",
    "flights": [
      {
        "position": 1,
        "flightId": "FL-3d9a02c7",
        "direction": "OUTBOUND",
        "classType": "ECONOMY",
        "unitPrice": 16400000,
        "itinerary": {
          "flightNumber": "VN310",
          "origin": "HAN",
          "destination": "NRT",
          "departTime": "2026-12-20T21:30:00+07:00",
          "arriveTime": "2026-12-21T06:10:00+09:00",
          "legs": [
            {
              "position": 1,
              "origin": "HAN",
              "destination": "NRT",
              "departTime": "2026-12-20T21:30:00+07:00",
              "arriveTime": "2026-12-21T06:10:00+09:00"
            }
          ]
        }
      }
    ],
    "passengers": [
      {
        "ref": "P1",
        "fullName": "John Smith",
        "birthDate": "1990-04-18",
        "idNumber": "079200001234"
      }
    ],
    "originalTotal": 16400000,
    "createdAt": "2026-12-18T10:00:00+07:00"
  },
  "tickets": [
    {
      "ticketNumber": "9992154378234",
      "bookingId": "ABC123",
      "passengerRef": "P1",
      "bookedFlightPosition": 1,
      "issuedAt": "2026-12-18T10:00:00+07:00",
      "status": "OPEN"
    }
  ],
  "offset": 0, "limit": 1
}
```

## LIST_BOOKINGS

Returns `{bookings: BookingPreview[], offset, limit}`, ordered newest first with booking ID as an internal tie-breaker. Each preview contains exactly `bookingId`, `type`, `status`, `passengerCount`, `createdAt`, `origin`, and `destination`. The route runs from the first outbound flight's origin to the last outbound flight's destination, including for return bookings. An optional `status` filters results to CONFIRMED or CANCELLED bookings.

**Request**

```json
{
  "type": "LIST_BOOKINGS",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 8,
  "status": "CONFIRMED",
  "offset": 0, "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "seq": 9,
  "code": 200,
  "bookings": [
    {
      "bookingId": "ABC123",
      "type": "ONEWAY",
      "status": "CONFIRMED",
      "passengerCount": 1,
      "createdAt": "2026-12-18T10:00:00+07:00",
      "origin": "HAN",
      "destination": "NRT"
    }
  ],
  "offset": 0,
  "limit": 1
}
```

## CANCEL_TICKET

Cancels a single eligible OPEN ticket owned by the customer. It applies the refund policy to the ticket's frozen booked-flight price and restores one seat if the flight remains in service. It retains the passenger, booked flight, and original total in the booking history. Other tickets are unaffected. The booking becomes CANCELLED when all its tickets are cancelled. A repeated or concurrent cancellation cannot refund or restore inventory twice.

The reply contains `{ticket, booking, refundTransaction, balance}`. The refund transaction is null if there is no refund. A used or expired ticket is ineligible.

**Request**

```json
{
  "type": "CANCEL_TICKET",
  "requestId": "c-10",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 9,
  "ticketNumber": "9992154378234"
}
```

**Response**

```json
{
  "requestId": "c-10",
  "sessionId": "s-77e0",
  "seq": 10,
  "code": 200,
  "ticket": {
    "ticketNumber": "9992154378234",
    "bookingId": "ABC123",
    "passengerRef": "P1",
    "bookedFlightPosition": 1,
    "issuedAt": "2026-12-18T10:00:00+07:00",
    "status": "CANCELLED"
  },
  "booking": {
    "bookingId": "ABC123",
    "userId": "u-5684c31060f74af8",
    "type": "ONEWAY",
    "status": "CANCELLED",
    "flights": [
      {
        "position": 1,
        "flightId": "FL-3d9a02c7",
        "direction": "OUTBOUND",
        "classType": "ECONOMY",
        "unitPrice": 16400000,
        "itinerary": {
          "flightNumber": "VN310",
          "origin": "HAN",
          "destination": "NRT",
          "departTime": "2026-12-20T21:30:00+07:00",
          "arriveTime": "2026-12-21T06:10:00+09:00",
          "legs": [
            {
              "position": 1,
              "origin": "HAN",
              "destination": "NRT",
              "departTime": "2026-12-20T21:30:00+07:00",
              "arriveTime": "2026-12-21T06:10:00+09:00"
            }
          ]
        }
      }
    ],
    "passengers": [
      {
        "ref": "P1",
        "fullName": "John Smith",
        "birthDate": "1990-04-18",
        "idNumber": "079200001234"
      }
    ],
    "originalTotal": 16400000,
    "createdAt": "2026-12-18T10:00:00+07:00"
  },
  "refundTransaction": {
    "transactionId": "TX-92f8b146",
    "kind": "REFUND",
    "amount": 16400000,
    "status": "COMPLETED",
    "bookingId": "ABC123",
    "ticketNumber": "9992154378234",
    "createdAt": "2026-12-18T10:10:00+07:00"
  },
  "balance": 100000000
}
```

## LIST_TICKETS

Returns `{tickets: Ticket[], offset, limit}` for the customer, ordered newest first with ticket number as the tie-breaker. Includes historical ticket statuses.

**Request**

```json
{
  "type": "LIST_TICKETS",
  "requestId": "c-11",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 10,
  "offset": 0, "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-11",
  "sessionId": "s-77e0",
  "seq": 11,
  "code": 200,
  "tickets": [
    {
      "ticketNumber": "9992154378234",
      "bookingId": "ABC123",
      "passengerRef": "P1",
      "bookedFlightPosition": 1,
      "issuedAt": "2026-12-18T10:00:00+07:00",
      "status": "CANCELLED"
    }
  ],
  "offset": 0, "limit": 1
}
```

## BOARD_TICKET

Validates an OPEN ticket against its booked flight and the passenger's presented identification while the flight accepts boarding. On success, marks the ticket USED and returns `{ticket}`. Use the scheduled `flightId` for this check. Boarding permissions follow the service's staff authorization rules.

**Request**

```json
{
  "type": "BOARD_TICKET",
  "requestId": "b-2",
  "sessionId": "s-staff",
  "lastProcessedSeq": 1,
  "ticketNumber": "9992154378234",
  "flightId": "FL-3d9a02c7",
  "idNumber": "079200001234"
}
```

**Response**

```json
{
  "requestId": "b-2",
  "sessionId": "s-staff",
  "seq": 2,
  "code": 200,
  "ticket": {
    "ticketNumber": "9992154378234",
    "bookingId": "ABC123",
    "passengerRef": "P1",
    "bookedFlightPosition": 1,
    "issuedAt": "2026-12-18T10:00:00+07:00",
    "status": "USED"
  }
}
```

## CREATE_FLIGHT

Creates one SCHEDULED flight and returns its fields at the root, using `flightId` for the flight identifier. The server assigns its ID and derives the flight endpoints and times from its ordered legs. Each leg must connect to the next in chronological order. A service that requires reboarding uses separate flight records.

**Request**

```json
{
  "type": "CREATE_FLIGHT",
  "requestId": "a-2",
  "sessionId": "s-admin",
  "lastProcessedSeq": 1,
  "flightNumber": "VN310",
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "NRT",
      "departTime": "2026-12-20T21:30:00+07:00",
      "arriveTime": "2026-12-21T06:10:00+09:00"
    }
  ],
  "classes": [
    {
      "type": "ECONOMY",
      "seatCount": 150,
      "price": 16400000
    }
  ]
}
```

**Response**

```json
{
  "requestId": "a-2",
  "sessionId": "s-admin",
  "seq": 2,
  "code": 200,
  "flightId": "FL-3d9a02c7",
  "flightNumber": "VN310",
  "origin": "HAN",
  "destination": "NRT",
  "departTime": "2026-12-20T21:30:00+07:00",
  "arriveTime": "2026-12-21T06:10:00+09:00",
  "status": "SCHEDULED",
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "NRT",
      "departTime": "2026-12-20T21:30:00+07:00",
      "arriveTime": "2026-12-21T06:10:00+09:00"
    }
  ],
  "classes": [
    {
      "type": "ECONOMY",
      "seatCount": 150,
      "price": 16400000
    }
  ]
}
```

## UPDATE_FLIGHT

Applies a partial update and returns the updated flight fields at the root, using `flightId` for the flight identifier. Supply the complete ordered leg list when changing the schedule. Class updates apply to the supplied class types. A class update may change its price, its remaining available seats (seatCount), or both. Existing booking snapshots and frozen prices are retained. Use CANCEL_FLIGHT for cancellations. Changes that require a flight-change notification produce persisted events for affected users.

**Request**

```json
{
  "type": "UPDATE_FLIGHT",
  "requestId": "a-3",
  "sessionId": "s-admin",
  "lastProcessedSeq": 2,
  "flightId": "FL-3d9a02c7",
  "status": "BOARDING",
  "classes": [
    {
      "type": "ECONOMY",
      "seatCount": 120,
      "price": 17900000
    }
  ],
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "NRT",
      "departTime": "2026-12-20T22:30:00+07:00",
      "arriveTime": "2026-12-21T07:10:00+09:00"
    }
  ]
}
```

**Response**

```json
{
  "requestId": "a-3",
  "sessionId": "s-admin",
  "seq": 3,
  "code": 200,
  "flightId": "FL-3d9a02c7",
  "flightNumber": "VN310",
  "origin": "HAN",
  "destination": "NRT",
  "departTime": "2026-12-20T22:30:00+07:00",
  "arriveTime": "2026-12-21T07:10:00+09:00",
  "status": "BOARDING",
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "NRT",
      "departTime": "2026-12-20T22:30:00+07:00",
      "arriveTime": "2026-12-21T07:10:00+09:00"
    }
  ],
  "classes": [
    {
      "type": "ECONOMY",
      "seatCount": 120,
      "price": 17900000
    }
  ]
}
```

## CANCEL_FLIGHT

Marks the flight CANCELLED, cancels its affected OPEN tickets, and refunds their frozen prices. Other flight records and tickets retain their state. A booking becomes CANCELLED when all its tickets are cancelled. Seats on the cancelled flight are unavailable. Flight-change notifications are persisted for affected users.

Returns `{flightId, affectedBookings, fullyCancelledBookings, refundedTotal}`.

**Request**

```json
{
  "type": "CANCEL_FLIGHT",
  "requestId": "a-4",
  "sessionId": "s-admin",
  "lastProcessedSeq": 3,
  "flightId": "FL-3d9a02c7",
  "reason": "crew unavailable"
}
```

**Response**

```json
{
  "requestId": "a-4",
  "sessionId": "s-admin",
  "seq": 4,
  "code": 200,
  "flightId": "FL-3d9a02c7",
  "affectedBookings": 1,
  "fullyCancelledBookings": 1,
  "refundedTotal": 16400000
}
```

## Domain errors

See [protocol errors](protocol.md#errors) for common errors and the response envelope. Domain failures use the same root-level `error` field.

**Error response**

```json
{
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 7,
  "code": 409,
  "error": "E_SOLD_OUT"
}
```

| Code | Error | Meaning |
|---|---|---|
| 400 | `E_INVALID_ITINERARY` | The flight picks or their directions violate the booking itinerary rules. |
| 402 | `E_INSUFFICIENT_BALANCE` | The balance cannot cover the purchase. |
| 404 | `E_FLIGHT_NOT_FOUND` | The scheduled flight ID is unknown. |
| 404 | `E_BOOKING_NOT_FOUND` | The booking is unknown or unavailable to the customer. |
| 404 | `E_TICKET_NOT_FOUND` | The ticket is unknown or unavailable to the caller. |
| 409 | `E_IDEMPOTENCY_CONFLICT` | This customer already used the key with different purchase details. |
| 409 | `E_SOLD_OUT` | A selected class has too few seats. |
| 409 | `E_FLIGHT_NOT_BOOKABLE` | The flight is unavailable for sale. |
| 409 | `E_TICKET_NOT_CANCELLABLE` | The ticket cannot be cancelled. |
| 409 | `E_TICKET_NOT_BOARDABLE` | The ticket, passenger, or flight fails boarding validation. |
