package flight.server;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.*;

import static flight.server.Wire.*;
import static org.junit.jupiter.api.Assertions.*;

final class ServerProtocolTest {
    @TempDir Path tempDir;

    private Server server;
    private Thread serverThread;
    private Path dbPath;
    private Path logPath;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        dbPath = tempDir.resolve("test.db");
        logPath = tempDir.resolve("test.jsonl");
        server = new Server("127.0.0.1", 0, 8, dbPath, logPath, false);
        port = server.port();
        seedReferenceData();
        seedFlight("FL-OUT-1", "VN901", "VN", "HAN", "SGN", 10, "08:00:00", "10:15:00", 1_600_000L, 5, 3_600_000L, 1, "SCHEDULED");
        seedFlight("FL-OUT-2", "VJ902", "VJ", "HAN", "SGN", 10, "20:00:00", "22:05:00", 1_400_000L, 5, 3_200_000L, 2, "SCHEDULED");
        seedFlight("FL-RET-1", "VN903", "VN", "SGN", "HAN", 12, "10:00:00", "12:15:00", 1_500_000L, 5, 3_500_000L, 2, "SCHEDULED");
        seedFlight("FL-ALT-1", "VN904", "VN", "HAN", "SGN", 14, "09:00:00", "11:15:00", 1_700_000L, 5, 3_800_000L, 2, "SCHEDULED");
        seedFlight("FL-EXP-1", "VN905", "VN", "HAN", "DAD", -2, "08:00:00", "09:20:00", 1_300_000L, 5, 2_900_000L, 2, "SCHEDULED");
        serverThread = new Thread(() -> {
            try { server.serve(); } catch (IOException ignored) {}
        }, "test-server");
        serverThread.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (server != null) server.close();
        if (serverThread != null) serverThread.join(3000);
    }

    private void seedReferenceData() {
        server.database().transact(state -> {
            var airports = child(state, "airports");
            for (var row : List.of(
                obj("iataCode", "BKK", "name", "Suvarnabhumi", "city", "Bangkok", "country", "Thailand"),
                obj("iataCode", "DAD", "name", "Da Nang", "city", "Da Nang", "country", "Vietnam"),
                obj("iataCode", "HAN", "name", "Noi Bai", "city", "Hanoi", "country", "Vietnam"),
                obj("iataCode", "HKG", "name", "Hong Kong", "city", "Hong Kong", "country", "China"),
                obj("iataCode", "LAX", "name", "Los Angeles", "city", "Los Angeles", "country", "United States"),
                obj("iataCode", "NRT", "name", "Narita", "city", "Tokyo", "country", "Japan"),
                obj("iataCode", "SGN", "name", "Tan Son Nhat", "city", "Ho Chi Minh City", "country", "Vietnam"),
                obj("iataCode", "SIN", "name", "Changi", "city", "Singapore", "country", "Singapore"))) {
                airports.add(str(row, "iataCode"), row);
            }
            var airlines = child(state, "airlines");
            for (var row : List.of(
                obj("code", "VN", "name", "Vietnam Airlines"),
                obj("code", "VJ", "name", "Vietjet Air"),
                obj("code", "QH", "name", "Bamboo Airways"),
                obj("code", "NH", "name", "ANA"),
                obj("code", "JL", "name", "Japan Airlines"),
                obj("code", "CX", "name", "Cathay Pacific"),
                obj("code", "TG", "name", "Thai Airways"),
                obj("code", "SQ", "name", "Singapore Airlines"),
                obj("code", "UA", "name", "United Airlines"))) {
                airlines.add(str(row, "code"), row);
            }
            return null;
        });
    }

    private void seedFlight(String id, String number, String airline, String origin, String dest,
                            int daysOffset, String depClock, String arrClock,
                            long ecoPrice, int ecoSeats, long bizPrice, int bizSeats, String status) {
        String date = LocalDate.now().plusDays(daysOffset).toString();
        var flight = obj(
            "flightId", id,
            "flightNumber", number,
            "airline", airline,
            "operatingDate", date,
            "origin", origin,
            "destination", dest,
            "departTime", date + "T" + depClock + "+07:00",
            "arriveTime", date + "T" + arrClock + "+07:00",
            "status", status,
            "fares", arr(
                obj("classType", "ECONOMY", "seatCount", ecoSeats, "price", ecoPrice),
                obj("classType", "BUSINESS", "seatCount", bizSeats, "price", bizPrice)));
        server.database().transact(state -> {
            Catalog.validate(state, flight);
            child(state, "flights").add(id, flight);
            return null;
        });
    }

    private void promoteAdmin(String username) {
        server.database().transact(state -> {
            child(child(state, "users"), username).addProperty("admin", true);
            return null;
        });
    }

    private void setBalance(String username, long amount) {
        server.database().transact(state -> {
            child(child(state, "users"), username).addProperty("balance", amount);
            return null;
        });
    }

    private static final class TcpClient implements AutoCloseable {
        final Socket socket;
        final BufferedReader in;
        final BufferedWriter out;
        final Queue<JsonObject> notifications = new ArrayDeque<>();
        String sessionId;
        long ack;
        int reqCounter;

        TcpClient(int port) throws IOException {
            socket = new Socket("127.0.0.1", port);
            socket.setSoTimeout(5000);
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
        }

        void sendRaw(JsonObject msg) throws IOException {
            out.write(JSON.toJson(msg));
            out.write('\n');
            out.flush();
        }

        JsonObject readFrame() throws IOException {
            String line = in.readLine();
            assertNotNull(line, "Unexpected EOF from server");
            return JsonParser.parseString(line).getAsJsonObject();
        }

        JsonObject connect(String resumeSession, long lastSeq) throws IOException {
            String reqId = "c-" + (++reqCounter);
            var req = obj("handler", "CONNECT", "requestId", reqId, "lastProcessedSeq", lastSeq);
            if (resumeSession != null) req.addProperty("sessionId", resumeSession);
            sendRaw(req);
            var reply = readFrame();
            if (num(reply, "code") == 200) {
                sessionId = str(reply, "sessionId");
                ack = lastSeq;
            }
            return reply;
        }

        JsonObject call(String handler, JsonObject fields) throws IOException {
            String reqId = "c-" + (++reqCounter);
            var req = fields.deepCopy();
            req.addProperty("handler", handler);
            req.addProperty("requestId", reqId);
            req.addProperty("lastProcessedSeq", ack);
            sendRaw(req);
            for (;;) {
                var frame = readFrame();
                long seq = num(frame, "seq");
                if (seq > ack) ack = seq;
                if ("NOTIFICATION".equals(str(frame, "handler"))) {
                    notifications.add(frame);
                } else if ("RESPONSE".equals(str(frame, "handler")) && reqId.equals(str(frame, "requestId"))) {
                    return frame;
                }
            }
        }

        JsonObject call(String handler) throws IOException {
            return call(handler, obj());
        }

        JsonObject nextNotification(boolean advanceAck) throws IOException {
            if (!notifications.isEmpty()) return notifications.remove();
            long deadline = System.currentTimeMillis() + 5000;
            socket.setSoTimeout(500);
            try {
                while (System.currentTimeMillis() < deadline) {
                    try {
                        var frame = readFrame();
                        if (advanceAck && num(frame, "seq") > ack) ack = num(frame, "seq");
                        if ("NOTIFICATION".equals(str(frame, "handler"))) return frame;
                    } catch (SocketTimeoutException ignored) {}
                }
            } finally {
                socket.setSoTimeout(5000);
            }
            fail("Timed out waiting for NOTIFICATION");
            return null;
        }

        @Override public void close() throws IOException { socket.close(); }
    }

    @Test
    void handshakeAuthAndLogRedaction() throws Exception {
        try (var pre = new TcpClient(port)) {
            pre.sendRaw(obj("handler", "LIST_AIRPORTS", "requestId", "bad-1", "lastProcessedSeq", 0));
            var err = pre.readFrame();
            assertEquals(401, num(err, "code"));
            assertEquals("E_SESSION_INVALID", str(err, "error"));
        }

        try (var client = new TcpClient(port)) {
            var hello = client.connect(null, 0);
            assertEquals(200, num(hello, "code"));
            assertFalse(str(hello, "sessionId").isEmpty());
            assertFalse(hello.has("seq"));

            var reg = client.call("REGISTER", obj("username", "alice_01", "email", "alice@example.com", "password", "SuperSecret123!"));
            assertEquals(200, num(reg, "code"));
            assertEquals(100_000_000L, num(reg, "balance"));
            assertFalse(reg.has("userId"));

            var logout = client.call("LOGOUT");
            assertEquals(200, num(logout, "code"));

            var dup = client.call("REGISTER", obj("username", "alice_01", "email", "dup@example.com", "password", "Password123!"));
            assertEquals(409, num(dup, "code"));
            assertEquals("E_USERNAME_TAKEN", str(dup, "error"));

            var bad = client.call("LOGIN", obj("username", "alice_01", "password", "WrongPass999!"));
            assertEquals(401, num(bad, "code"));
            assertEquals("E_BAD_CREDENTIALS", str(bad, "error"));

            var login = client.call("LOGIN", obj("username", "alice_01", "password", "SuperSecret123!"));
            assertEquals(200, num(login, "code"));
            assertEquals("alice_01", str(login, "username"));
        }

        String logged = Files.readString(logPath, StandardCharsets.UTF_8);
        assertFalse(logged.contains("SuperSecret123!"), "Plaintext password must be stripped from MessageLog");
    }

    @Test
    void catalogSearchDetailsAndSingleCallStats() throws Exception {
        String outDate = LocalDate.now().plusDays(10).toString();
        try (var guest = new TcpClient(port); var admin = new TcpClient(port)) {
            guest.connect(null, 0);

            var airports = guest.call("LIST_AIRPORTS", obj("offset", 0, "limit", 50));
            assertEquals(200, num(airports, "code"));
            assertEquals(8, items(airports, "airports").size());

            var airlines = guest.call("LIST_AIRLINES", obj("offset", 0, "limit", 50));
            assertEquals(200, num(airlines, "code"));
            assertEquals(9, items(airlines, "airlines").size());
            for (var row : rows(airlines, "airlines")) assertFalse(row.has("note"));

            var missingFilter = guest.call("SEARCH_FLIGHTS");
            assertEquals(400, num(missingFilter, "code"));
            assertEquals("E_VALIDATION", str(missingFilter, "error"));

            var search = guest.call("SEARCH_FLIGHTS", obj("filter", obj("origin", "HAN", "destination", "SGN", "departDate", outDate)));
            assertEquals(200, num(search, "code"));
            var flights = rows(search, "flights");
            assertEquals(2, flights.size());
            for (var f : flights) {
                assertFalse(f.has("legs"));
                assertFalse(f.has("segmentFares"));
                var cabins = new HashSet<String>();
                for (var c : rows(f, "classes")) cabins.add(str(c, "classType"));
                assertEquals(Set.of("ECONOMY", "BUSINESS"), cabins);
            }

            var guestDetail = guest.call("GET_FLIGHT", obj("flightIds", arr("FL-OUT-1")));
            assertEquals(200, num(guestDetail, "code"));
            var gView = rows(guestDetail, "flights").get(0);
            assertFalse(gView.has("legs"));
            assertFalse(gView.has("segmentFares"));
            assertFalse(gView.has("fares"));

            // Single-call GET_FLIGHT_STATS returns min/average/max without sampling
            var stats = guest.call("GET_FLIGHT_STATS", obj("filter", obj("origin", "HAN", "destination", "SGN", "departDate", outDate)));
            assertEquals(200, num(stats, "code"));
            assertFalse(stats.has("sampling"));
            var statRows = rows(stats, "stats");
            assertEquals(3, statRows.size());
            for (var row : statRows) {
                double min = row.get("min").getAsDouble();
                double avg = row.get("average").getAsDouble();
                double max = row.get("max").getAsDouble();
                assertTrue(min <= avg && avg <= max, "Expected min <= average <= max in " + row);
                assertNotEquals("FIRST", str(row, "classType"));
            }

            // Admin search and detail views + removed legacy commands
            admin.connect(null, 0);
            admin.call("REGISTER", obj("username", "ops_user", "email", "ops@example.com", "password", "AdminPass123!"));
            promoteAdmin("ops_user");
            admin.call("LOGOUT");
            admin.call("LOGIN", obj("username", "ops_user", "password", "AdminPass123!"));

            for (var removed : List.of("CREATE_FLIGHT", "GET_ADMIN_FLIGHT", "LIST_FLIGHTS")) {
                var res = admin.call(removed);
                assertEquals(400, num(res, "code"));
                assertEquals("E_UNKNOWN_TYPE", str(res, "error"));
            }

            var adminSearch = admin.call("SEARCH_FLIGHTS");
            assertEquals(200, num(adminSearch, "code"));
            assertEquals(5, num(adminSearch, "total"));
            assertTrue(rows(adminSearch, "flights").get(0).has("status"));

            var adminDetail = admin.call("GET_FLIGHT", obj("flightIds", arr("FL-OUT-1")));
            var aView = rows(adminDetail, "flights").get(0);
            assertTrue(aView.has("fares"));
            assertFalse(aView.has("legs"));
            assertFalse(aView.has("segmentFares"));
        }
    }

    @Test
    void roundTripBookingIdempotencyAndBalanceChecks() throws Exception {
        try (var client = new TcpClient(port)) {
            client.connect(null, 0);
            client.call("REGISTER", obj("username", "bob_01", "email", "bob@example.com", "password", "BobPass123!"));

            var draft = obj(
                "contact", obj("email", "bob@example.com"),
                "passengers", arr(obj("fullName", "Bob Nguyen", "birthDate", "1996-04-12", "idNumber", "079096001122")),
                "flights", arr(
                    obj("flightId", "FL-OUT-1", "classType", "ECONOMY"),
                    obj("flightId", "FL-RET-1", "classType", "ECONOMY")));

            var booked = client.call("RESERVE_BOOKING", obj("idempotencyKey", "bk-rt-1", "booking", draft));
            assertEquals(200, num(booked, "code"));
            assertEquals("CONFIRMED", str(booked, "status"));
            String bookingId = str(booked, "bookingId");
            String ticketNo = items(booked, "ticketNumbers").get(0).getAsString();
            assertEquals(96_900_000L, num(booked, "balance"));

            // Identical retry returns cached reply without double-charge
            var retry = client.call("RESERVE_BOOKING", obj("idempotencyKey", "bk-rt-1", "booking", draft));
            assertEquals(200, num(retry, "code"));
            assertEquals(bookingId, str(retry, "bookingId"));
            assertEquals(96_900_000L, num(retry, "balance"));

            // Reusing key with altered input returns 409 E_IDEMPOTENCY_CONFLICT
            var altered = draft.deepCopy();
            child(altered, "contact").addProperty("email", "other@example.com");
            var conflict = client.call("RESERVE_BOOKING", obj("idempotencyKey", "bk-rt-1", "booking", altered));
            assertEquals(409, num(conflict, "code"));
            assertEquals("E_IDEMPOTENCY_CONFLICT", str(conflict, "error"));

            var listBookings = client.call("LIST_BOOKINGS");
            var preview = rows(listBookings, "bookings").get(0);
            assertEquals("RETURN", str(preview, "type"));
            assertEquals("SGN", str(preview, "destination"));

            var ticket = child(client.call("GET_TICKET", obj("ticketNumber", ticketNo)), "ticket");
            assertEquals("OPEN", str(ticket, "status"));
            assertEquals(2, rows(ticket, "coupons").size());
            for (var cp : rows(ticket, "coupons")) assertFalse(cp.has("seatKeys"));

            var tx = rows(client.call("GET_TRANSACTION_HISTORY"), "transactions").get(0);
            assertEquals("BOOKING", str(tx, "kind"));
            assertEquals(ticketNo, items(tx, "ticketNumbers").get(0).getAsString());
            assertEquals(1, rows(server.database().read(), "delivery").size());

            // Insufficient balance returns 402 with status:"FAILED"
            setBalance("bob_01", 100_000L);
            var poor = client.call("RESERVE_BOOKING", obj("idempotencyKey", "bk-poor", "booking", draft));
            assertEquals(402, num(poor, "code"));
            assertEquals("E_INSUFFICIENT_BALANCE", str(poor, "error"));
            assertEquals("FAILED", str(poor, "status"));
            assertEquals(100_000L, num(client.call("GET_BALANCE"), "balance"));
        }
    }

    @Test
    void partialCancelChangeAndExpiredTicketRules() throws Exception {
        try (var client = new TcpClient(port)) {
            client.connect(null, 0);
            client.call("REGISTER", obj("username", "carol_01", "email", "carol@example.com", "password", "CarolPass123!"));

            // 2-passenger one-way booking -> partial cancellation
            var twoPax = client.call("RESERVE_BOOKING", obj(
                "idempotencyKey", "c-2pax",
                "booking", obj(
                    "contact", obj("email", "carol@example.com"),
                    "passengers", arr(
                        obj("fullName", "Carol A", "birthDate", "1995-01-01", "idNumber", "001095000001"),
                        obj("fullName", "Carol B", "birthDate", "1996-02-02", "idNumber", "001096000002")),
                    "flights", arr(obj("flightId", "FL-OUT-1", "classType", "ECONOMY")))));
            assertEquals(200, num(twoPax, "code"));
            String bkId = str(twoPax, "bookingId");
            String t1 = items(twoPax, "ticketNumbers").get(0).getAsString();
            String t2 = items(twoPax, "ticketNumbers").get(1).getAsString();

            var cancelled = client.call("CANCEL_TICKET", obj("ticketNumber", t1, "idempotencyKey", "c-can-1"));
            assertEquals(200, num(cancelled, "code"));
            assertEquals("CANCELLED", str(cancelled, "status"));
            assertEquals(1L, num(child(server.database().read(), "sold"), "FL-OUT-1/ECONOMY"));

            var bk = child(client.call("GET_BOOKING", obj("bookingId", bkId)), "booking");
            assertEquals("PARTIALLY_CANCELLED", str(bk, "status"));

            // Change remaining OPEN ticket to FL-ALT-1
            var changed = client.call("CHANGE_TICKET", obj(
                "ticketNumber", t2,
                "idempotencyKey", "c-chg-1",
                "booking", obj("flights", arr(obj("flightId", "FL-ALT-1", "classType", "ECONOMY")))));
            assertEquals(200, num(changed, "code"));
            assertNotEquals(t2, str(changed, "ticketNumber"));
            assertEquals(0L, num(child(server.database().read(), "sold"), "FL-OUT-1/ECONOMY"));
            assertEquals(1L, num(child(server.database().read(), "sold"), "FL-ALT-1/ECONOMY"));

            // Seed a past-departure OPEN coupon directly to verify live EXPIRED gating
            server.database().transact(state -> {
                var expTicket = obj(
                    "ticketNumber", "7389999999999",
                    "bookingId", "EXP001",
                    "userId", child(child(state, "users"), "carol_01").get("userId"),
                    "issuedAt", now().minusSeconds(3600 * 72).toString(),
                    "contact", obj("email", "carol@example.com"),
                    "passenger", obj("fullName", "Carol Exp", "birthDate", "1995-01-01", "idNumber", "001095000099"),
                    "total", 1_300_000L,
                    "coupons", arr(obj("sequence", 1, "status", "OPEN", "unitPrice", 1_300_000L,
                        "flight", obj("flightId", "FL-EXP-1", "flightNumber", "VN905", "airline", "VN",
                            "origin", "HAN", "destination", "DAD",
                            "departTime", LocalDate.now().minusDays(2) + "T08:00:00+07:00",
                            "arriveTime", LocalDate.now().minusDays(2) + "T09:20:00+07:00",
                            "classType", "ECONOMY"))));
                child(state, "tickets").add("7389999999999", expTicket);
                child(state, "bookings").add("EXP001", obj(
                    "bookingId", "EXP001",
                    "userId", child(child(state, "users"), "carol_01").get("userId"),
                    "contact", obj("email", "carol@example.com"),
                    "flights", arr(obj("flightId", "FL-EXP-1", "flightNumber", "VN905", "airline", "VN",
                        "origin", "HAN", "destination", "DAD",
                        "departTime", LocalDate.now().minusDays(2) + "T08:00:00+07:00",
                        "arriveTime", LocalDate.now().minusDays(2) + "T09:20:00+07:00",
                        "classType", "ECONOMY", "unitPrice", 1_300_000L, "status", "CONFIRMED")),
                    "ticketNumbers", arr("7389999999999"),
                    "status", "CONFIRMED",
                    "total", 1_300_000L,
                    "createdAt", now().minusSeconds(3600 * 72).toString()));
                return null;
            });

            var expView = child(client.call("GET_TICKET", obj("ticketNumber", "7389999999999")), "ticket");
            assertEquals("EXPIRED", str(expView, "status"));

            var expCancel = client.call("CANCEL_TICKET", obj("ticketNumber", "7389999999999", "idempotencyKey", "c-exp-can"));
            assertEquals(409, num(expCancel, "code"));
            assertEquals("E_NOT_CANCELLABLE", str(expCancel, "error"));

            var expChange = client.call("CHANGE_TICKET", obj(
                "ticketNumber", "7389999999999",
                "idempotencyKey", "c-exp-chg",
                "booking", obj("flights", arr(obj("flightId", "FL-OUT-2", "classType", "ECONOMY")))));
            assertEquals(409, num(expChange, "code"));
            assertEquals("E_NOT_CHANGEABLE", str(expChange, "error"));
        }
    }

    @Test
    void adminUpdateDelayCancelImpactAndLiveNotifications() throws Exception {
        String date = LocalDate.now().plusDays(10).toString();
        try (var user = new TcpClient(port); var admin = new TcpClient(port)) {
            user.connect(null, 0);
            user.call("REGISTER", obj("username", "dave_01", "email", "dave@example.com", "password", "DavePass123!"));

            // Non-admin rejected
            assertEquals(403, num(user.call("GET_FLIGHT_IMPACT", obj("flightId", "FL-OUT-1")), "code"));

            var bk = user.call("RESERVE_BOOKING", obj(
                "idempotencyKey", "d-1",
                "booking", obj(
                    "contact", obj("email", "dave@example.com"),
                    "passengers", arr(obj("fullName", "Dave Tran", "birthDate", "1994-06-06", "idNumber", "001094000011")),
                    "flights", arr(obj("flightId", "FL-OUT-1", "classType", "ECONOMY")))));
            String ticketNo = items(bk, "ticketNumbers").get(0).getAsString();
            long balanceAfterBook = num(bk, "balance");

            admin.connect(null, 0);
            admin.call("REGISTER", obj("username", "admin_01", "email", "admin@example.com", "password", "AdminPass123!"));
            promoteAdmin("admin_01");
            admin.call("LOGOUT");
            admin.call("LOGIN", obj("username", "admin_01", "password", "AdminPass123!"));

            // Explicit status/fares/segmentFares/legs rejected with 400 E_VALIDATION
            for (var forbidden : List.of("status", "fares", "segmentFares", "legs")) {
                var bad = admin.call("UPDATE_FLIGHT", obj("flightId", "FL-OUT-1", forbidden, forbidden.equals("status") ? "DELAYED" : arr()));
                assertEquals(400, num(bad, "code"));
                assertEquals("E_VALIDATION", str(bad, "error"));
                assertEquals(forbidden, str(bad, "field"));
            }

            // Route change blocked when seats sold
            var routeLock = admin.call("UPDATE_FLIGHT", obj("flightId", "FL-OUT-1", "origin", "HAN", "destination", "DAD"));
            assertEquals(409, num(routeLock, "code"));
            assertEquals("E_INVALID_ITINERARY", str(routeLock, "error"));

            // Delay triggers auto-DELAYED, coupon sync, and FLIGHT_CHANGED push
            var delayed = admin.call("UPDATE_FLIGHT", obj(
                "flightId", "FL-OUT-1",
                "departTime", date + "T09:00:00+07:00",
                "arriveTime", date + "T11:15:00+07:00"));
            assertEquals(200, num(delayed, "code"));
            assertEquals("DELAYED", str(child(delayed, "flight"), "status"));

            var delayNotif = user.nextNotification(true);
            assertEquals("FLIGHT_CHANGED", str(delayNotif, "event"));
            assertTrue(str(delayNotif, "message").contains("DELAYED"));

            var syncedTicket = child(user.call("GET_TICKET", obj("ticketNumber", ticketNo)), "ticket");
            var syncedDepart = str(child(rows(syncedTicket, "coupons").get(0), "flight"), "departTime");
            assertEquals(date + "T09:00:00+07:00", syncedDepart);

            // Editing an already-DELAYED flight is rejected with 409 E_VALIDATION
            var editDelayed = admin.call("UPDATE_FLIGHT", obj("flightId", "FL-OUT-1", "departTime", date + "T10:00:00+07:00", "arriveTime", date + "T12:15:00+07:00"));
            assertEquals(409, num(editDelayed, "code"));
            assertEquals("E_VALIDATION", str(editDelayed, "error"));

            // Impact preview + cancel flight + automatic refund + idempotent repeat cancel
            var impact = admin.call("GET_FLIGHT_IMPACT", obj("flightId", "FL-OUT-1"));
            assertEquals(200, num(impact, "code"));
            assertEquals(1, num(impact, "affectedBookings"));
            assertEquals(1_600_000L, num(impact, "estimatedRefund"));

            var cancelRes = admin.call("CANCEL_FLIGHT", obj("flightId", "FL-OUT-1", "reason", "Weather"));
            assertEquals(200, num(cancelRes, "code"));
            assertEquals(1, num(cancelRes, "affectedBookings"));

            var cancelNotif = user.nextNotification(true);
            assertEquals("FLIGHT_CHANGED", str(cancelNotif, "event"));
            assertTrue(str(cancelNotif, "message").contains("CANCELLED"));
            assertEquals(balanceAfterBook + 1_600_000L, num(user.call("GET_BALANCE"), "balance"));

            var repeatCancel = admin.call("CANCEL_FLIGHT", obj("flightId", "FL-OUT-1", "reason", "Duplicate"));
            assertEquals(200, num(repeatCancel, "code"));
            assertEquals(0, num(repeatCancel, "affectedBookings"));

            var hist = user.call("GET_NOTIFICATION_HISTORY", obj("offset", 0, "limit", 10));
            assertEquals(200, num(hist, "code"));
            assertEquals(2, items(hist, "notifications").size());
            for (var n : rows(hist, "notifications")) assertEquals("FLIGHT_CHANGED", str(n, "event"));
        }
    }

    @Test
    void concurrentLastSeatRacePreventsOverbooking() throws Exception {
        try (var c1 = new TcpClient(port); var c2 = new TcpClient(port)) {
            c1.connect(null, 0);
            c2.connect(null, 0);
            c1.call("REGISTER", obj("username", "racer_1", "email", "r1@example.com", "password", "RacePass123!"));
            c2.call("REGISTER", obj("username", "racer_2", "email", "r2@example.com", "password", "RacePass123!"));

            var gate = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            try {
                Callable<JsonObject> task1 = () -> {
                    gate.await();
                    return c1.call("RESERVE_BOOKING", obj(
                        "idempotencyKey", "race-1",
                        "booking", obj(
                            "contact", obj("email", "r1@example.com"),
                            "passengers", arr(obj("fullName", "Racer One", "birthDate", "2000-01-01", "idNumber", "001200000001")),
                            "flights", arr(obj("flightId", "FL-OUT-1", "classType", "BUSINESS")))));
                };
                Callable<JsonObject> task2 = () -> {
                    gate.await();
                    return c2.call("RESERVE_BOOKING", obj(
                        "idempotencyKey", "race-2",
                        "booking", obj(
                            "contact", obj("email", "r2@example.com"),
                            "passengers", arr(obj("fullName", "Racer Two", "birthDate", "2000-01-02", "idNumber", "001200000002")),
                            "flights", arr(obj("flightId", "FL-OUT-1", "classType", "BUSINESS")))));
                };
                var f1 = pool.submit(task1);
                var f2 = pool.submit(task2);
                gate.countDown();
                var res = List.of(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS));

                long okCount = res.stream().filter(r -> num(r, "code") == 200).count();
                long soldOutCount = res.stream().filter(r -> num(r, "code") == 409 && "E_SOLD_OUT".equals(str(r, "error"))).count();
                assertEquals(1, okCount, "Exactly one racer must succeed: " + res);
                assertEquals(1, soldOutCount, "Exactly one racer must get 409 E_SOLD_OUT: " + res);
                assertEquals(1L, num(child(server.database().read(), "sold"), "FL-OUT-1/BUSINESS"));
            } finally {
                pool.shutdownNow();
            }
        }
    }

    @Test
    void sessionResumeReplaysUnacknowledgedNotification() throws Exception {
        String savedSession;
        long preNotifAck;
        long pushedSeq;
        String expectedMessage;

        try (var user = new TcpClient(port); var admin = new TcpClient(port)) {
            user.connect(null, 0);
            savedSession = user.sessionId;
            user.call("REGISTER", obj("username", "erin_01", "email", "erin@example.com", "password", "ErinPass123!"));
            user.call("RESERVE_BOOKING", obj(
                "idempotencyKey", "e-1",
                "booking", obj(
                    "contact", obj("email", "erin@example.com"),
                    "passengers", arr(obj("fullName", "Erin Le", "birthDate", "1997-07-07", "idNumber", "001097000022")),
                    "flights", arr(obj("flightId", "FL-OUT-1", "classType", "ECONOMY")))));

            admin.connect(null, 0);
            admin.call("REGISTER", obj("username", "adm_erin", "email", "ae@example.com", "password", "AdminPass123!"));
            promoteAdmin("adm_erin");
            admin.call("LOGOUT");
            admin.call("LOGIN", obj("username", "adm_erin", "password", "AdminPass123!"));

            preNotifAck = user.ack;
            admin.call("CANCEL_FLIGHT", obj("flightId", "FL-OUT-1", "reason", "Resume check"));

            // Receive notification WITHOUT advancing ack, then simulate unclean TCP RST drop
            var pushed = user.nextNotification(false);
            pushedSeq = num(pushed, "seq");
            expectedMessage = str(pushed, "message");
            assertEquals("FLIGHT_CHANGED", str(pushed, "event"));
            user.socket.setSoLinger(true, 0);
        }

        // Wait briefly for server to detach the dropped socket cleanly
        Thread.sleep(150);

        try (var resumed = new TcpClient(port)) {
            var reply = resumed.connect(savedSession, preNotifAck);
            assertEquals(200, num(reply, "code"));
            assertEquals(savedSession, str(reply, "sessionId"));

            var replayed = resumed.nextNotification(true);
            assertEquals(pushedSeq, num(replayed, "seq"));
            assertEquals("FLIGHT_CHANGED", str(replayed, "event"));
            assertEquals(expectedMessage, str(replayed, "message"));
        }
    }

    @Test
    void databaseMigrationAndMonthlySeeding() throws Exception {
        Path legacyDb = tempDir.resolve("legacy.db");
        var legacyState = obj(
            "users", obj(),
            "airports", obj("HAN", obj("iataCode", "HAN", "name", "Noi Bai", "city", "Hanoi", "country", "Vietnam"),
                "SGN", obj("iataCode", "SGN", "name", "Tan Son Nhat", "city", "HCMC", "country", "Vietnam")),
            "airlines", obj("VN", obj("code", "VN", "name", "Vietnam Airlines", "note", "old note")),
            "flights", obj("FL-LEG-1", obj(
                "flightId", "FL-LEG-1", "flightNumber", "VN100", "airline", "VN",
                "operatingDate", "2027-01-10", "status", "SCHEDULED",
                "legs", arr(obj("position", 1, "origin", "HAN", "destination", "SGN",
                    "departTime", "2027-01-10T08:00:00+07:00", "arriveTime", "2027-01-10T10:15:00+07:00")),
                "segmentFares", arr(
                    obj("origin", "HAN", "destination", "SGN", "classType", "ECONOMY", "seatCount", 10, "price", 1_500_000L),
                    obj("origin", "HAN", "destination", "SGN", "classType", "FIRST", "seatCount", 2, "price", 9_000_000L)),
                "baggageOptions", arr(), "extraServiceOptions", arr(), "airlineNote", "remove me")),
            "bookings", obj(),
            "tickets", obj("7380000000001", obj("ticketNumber", "7380000000001",
                "coupons", arr(obj("sequence", 1, "status", "OPEN", "seatKeys", arr("FL-LEG-1/ECONOMY/1"))))),
            "transactions", arr(),
            "events", arr(),
            "outcomes", obj("k1", obj("input", obj("booking", obj("flights", arr(
                obj("flightId", "FL-LEG-1", "startLeg", 1, "endLeg", 1, "classType", "ECONOMY", "airline", "VN")))), "reply", obj())),
            "sold", obj("FL-LEG-1/ECONOMY/1", 2),
            "delivery", arr(),
            "nextTicket", 7380000000002L);

        try (var conn = DriverManager.getConnection("jdbc:sqlite:" + legacyDb);
             var stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE store (id INTEGER PRIMARY KEY CHECK(id=1), body TEXT NOT NULL)");
            try (var ps = conn.prepareStatement("INSERT INTO store(id, body) VALUES(1, ?)")) {
                ps.setString(1, JSON.toJson(legacyState));
                ps.executeUpdate();
            }
        }

        try (var migrated = new Database(legacyDb.toString())) {
            var s = migrated.read();
            assertFalse(child(child(s, "airlines"), "VN").has("note"));
            var fl = child(child(s, "flights"), "FL-LEG-1");
            assertFalse(fl.has("legs"));
            assertFalse(fl.has("segmentFares"));
            assertFalse(fl.has("baggageOptions"));
            assertFalse(fl.has("extraServiceOptions"));
            assertFalse(fl.has("airlineNote"));
            assertEquals("HAN", str(fl, "origin"));
            assertEquals(1, items(fl, "fares").size());
            assertEquals("ECONOMY", str(rows(fl, "fares").get(0), "classType"));
            assertEquals(2L, num(child(s, "sold"), "FL-LEG-1/ECONOMY"));
            assertFalse(child(s, "sold").has("FL-LEG-1/ECONOMY/1"));
            assertFalse(rows(child(child(s, "tickets"), "7380000000001"), "coupons").get(0).has("seatKeys"));
            var pick = rows(child(child(child(child(s, "outcomes"), "k1"), "input"), "booking"), "flights").get(0);
            assertFalse(pick.has("startLeg"));
            assertFalse(pick.has("endLeg"));
            assertFalse(pick.has("airline"));
        }

        // Fresh DB: confirm MonthlySchedule seeds valid direct flights (ECONOMY/BUSINESS only)
        Path freshDb = tempDir.resolve("seeded.db");
        try (var fresh = new Database(freshDb.toString())) {
            int added = MonthlySchedule.populate(fresh, YearMonth.of(2027, 2));
            assertTrue(added > 0);
            for (var flight : entries(fresh.read(), "flights")) {
                assertFalse(flight.has("legs"));
                assertFalse(flight.has("segmentFares"));
                assertTrue(flight.has("fares"));
            }
        }
    }
}
