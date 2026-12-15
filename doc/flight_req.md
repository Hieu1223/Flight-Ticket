# Flight Domain Model

## Assumptions

- A round trip stays on the same aircraft: outbound and inbound legs belong to one Flight.
- A ticket is issued per person.
- Flight is the central object; bookings and tickets derive from it.
- Money is an integer VND amount; timestamps are ISO-8601 (`YYYY-MM-DDTHH:MM:SS±HH:MM`).

## Entities

```text
Flight:
    id : FL-…
    origin : string        // IATA airport code, e.g. "SGN"
    destination : string   // IATA airport code, e.g. "NRT"
    status : SCHEDULED | BOARDING | DEPARTED | LANDED | CANCELLED
    type : ONEWAY | RETURN
    classes : FlightClass[]
    itinerary : FlightLeg[]

FlightClass:
    type : ECONOMY | BUSINESS | FIRST
    seatCount : int        // seats remaining in this class
    price : int            // VND, per person, whole trip (all legs)

FlightLeg:
    origin : string        // IATA airport code
    destination : string   // IATA airport code
    departTime : timestamp
    arriveTime : timestamp
    direction : OUTBOUND | INBOUND

Booking:
    id : BK-…
    userId : u-…
    flightId : FL-…
    classType : FlightClass.type
    passengers : Passenger[]
    amount : int           // VND, price × passengers, locked at booking time
    status : PENDING | CONFIRMED | CANCELLED
    createdAt : timestamp

Ticket:
    id : TK-…
    bookingId : BK-…
    passenger : Passenger
    flightId : FL-…
    seat : string?         // assigned at confirmation, e.g. "12A"; null until then
    status : ISSUED | CANCELLED
    createdAt : timestamp

Passenger:
    fullName : string
    birthDate : date       // YYYY-MM-DD
    idNumber : string      // national ID / passport
```

## Relationships

- Flight 1─N FlightLeg (itinerary), Flight 1─N FlightClass (inventory/pricing).
- Booking N─1 Flight, N─1 user; Booking 1─N Ticket, one per passenger.
- Ticket carries a snapshot of its passenger so later profile edits never rewrite an issued ticket.

## Rules

- Booking a seat decrements `FlightClass.seatCount` for every leg of the flight.
- `amount` is computed and frozen at booking time; price changes afterwards do not affect existing bookings.
- A booking is CONFIRMED once the charge succeeds (see GET_BALANCE / transaction ledger in protocol.md); PENDING bookings release their seats after a hold window.
- Cancelling before departure refunds per policy and restores `seatCount`; no cancellation after a leg is DEPARTED.
- A round trip is a single booking and a single charge covering all legs.

## Required Commands




## Flow

Book

```text
need to know a list of airport from server (with filter)
|
search flight using origin, destination airport and date, also flight type (with filter)
|
book flight -> server save a booking and generate ticket for each customer
|
bring ticket to airport
```