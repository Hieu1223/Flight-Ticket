# Flight Ticket Requirements

## Domain model

A booking is a passenger name record (PNR) for one or more passengers travelling on the same set of flights. A booking is either ONEWAY or RETURN.

A flight is a scheduled service that contains one or more ordered flight legs. Each leg represents movement between two airports. A flight is the unit of search, pricing, inventory, and ticketing. Its legs describe the portions of the service between stops. Passengers stay on board at intermediate stops within a flight. A stop that requires passengers to disembark and board again splits the service into separate flight records, even when those records share a published flight number.

The booking records each selected flight as a booked flight. A booked flight has an OUTBOUND or RETURN direction within that booking. The same scheduled flight may be OUTBOUND in one booking and RETURN in another.

A ticket belongs to one passenger and one booked flight. Every passenger in a confirmed booking has one ticket for each booked flight. For example, a return booking with two passengers, one outbound flight, and one return flight has four tickets. A flight with multiple legs still requires one ticket per passenger for that flight. For example, if VN123 runs HAN to SGN to NRT and requires reboarding at SGN, the booking contains two flights with distinct FlightIds and the same flight number. Each passenger receives two tickets.

## Entities

```text
Airport {
    iataCode: AirportCode
    name: string
    city: string
    country: string
}

Flight {
    id: FlightId
    flightNumber: string
    origin: AirportCode
    destination: AirportCode
    departTime: Timestamp
    arriveTime: Timestamp
    status: FlightStatus
    legs: FlightLeg[]
    classes: FlightClass[]
}

FlightLeg {
    position: PositiveInt
    origin: AirportCode
    destination: AirportCode
    departTime: Timestamp
    arriveTime: Timestamp
}

FlightClass {
    type: ClassType
    seatCount: NonNegativeInt
    price: MoneyVnd
}

Booking {
    locator: BookingLocator
    userId: UserId
    type: BookingType
    status: BookingStatus
    flights: BookedFlight[]
    passengers: Passenger[]
    originalTotal: MoneyVnd
    createdAt: Timestamp
}

BookedFlight {
    position: PositiveInt
    flightId: FlightId
    direction: FlightDirection
    classType: ClassType
    unitPrice: MoneyVnd
    itinerary: FlightItinerarySnapshot
}

FlightItinerarySnapshot {
    flightNumber: string
    origin: AirportCode
    destination: AirportCode
    departTime: Timestamp
    arriveTime: Timestamp
    legs: FlightLeg[]
}

Passenger {
    ref: PassengerRef
    fullName: string
    birthDate: Date
    idNumber: string
}

Ticket {
    ticketNumber: TicketNumber
    locator: BookingLocator
    passengerRef: PassengerRef
    bookedFlightPosition: PositiveInt
    issuedAt: Timestamp
    status: TicketStatus
}
```

### Field types

| Type | Allowed values or format |
|---|---|
| AirportCode | String containing a three-letter uppercase IATA airport code. |
| FlightId, UserId | Opaque string identifiers. Each FlightId uniquely identifies a scheduled flight record. Published flight numbers may repeat across records. |
| BookingLocator | Six-character uppercase alphanumeric string. |
| PassengerRef | String identifier unique within its booking. |
| TicketNumber | String of exactly 13 digits. |
| Timestamp | ISO 8601 timestamp with a UTC offset. |
| Date | Calendar date in YYYY-MM-DD format. |
| PositiveInt | Integer greater than zero. |
| NonNegativeInt | Integer greater than or equal to zero. |
| MoneyVnd | Nonnegative integer amount in VND. |
| ClassType | ECONOMY, BUSINESS, or FIRST. |
| FlightStatus | SCHEDULED, BOARDING, DEPARTED, LANDED, or CANCELLED. |
| BookingType | ONEWAY or RETURN. |
| BookingStatus | PENDING, CONFIRMED, or CANCELLED. |
| FlightDirection | OUTBOUND or RETURN. |
| TicketStatus | OPEN, USED, EXPIRED, or CANCELLED. |

All listed fields are required. The `[]` suffix denotes a list of the given type. Flight legs and booked flights are ordered by their positions, which start at one within the containing flight or booking.

A flight's origin and departure time come from its first leg. Its destination and arrival time come from its last leg. The booked-flight itinerary captures those values and the ordered legs at purchase. The selected class and frozen per-passenger price are stored on the booked flight. Booked-flight positions are immutable after purchase and are retained when tickets are cancelled.

A ticket's locator identifies its booking. Its passenger reference and booked-flight position identify records within that booking. The combination of those three fields is unique across tickets.

## Itinerary rules

- A booking contains at least one passenger and one booked flight.
- An ONEWAY booking contains one or more OUTBOUND flights.
- A RETURN booking contains one or more OUTBOUND flights followed by one or more RETURN flights.
- Within each direction, booked flights appear in travel order. Consecutive flights must connect at the same airport and the next flight must depart after the previous flight arrives.
- The return journey starts after the outbound journey ends. It starts at the final outbound airport and ends at the first outbound airport. Administrators are responsible for correcting any configured return pairing that violates these rules. The server validates the itinerary when a customer books, including when the customer selected the flights independently.
- Each booked flight has one selected class shared by all passengers in the booking. A booking can select different classes on different flights.
- The flight itinerary, selected class, price, and passenger details captured at booking time are retained as purchase history.

## Search and purchase

1. The client lists airports and filters them for origin and destination selection.
2. The client searches for flights by origin, destination, and departure date or time window. Searches can also specify a class and passenger count.
3. The customer selects the booking type, ordered flights with their directions and classes, and passenger details.
4. The server validates the itinerary, flight availability, seats, and customer balance. For each booked flight, the server reserves one seat per passenger in the selected class.
5. The booking total is the sum of the selected class price for each booked flight multiplied by the passenger count. A return booking is one PNR and one charge. The server freezes the prices used for the purchase.
6. A booking becomes CONFIRMED when the charge succeeds and one ticket exists for each passenger and booked flight. A failed purchase must leave no charge, issued tickets, or unreleased inventory reservation.
7. Each purchase request includes an idempotency key scoped to the customer. Repeating the same request with the same key returns the existing purchase outcome or its current status, even after reconnecting. Using the same key with different purchase details is rejected. Concurrent retries share one purchase and cannot create extra charges, tickets, or reservations.

## Status and boarding

- Flight statuses are SCHEDULED, BOARDING, DEPARTED, LANDED, and CANCELLED.
- Booking statuses are PENDING, CONFIRMED, and CANCELLED. A PENDING booking has not completed confirmation. The purchase protocol must define whether that state is visible to clients. A confirmed booking remains CONFIRMED after partial ticket cancellation, even if its remaining tickets are all USED. A ticket can be boarded only while it is OPEN and its flight accepts boarding.
- A ticket is OPEN when issued. An unused ticket expires when its flight departs and becomes EXPIRED. An EXPIRED ticket cannot be used or refunded. A ticket already cancelled before departure retains its CANCELLED status and any associated refund.
- Boarding validates the passenger's ticket for the scheduled flight. The ticket becomes USED when boarding is accepted and cannot be used again.
- A ticket covers all legs of its flight and is validated at the initial boarding. If the itinerary requires boarding again, boarding staff validate the separate ticket for the next booked flight.

## Cancellation and refunds

- Customers cancel travel one OPEN ticket at a time. This affects the named passenger on the ticket's booked flight. It refunds the eligible amount and restores one seat on that flight if it remains in service. The passenger and ticket remain in the booking history. If a customer cancels or misses one flight, their later tickets retain their existing status and refund terms. The passenger is responsible for reaching the departure airport for each later flight.
- The original booking total and each booked flight's frozen price are retained. Refunds are separate ledger entries based on the frozen price and the applicable refund policy.
- Cancelling a scheduled flight cancels its affected OPEN tickets and refunds their frozen prices. Inventory on the cancelled flight is unavailable for sale.
- When all tickets in a booking are cancelled, the booking becomes CANCELLED. The booking retains all ticket records and their statuses.
- Cancellation and refund updates must be applied consistently. Repeating a cancellation must not refund the same ticket or restore its seat twice.

## Administrative schedule changes

- Administrators are responsible for maintaining valid schedules and resolving changes that disrupt confirmed connections. The service layer defines how affected bookings are identified and how the administrator resolves them.
- Schedule changes preserve the itinerary snapshot captured at purchase. Current departure and arrival details come from the scheduled flight record.

## Required capabilities

| Actor | Capabilities |
|---|---|
| Guest | List airports, search scheduled flights, and view a flight and its legs. |
| Customer | Create a booking, view bookings and their tickets, view balance and ledger history, cancel an eligible ticket, and receive booking and flight notifications. |
| Administrator | Create a scheduled flight with ordered legs and classes, update its schedule or inventory, and cancel a flight. |
| Boarding staff | Validate a ticket against its passenger and scheduled flight and record boarding. |

## Open decisions

- What connection time is required between booked flights? Which limits apply to passenger count, flights per booking, and legs per flight?
- When does sales close, and when is a fare guaranteed?
- What refund cutoffs, fees, and boarding authorization rules apply?
