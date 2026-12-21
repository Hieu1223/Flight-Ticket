# Flight Ticket Requirements

The system manages flight search, reservations, ticket issuance, and refunds.

## Workflow

```text
Publish flight, legs, inventory, and fares
                 |
                 v
Search flights -> client prepares the booking draft
                 |
                 v
RESERVE_BOOKING -> reserve seats + debit balance + issue tickets
```

## Scheduled flights, journey legs, and booked flights

- A scheduled **Flight** is an airline service with a stable flight ID, a published airline code and flight number, an operating date, and ordered **FlightLeg** records.
- A leg describes one movement between adjacent airports for display in the flight's journey. A **BookedFlight** is a passenger's selected route on a scheduled flight. The client selects the boarding and arrival legs, and the server records the resulting origin and destination.
- A connecting itinerary contains multiple booked flights. A booked flight may cover a through service with intermediate stops.
- The booking service checks class availability on the selected flight route, accounting for reservations on overlapping portions of the same flight. Search and flight details show the applicable fare amounts summed as one price per class for the flight's published route.
- Each scheduled flight's operating date is the local departure date of its first leg. Reservations use its stable ID, even when a published flight number repeats.

### Through service and connection

| Itinerary | booking flights | Ticket and coupons |
|---|---|---|
| VN123 HAN → NRT → LAX, booked HAN → LAX | One HAN → LAX booked flight on VN123 | One ticket with one coupon for HAN → LAX. |
| VN123 HAN → NRT, then JL456 NRT → LAX | Two booked flights, one on each service | One ticket with one coupon for each booked flight. |

## Entities

| Entity | Fields |
|---|---|
| Airport | `iataCode`, `name`, `city`, `country` |
| Airline | Published airline `code` and optional `note` |
| Flight | `flightId`, `airline`, `flightNumber`, `operatingDate`, `status`, ordered `legs`, `segmentFares`, `baggageOptions`, `extraServiceOptions` |
| FlightLeg | `position`, `origin`, `destination`, `departTime`, `arriveTime` |
| SegmentFare | `origin`, `destination`, `classType`, `seatCount`, `price` |
| Booking | `bookingId`, `userId`, `passengers`, `contact`, `flights`, `status`, `total`, `createdAt` |
| Passenger | `fullName`, `birthDate`, `idNumber` |
| booking passenger | Passenger details and optional `addOns` for that passenger's flight selections. |
| Flight add-ons | `flightId`, `startLeg`, `endLeg`, `baggage`, `extraServices` |
| Baggage option | `weightKg` allowance per bag and `price` per bag. |
| Extra service option | Service `code`, `name`, and `price` per unit. |
| Contact | `email`, `phone` |
| BookedFlight | `flightId`, `classType`, `airline`, `flightNumber`, `origin`, `destination`, `departTime`, `arriveTime`, `unitPrice`, `status` |
| Ticket | `ticketNumber`, `bookingId`, `passenger` (full passenger details), `issuedAt`, `coupons` |
| TicketCoupon | `sequence`, `flight` (flight ID, origin, destination, and class), `status` |

IDs are strings. The server assigns booking IDs and 13-digit ticket numbers. Positions and coupon sequences start at one. Class types are ECONOMY, BUSINESS, and FIRST. Seat counts and VND amounts are nonnegative integers. Dates use YYYY-MM-DD. Timestamps use ISO 8601 with a UTC offset.

## Search and book

1. Airports and flights come from the airline catalog. Search takes a route and optionally one departure date and an airline. It returns a flat list of scheduled flight previews for that route. To find return flights, the client swaps the airports and searches separately. The client uses flight details to prepare its booking.
2. A booking contains one or more flights in travel order. Consecutive flights must connect in time and location. Each passenger in the booking shares the same flight list. The service validates connection times. LIST_BOOKINGS derives the preview type from the ordered flights. The preview is RETURN if the last flight ends at the first flight's origin, and ONEWAY otherwise.
3. The client submits one complete editable booking draft in `RESERVE_BOOKING`. The request includes every passenger, contact details, and the ordered `flights` list. Each selection supplies `flightId`, `startLeg`, `endLeg`, and `classType`. The leg values are inclusive, one-based positions on the same flight. The origin comes from the start leg and the destination from the end leg. The session identifies the owner.
4. The server validates the selected leg positions and route, then checks the itinerary, catalog fares, inventory, and customer balance. It assigns the booking ID and calculates the total fares and selected add-on prices for all passengers.
5. In one transaction, the server reserves the seats, debits the balance, saves the booking, and issues one ticket per passenger. It returns CONFIRMED only after all steps commit.
6. If any step fails, the transaction rolls back. The server returns FAILED with an error. The attempt has no valid booking, seat allocation, debit, or ticket.
7. The booking uses a customer-scoped idempotency key. An identical retry recovers the original outcome without a second debit or ticket issuance. A different request with the same key is rejected.

## Flight statistics

GET_FLIGHT_STATS uses the same filter and matching flights as search. It computes statistics over the full matching set for airfare by class, elapsed travel time, and intermediate stops. The client chooses MIN, MAX, or AVERAGE and may select the metrics. Each result contains the computed value for the metric and, for airfare, its class. An average counts one value per matching flight in the metric or fare class.

## Baggage and extra services

- The airline catalog publishes prepaid baggage allowances and extra services per flight through GET_FLIGHT. SEARCH_FLIGHTS shows airfare in its class prices.
- Each booking passenger can specify optional add-ons for a selected flight and leg range. A baggage selection includes allowance weight in kilograms and quantity. An extra service selection includes its code and quantity.
- The server validates the options and prices, freezes each selected add-on's unit price, and charges the fare and add-on total in RESERVE_BOOKING. Add-ons are part of the purchase record. Refund eligibility follows the applicable fare and add-on policies.
- The flight's airline code is catalog data. The client may include it on a selected flight, and the server validates it against the scheduled flight. Its airline's optional note is shown as `airlineNote` only in GET_FLIGHT. It is null when no note exists.

## Tickets

- Each passenger's ticket has one coupon per booked flight, in itinerary order. Coupons start OPEN. They reference the booked flights and use the fare frozen at booking time.
- One ticket can cover outbound and return travel, connections, or a booked flight with intermediate stops.

## Coupon expiry

An OPEN coupon expires when its booked flight departs from the selected origin. An EXPIRED coupon is ineligible for voluntary cancellation and refund. Flight disruptions follow the applicable service policy.

## Cancellation and disruption

- A customer cancels one passenger's ticket by ticket number. A successful cancellation ends all remaining travel on that ticket. The server applies the cancellation and any refund together using the fare policy and frozen booked flight prices. Expired or already cancelled travel remains in the history.
- CHANGE_TICKET replaces an entirely unused ticket for the same passenger. The customer selects replacement flights and optional add-ons. The original ticket cancellation, wallet refund, replacement charge, and ticket issuance commit together. If the replacement fails, the original ticket and balance are preserved.
- Newly issued ticket codes are sent to the booking contact by email when the server has an SMTP relay. The booking transaction records the email so delivery can retry independently.
- Cancelling a flight affects bookings that use that service. The service resolves the corresponding reservations and coupons and handles any refund, reaccommodation, or reissue. Inventory on a cancelled flight is unavailable.
- Cancellation, refund, and inventory restoration are idempotent. The booking and issued tickets remain available as history.
- Flight-change notifications are stored for affected users. When a flight update and its notification records share a database, they commit together.

## State ownership

| Object | States |
|---|---|
| Flight | SCHEDULED, BOARDING, DEPARTED, LANDED, CANCELLED |
| Reservation and booked flight | CONFIRMED, CANCELLED, EXPIRED |
| Coupon | OPEN, EXPIRED, CANCELLED |
