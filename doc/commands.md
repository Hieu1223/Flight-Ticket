# Flight Ticket Commands

[flight_req.md](flight_req.md) defines the airline model. [protocol.md](protocol.md) defines the root JSON envelope, session lifecycle, and delivery rules. Every command below shows complete messages. The examples illustrate independent requests.

## Command inventory

- **Session and notifications** [CONNECT](#connect), [REGISTER](#register), [LOGIN](#login), [KEEPALIVE](#keepalive), [NOTIFICATION_SUB](#notification_sub)
- **Flight catalog and search** [LIST_AIRPORTS](#list_airports), [SEARCH_FLIGHTS](#search_flights), [GET_FLIGHT_STATS](#get_flight_stats), [GET_FLIGHT](#get_flight)
- **Bookings** [RESERVE_BOOKING](#reserve_booking), [GET_BOOKING](#get_booking), [LIST_BOOKINGS](#list_bookings)
- **Ticketing and balance** [LIST_TICKETS](#list_tickets), [CANCEL_TICKET](#cancel_ticket), [CHANGE_TICKET](#change_ticket), [GET_BALANCE](#get_balance), [GET_TRANSACTION_HISTORY](#get_transaction_history)
- **Flight administration** [LIST_FLIGHTS](#list_flights), [GET_ADMIN_FLIGHT](#get_admin_flight), [CREATE_FLIGHT](#create_flight), [UPDATE_FLIGHT](#update_flight), [CANCEL_FLIGHT](#cancel_flight)

## Shared conventions

- A booking ID identifies a reservation. A scheduled flight ID identifies the airline service. Each ticket includes its passenger's details. Each coupon includes its flight selection and sequence within the ticket.
- Commands carry `requestId` for message correlation. Booking and refund idempotency keys identify business operations across retries.
- Page through collections using `offset` and `limit`. Replies echo both. Advance by the number of items received. An empty page ends the traversal.

## Session and notifications

### GET_NOTIFICATION_HISTORY

Requires authentication. Send optional `offset` (default 0) and `limit` (default 20, maximum 50). The reply includes `notifications`, `offset`, `limit`, `total`, and `nextOffset`. Results are ordered oldest first, so newly appended notifications do not shift earlier pages. A frame size limit can shorten a page. Use `nextOffset` for the next request or stop when it is null.

Entries contain the stored event name, display text, timestamp when available, and event-specific fields. Session sequence numbers belong to live delivery frames. Debug broadcasts are not persisted and do not appear in history.

### CONNECT

**Access** · Any client

First request on a socket. Create a guest session or resume the existing session. The control response precedes replay and has no sequence.

**Fresh request**

```json
{
  "type": "CONNECT",
  "requestId": "c-1",
  "lastProcessedSeq": 0
}
```

**Fresh response**

```json
{
  "requestId": "c-1",
  "sessionId": "s-77e0",
  "code": 200,
  "maxOutstandingCommands": 16
}
```

**Resume request**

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

### REGISTER

**Access** · Guest

Create an account and authenticate the current session.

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

**Access** · Guest

Authenticate the current session.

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

**Access** · Connected client

Renew the idle timeout and acknowledge processed frames. The server sends no response.

**Request**

```json
{
  "type": "KEEPALIVE",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 14
}
```

### NOTIFICATION_SUB

**Access** · Customer

Register with the shared event queue, send all stored flight-change events, then deliver live changes on the same request. Each subscribed session receives its own copy. Resume keeps the existing subscription. Each event identifies the affected flight and its status. Delays use `DELAYED`. A schedule change can include `departTime`, and a cancellation can include `reason`.

**Request**

```json
{
  "type": "NOTIFICATION_SUB",
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 9
}
```

**Acknowledgment**

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 10,
  "code": 200
}
```

**Event**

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

## Flight catalog and search

### LIST_AIRPORTS

**Access** · Connected client

List airports ordered by IATA code.

**Request**

```json
{
  "type": "LIST_AIRPORTS",
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 2,
  "offset": 0,
  "limit": 2
}
```

**Response**

```json
{
  "requestId": "c-4",
  "sessionId": "s-77e0",
  "seq": 3,
  "code": 200,
  "airports": [
    {
      "iataCode": "HAN",
      "name": "Noi Bai International Airport",
      "city": "Hanoi",
      "country": "Vietnam"
    },
    {
      "iataCode": "LAX",
      "name": "Los Angeles International Airport",
      "city": "Los Angeles",
      "country": "United States"
    }
  ],
  "offset": 0,
  "limit": 2
}
```

### SEARCH_FLIGHTS

**Access** · Connected client

Search one direction using the required `filter.origin` and `filter.destination`. The optional `departDate` is a single YYYY-MM-DD date in the origin airport's local time. The optional `airline` matches the flight's published airline code.

The return trip is a separate SEARCH_FLIGHTS request. Swap `origin` and `destination` and set `departDate` to the return departure date.

The reply contains a flat `flights` array with one preview per matching scheduled flight. A match uses the scheduled flight's published origin and final destination. Each preview has its flight ID, airline, flight number, route, departure and arrival times, and classes. The class price covers airfare. Each class's `price` is the sum of the applicable fare amounts for that route. Results are ordered by departure time and flight ID. Pagination counts flights.

**Request**

```json
{
  "type": "SEARCH_FLIGHTS",
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 3,
  "filter": {
    "origin": "HAN",
    "destination": "LAX",
    "departDate": "2026-12-20"
  },
  "offset": 0,
  "limit": 2
}
```

**Response**

```json
{
  "requestId": "c-5",
  "sessionId": "s-77e0",
  "seq": 4,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-VN123-1220",
      "flightNumber": "VN123",
      "origin": "HAN",
      "destination": "LAX",
      "departTime": "2026-12-20T08:30:00+07:00",
      "arriveTime": "2026-12-20T10:10:00-08:00",
      "classes": [
        {
          "classType": "ECONOMY",
          "seatCount": 110,
          "price": 32800000
        }
      ],
      "airline": "VN"
    }
  ],
  "offset": 0,
  "limit": 2
}
```

### GET_FLIGHT_STATS

**Access** · Connected client

Compute statistics across all scheduled flights matching the same `filter` used by [SEARCH_FLIGHTS](#search_flights). Choose one `sampling` mode: MIN, MAX, or AVERAGE. The optional `metrics` array selects the measures below. When omitted, calculate all three. This command has no pagination.

| Metric | Value |
|---|---|
| FARE | Airfare in VND, compared separately for each class across flights that offer it. |
| DURATION | Elapsed minutes from departure to arrival, including time at intermediate stops. |
| STOPS | Number of intermediate stops. |

Each result contains `metric` and its computed `value`. Fare results also identify the `classType`. Round average fares to the nearest VND and other averages to two decimal places. If there are no matching flights, return an empty `stats` array.

**Request**

```json
{
  "type": "GET_FLIGHT_STATS",
  "requestId": "c-compare",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 4,
  "filter": {
    "origin": "HAN",
    "destination": "LAX",
    "departDate": "2026-12-20",
    "airline": "VN"
  },
  "sampling": "AVERAGE",
  "metrics": [
    "FARE",
    "DURATION",
    "STOPS"
  ]
}
```

**Response**

```json
{
  "requestId": "c-compare",
  "sessionId": "s-77e0",
  "seq": 5,
  "code": 200,
  "sampling": "AVERAGE",
  "stats": [
    {
      "metric": "FARE",
      "classType": "ECONOMY",
      "value": 31400000
    },
    {
      "metric": "DURATION",
      "value": 1010
    },
    {
      "metric": "STOPS",
      "value": 0.5
    }
  ]
}
```

### GET_FLIGHT

**Access** · Connected client

Get full scheduled flights for a nonempty list of flight IDs. Each flight includes its ordered journey legs and the same `classes` fare summary as SEARCH_FLIGHTS. Each class's `price` is the sum of the applicable fare amounts for the flight's published route. Legs show the journey and carry no price or inventory fields. Flight details also list `baggageOptions` and `extraServiceOptions` with their prices. Each returned flight includes `airlineNote`, the note for its airline, or null if the airline has none. Only GET_FLIGHT returns this note. The response follows request order. An unknown ID returns E_FLIGHT_NOT_FOUND.

**Request**

```json
{
  "type": "GET_FLIGHT",
  "requestId": "c-6",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 4,
  "flightIds": ["FL-VN123-1220"]
}
```

**Response**

```json
{
  "requestId": "c-6",
  "sessionId": "s-77e0",
  "seq": 5,
  "code": 200,
  "flights": [
    {
      "flightId": "FL-VN123-1220",
      "flightNumber": "VN123",
      "operatingDate": "2026-12-20",
      "status": "SCHEDULED",
      "origin": "HAN",
      "destination": "LAX",
      "departTime": "2026-12-20T08:30:00+07:00",
      "arriveTime": "2026-12-20T10:10:00-08:00",
      "legs": [
        {
          "position": 1,
          "origin": "HAN",
          "destination": "NRT",
          "departTime": "2026-12-20T08:30:00+07:00",
          "arriveTime": "2026-12-20T15:10:00+09:00"
        },
        {
          "position": 2,
          "origin": "NRT",
          "destination": "LAX",
          "departTime": "2026-12-20T17:30:00+09:00",
          "arriveTime": "2026-12-20T10:10:00-08:00"
        }
      ],
      "classes": [
        {
          "classType": "ECONOMY",
          "seatCount": 110,
          "price": 32800000
        }
      ],
      "airline": "VN",
      "baggageOptions": [
        {
          "weightKg": 20,
          "price": 600000
        }
      ],
      "extraServiceOptions": [
        {
          "code": "MEAL",
          "name": "Prepaid meal",
          "price": 400000
        }
      ],
      "airlineNote": "Prepaid baggage allowances are listed in the baggage options."
    }
  ]
}
```

## Bookings

### RESERVE_BOOKING

**Access** · Customer

Send the complete booking draft in `booking`. It includes all passengers, contact details, and ordered flight selections. Put all selections in `flights`, in travel order. Each selection contains `flightId`, `startLeg`, `endLeg`, and `classType`. The leg numbers are inclusive, one-based `position` values from GET_FLIGHT. The passenger gets on at the origin of `startLeg` and gets off at the destination of `endLeg`. Both positions must exist on that flight, and `startLeg` must be no greater than `endLeg`. For example, on VN123 (HAN → NRT → LAX), `startLeg: 1` and `endLeg: 2` selects HAN → LAX. Clients may also send `airline` on each flight selection. The server checks it against the catalog. Each passenger may send `addOns`, with one entry per selected `flightId`, `startLeg`, and `endLeg`. A baggage selection specifies the prepaid weight allowance per bag and quantity. An extra service selection specifies its catalog code and quantity. The server prices the selected fares and add-ons for all passengers. In one transaction it reserves the seats, debits the balance, saves the booking, and issues all tickets. A successful reply returns the booking ID, `status: CONFIRMED`, the balance after the charge, and the transaction amount and status. Use GET_BOOKING to retrieve the tickets.

If any step fails, the transaction rolls back. A definitive booking failure returns a non-200 code, `status: FAILED`, and an `error`. No valid booking ID, charge, seat allocation, or ticket results from that attempt. Use the same customer-scoped idempotency key after a lost response to recover the original result.

**Request**

```json
{
  "type": "RESERVE_BOOKING",
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 5,
  "idempotencyKey": "reserve-157f",
  "booking": {
    "passengers": [
      {
        "fullName": "Nguyen Van A",
        "birthDate": "1990-04-18",
        "idNumber": "P1234567",
        "addOns": [
          {
            "flightId": "FL-VN123-1220",
            "startLeg": 1,
            "endLeg": 1,
            "baggage": [
              {
                "weightKg": 20,
                "quantity": 1
              }
            ],
            "extraServices": [
              {
                "code": "MEAL",
                "quantity": 1
              }
            ]
          }
        ]
      }
    ],
    "contact": {
      "email": "traveler@example.com",
      "phone": "+84901234567"
    },
    "flights": [
      {
        "flightId": "FL-VN123-1220",
        "startLeg": 1,
        "endLeg": 1,
        "classType": "ECONOMY",
        "airline": "VN"
      },
      {
        "flightId": "FL-JL456-1220",
        "startLeg": 1,
        "endLeg": 1,
        "classType": "ECONOMY",
        "airline": "JL"
      }
    ]
  }
}
```

**Response**

```json
{
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 200,
  "bookingId": "ABC123",
  "status": "CONFIRMED",
  "balance": 66200000,
  "transaction": {
    "amount": 33800000,
    "status": "COMPLETED"
  }
}
```

**Failure response**

```json
{
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 402,
  "status": "FAILED",
  "error": "E_INSUFFICIENT_BALANCE"
}
```

### GET_BOOKING

**Access** · Customer

Get the authoritative stored booking and its tickets. The offset and limit apply to the tickets only. Ticket pages are ordered by ticket number. The stored booking includes the passengers' selected add-ons and their frozen unit prices.

**Request**

```json
{
  "type": "GET_BOOKING",
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 6,
  "bookingId": "ABC123",
  "offset": 0,
  "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-8",
  "sessionId": "s-77e0",
  "seq": 7,
  "code": 200,
  "booking": {
    "bookingId": "ABC123",
    "userId": "u-5684c31060f74af8",
    "passengers": [
      {
        "fullName": "Nguyen Van A",
        "birthDate": "1990-04-18",
        "idNumber": "P1234567",
        "addOns": [
          {
            "flightId": "FL-VN123-1220",
            "startLeg": 1,
            "endLeg": 1,
            "baggage": [
              {
                "weightKg": 20,
                "quantity": 1,
                "unitPrice": 600000
              }
            ],
            "extraServices": [
              {
                "code": "MEAL",
                "quantity": 1,
                "unitPrice": 400000
              }
            ]
          }
        ]
      }
    ],
    "contact": {
      "email": "traveler@example.com",
      "phone": "+84901234567"
    },
    "flights": [
      {
        "flightId": "FL-VN123-1220",
        "classType": "ECONOMY",
        "flightNumber": "VN123",
        "origin": "HAN",
        "destination": "NRT",
        "departTime": "2026-12-20T08:30:00+07:00",
        "arriveTime": "2026-12-20T15:10:00+09:00",
        "unitPrice": 16400000,
        "status": "CONFIRMED",
        "airline": "VN"
      },
      {
        "flightId": "FL-JL456-1220",
        "classType": "ECONOMY",
        "flightNumber": "JL456",
        "origin": "NRT",
        "destination": "LAX",
        "departTime": "2026-12-20T17:30:00+09:00",
        "arriveTime": "2026-12-20T10:10:00-08:00",
        "unitPrice": 16400000,
        "status": "CONFIRMED",
        "airline": "JL"
      }
    ],
    "status": "CONFIRMED",
    "total": 33800000,
    "createdAt": "2026-12-18T10:00:00+07:00"
  },
  "tickets": [
    {
      "ticketNumber": "7381234567890",
      "bookingId": "ABC123",
      "issuedAt": "2026-12-18T10:02:00+07:00",
      "passenger": {
        "fullName": "Nguyen Van A",
        "birthDate": "1990-04-18",
        "idNumber": "P1234567"
      },
      "coupons": [
        {
          "sequence": 1,
          "status": "OPEN",
          "flight": {
            "flightId": "FL-VN123-1220",
            "origin": "HAN",
            "destination": "NRT",
            "classType": "ECONOMY",
            "airline": "VN"
          }
        },
        {
          "sequence": 2,
          "status": "OPEN",
          "flight": {
            "flightId": "FL-JL456-1220",
            "origin": "NRT",
            "destination": "LAX",
            "classType": "ECONOMY",
            "airline": "JL"
          }
        }
      ]
    }
  ],
  "offset": 0,
  "limit": 1
}
```

### LIST_BOOKINGS

**Access** · Customer

List booking previews with an optional reservation status filter. The preview shows the first selected flight's origin and the last selected flight's destination. Its `type` is RETURN when the final destination matches the first origin, and ONEWAY otherwise. Results are newest first, with booking ID as the tie-breaker.

**Request**

```json
{
  "type": "LIST_BOOKINGS",
  "requestId": "c-9",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 7,
  "status": "CONFIRMED",
  "offset": 0,
  "limit": 1
}
```

**Response**

```json
{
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
      "createdAt": "2026-12-18T10:00:00+07:00",
      "origin": "HAN",
      "destination": "LAX"
    }
  ],
  "offset": 0,
  "limit": 1
}
```

## Ticketing and balance

### LIST_TICKETS

**Access** · Customer

List issued tickets with their coupons. This response identifies coupon flights by their published `flightNumber`. Order by newest issuance time and ticket number.

**Request**

```json
{
  "type": "LIST_TICKETS",
  "requestId": "c-12",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 10,
  "offset": 0,
  "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-12",
  "sessionId": "s-77e0",
  "seq": 11,
  "code": 200,
  "tickets": [
    {
      "ticketNumber": "7381234567890",
      "bookingId": "ABC123",
      "issuedAt": "2026-12-18T10:02:00+07:00",
      "passenger": {
        "fullName": "Nguyen Van A",
        "birthDate": "1990-04-18",
        "idNumber": "P1234567"
      },
      "coupons": [
        {
          "sequence": 1,
          "status": "OPEN",
          "flight": {
            "flightNumber": "VN123",
            "origin": "HAN",
            "destination": "NRT",
            "classType": "ECONOMY",
            "airline": "VN"
          }
        },
        {
          "sequence": 2,
          "status": "OPEN",
          "flight": {
            "flightNumber": "JL456",
            "origin": "NRT",
            "destination": "LAX",
            "classType": "ECONOMY",
            "airline": "JL"
          }
        }
      ]
    }
  ],
  "offset": 0,
  "limit": 1
}
```

### CANCEL_TICKET

**Access** · Customer

Cancel the ticket identified by `ticketNumber`. If the ticket is eligible for cancellation, the server cancels all remaining open travel together and calculates any refund under the applicable fare rules. Expired or already cancelled travel stays in the history. The reply returns `status: CANCELLED`, the resulting balance, and the refund transaction or null.

**Request**

```json
{
  "type": "CANCEL_TICKET",
  "requestId": "c-13",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 11,
  "ticketNumber": "7381234567890",
  "idempotencyKey": "refund-57c2"
}
```

**Response**

```json
{
  "requestId": "c-13",
  "sessionId": "s-77e0",
  "seq": 12,
  "code": 200,
  "ticketNumber": "7381234567890",
  "status": "CANCELLED",
  "balance": 100000000,
  "transaction": {
    "amount": 33800000,
    "status": "COMPLETED"
  }
}
```

### CHANGE_TICKET

**Access** · Customer

Replace an entirely unused ticket for the same passenger. Supply the new flight selections and optional add-ons. The server uses the original passenger and booking contact, calculates the replacement fare, and applies the refund and wallet charge in one transaction. A failed change preserves the original ticket and balance. Reuse the idempotency key when retrying an unanswered change.

**Request**

```json
{
  "type": "CHANGE_TICKET",
  "requestId": "c-12",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 9,
  "ticketNumber": "7380000000001",
  "idempotencyKey": "exchange-38c",
  "booking": {
    "flights": [
      {
        "flightId": "FL-VN215-0517",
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

**Response**

```json
{
  "requestId": "c-12",
  "sessionId": "s-77e0",
  "seq": 10,
  "code": 200,
  "bookingId": "FE129C",
  "ticketNumber": "7380000000002",
  "status": "CONFIRMED",
  "balance": 97400000,
  "transaction": {
    "amount": 2600000,
    "status": "COMPLETED"
  },
  "refundTransaction": {
    "amount": 2400000,
    "status": "COMPLETED"
  }
}
```

### GET_BALANCE

**Access** · Customer

Read the current balance in VND.

**Request**

```json
{
  "type": "GET_BALANCE",
  "requestId": "c-14",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 12
}
```

**Response**

```json
{
  "requestId": "c-14",
  "sessionId": "s-77e0",
  "seq": 13,
  "code": 200,
  "balance": 66200000
}
```

### GET_TRANSACTION_HISTORY

**Access** · Customer

List charges and refunds by creation time, newest first, with transaction ID as the tie-breaker.

**Request**

```json
{
  "type": "GET_TRANSACTION_HISTORY",
  "requestId": "c-15",
  "sessionId": "s-77e0",
  "lastProcessedSeq": 13,
  "offset": 0,
  "limit": 1
}
```

**Response**

```json
{
  "requestId": "c-15",
  "sessionId": "s-77e0",
  "seq": 14,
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
      "createdAt": "2026-12-18T10:02:00+07:00"
    }
  ],
  "offset": 0,
  "limit": 1
}
```

## Flight administration

### LIST_FLIGHTS

Role: administrator. Lists flights across all statuses, including cancelled and departed flights. Supply an optional `operatingDate` in `YYYY-MM-DD` format to limit the inventory to one date. The reply includes a `flights` array, the applied `offset` and `limit`, and `total` for the selected date or full inventory. Flights are ordered by departure time and then flight ID.

Each flight row includes its ID, flight number, airline, route, operating date, departure and arrival times, and status.

### GET_ADMIN_FLIGHT

Role: administrator. Supply `flightId`. The reply contains the `flight` object with the complete flight legs, segment fares with configured seat counts, baggage options, extra services, and airline note for editing.

### CREATE_FLIGHT

**Access** · Admin

Create a scheduled flight with its published `airline` code, ordered journey legs, and saleable segment fares keyed by origin, destination, and class. Admins may also publish priced baggage allowances and extra service options. Each segment fare supplies its available seat count and total price. The server assigns the flight ID and initializes the flight status to SCHEDULED.

**Request**

```json
{
  "type": "CREATE_FLIGHT",
  "requestId": "c-18",
  "sessionId": "s-admin",
  "lastProcessedSeq": 16,
  "flightNumber": "VN123",
  "operatingDate": "2026-12-20",
  "legs": [
    {
      "position": 1,
      "origin": "HAN",
      "destination": "NRT",
      "departTime": "2026-12-20T08:30:00+07:00",
      "arriveTime": "2026-12-20T15:10:00+09:00"
    },
    {
      "position": 2,
      "origin": "NRT",
      "destination": "LAX",
      "departTime": "2026-12-20T17:30:00+09:00",
      "arriveTime": "2026-12-20T10:10:00-08:00"
    }
  ],
  "segmentFares": [
    {
      "origin": "HAN",
      "destination": "NRT",
      "classType": "ECONOMY",
      "seatCount": 120,
      "price": 16400000
    },
    {
      "origin": "NRT",
      "destination": "LAX",
      "classType": "ECONOMY",
      "seatCount": 110,
      "price": 16400000
    },
    {
      "origin": "HAN",
      "destination": "LAX",
      "classType": "ECONOMY",
      "seatCount": 110,
      "price": 32800000
    }
  ],
  "airline": "VN",
  "baggageOptions": [
    {
      "weightKg": 20,
      "price": 600000
    }
  ],
  "extraServiceOptions": [
    {
      "code": "MEAL",
      "name": "Prepaid meal",
      "price": 400000
    }
  ]
}
```

**Response**

```json
{
  "requestId": "c-18",
  "sessionId": "s-admin",
  "seq": 17,
  "code": 200,
  "flight": {
    "flightId": "FL-VN123-1220",
    "flightNumber": "VN123",
    "operatingDate": "2026-12-20",
    "status": "SCHEDULED",
    "origin": "HAN",
    "destination": "LAX",
    "departTime": "2026-12-20T08:30:00+07:00",
    "arriveTime": "2026-12-20T10:10:00-08:00",
    "legs": [
      {
        "position": 1,
        "origin": "HAN",
        "destination": "NRT",
        "departTime": "2026-12-20T08:30:00+07:00",
        "arriveTime": "2026-12-20T15:10:00+09:00"
      },
      {
        "position": 2,
        "origin": "NRT",
        "destination": "LAX",
        "departTime": "2026-12-20T17:30:00+09:00",
        "arriveTime": "2026-12-20T10:10:00-08:00"
      }
    ],
    "classes": [
      {
        "classType": "ECONOMY",
        "seatCount": 110,
        "price": 32800000
      }
    ],
    "airline": "VN",
    "baggageOptions": [
      {
        "weightKg": 20,
        "price": 600000
      }
    ],
    "extraServiceOptions": [
      {
        "code": "MEAL",
        "name": "Prepaid meal",
        "price": 400000
      }
    ]
  }
}
```

### UPDATE_FLIGHT

**Access** · Admin

Apply changes to a scheduled flight. Send its ordered `legs` when replacing the displayed journey, or `segmentFares` when updating fare and availability entries. Send `baggageOptions` or `extraServiceOptions` to update the offered add-ons. Schedule changes preserve booked snapshots and produce flight-change records for affected users.

**Request**

```json
{
  "type": "UPDATE_FLIGHT",
  "requestId": "c-19",
  "sessionId": "s-admin",
  "lastProcessedSeq": 17,
  "flightId": "FL-VN123-1220",
  "status": "DEPARTED"
}
```

**Response**

```json
{
  "requestId": "c-19",
  "sessionId": "s-admin",
  "seq": 18,
  "code": 200,
  "flight": {
    "flightId": "FL-VN123-1220",
    "flightNumber": "VN123",
    "operatingDate": "2026-12-20",
    "status": "DEPARTED",
    "origin": "HAN",
    "destination": "LAX",
    "departTime": "2026-12-20T08:30:00+07:00",
    "arriveTime": "2026-12-20T10:10:00-08:00",
    "legs": [
      {
        "position": 1,
        "origin": "HAN",
        "destination": "NRT",
        "departTime": "2026-12-20T08:30:00+07:00",
        "arriveTime": "2026-12-20T15:10:00+09:00"
      },
      {
        "position": 2,
        "origin": "NRT",
        "destination": "LAX",
        "departTime": "2026-12-20T17:30:00+09:00",
        "arriveTime": "2026-12-20T10:10:00-08:00"
      }
    ],
    "classes": [
      {
        "classType": "ECONOMY",
        "seatCount": 110,
        "price": 32800000
      }
    ],
    "airline": "VN",
    "baggageOptions": [
      {
        "weightKg": 20,
        "price": 600000
      }
    ],
    "extraServiceOptions": [
      {
        "code": "MEAL",
        "name": "Prepaid meal",
        "price": 400000
      }
    ]
  }
}
```

### CANCEL_FLIGHT

**Access** · Admin

Cancel the scheduled flight. The service resolves its reservations and coupons and persists the flight change.

**Request**

```json
{
  "type": "CANCEL_FLIGHT",
  "requestId": "c-20",
  "sessionId": "s-admin",
  "lastProcessedSeq": 18,
  "flightId": "FL-VN123-1220",
  "reason": "Aircraft unavailable"
}
```

**Response**

```json
{
  "requestId": "c-20",
  "sessionId": "s-admin",
  "seq": 19,
  "code": 200,
  "flightId": "FL-VN123-1220",
  "status": "CANCELLED",
  "affectedBookings": 1
}
```

## Domain errors

Errors use the root-level `error` field defined in [protocol.md](protocol.md#errors).

| Code | Error | Meaning |
|---|---|---|
| 400 | `E_INVALID_BOOKING` | The booking draft or its passenger or flight selections are invalid. |
| 400 | `E_INVALID_ITINERARY` | The selected leg range, flight endpoints, connections, or timing are invalid. |
| 402 | `E_INSUFFICIENT_BALANCE` | The balance cannot cover ticketing. |
| 404 | `E_FLIGHT_NOT_FOUND` | The scheduled flight is unknown. |
| 404 | `E_BOOKING_NOT_FOUND` | The reservation is unknown or inaccessible. |
| 404 | `E_TICKET_NOT_FOUND` | The ticket is unknown or inaccessible. |
| 409 | `E_IDEMPOTENCY_CONFLICT` | The key was already used with different inputs. |
| 409 | `E_SOLD_OUT` | At least one covered leg lacks seats in the selected class. |
| 409 | `E_NOT_CANCELLABLE` | The ticket is ineligible for cancellation. |
| 409 | `E_NOT_CHANGEABLE` | At least one coupon on the ticket is no longer open. |

**Error response**

```json
{
  "requestId": "c-7",
  "sessionId": "s-77e0",
  "seq": 6,
  "code": 409,
  "status": "FAILED",
  "error": "E_SOLD_OUT"
}
```
