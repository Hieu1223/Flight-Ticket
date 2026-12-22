package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.*;
import java.awt.print.PrinterException;
import java.text.MessageFormat;
import java.util.List;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Function;

import static flight.client.Jsons.*;

final class AccountViews {
    private static final String[] EVENTS = {"Title", "Message", "Time"};
    private static final String[] COUPONS = {"Flight", "Airline", "Route", "Class", "Status"};
    final JPanel bookings;
    final JPanel tickets;
    final JPanel wallet;
    final JPanel notifications;
    private final FlightWindow window;
    private final Page reservations;
    private final Page documents;
    private final Page history;
    private final JLabel balance = new JLabel();
    private final JTable eventTable = Ui.table(EVENTS);

    AccountViews(FlightWindow window) {
        this.window = window;
        reservations = new Page("LIST_BOOKINGS", "bookings", new String[]{"Booking", "Route", "Type", "Status", "Passengers", "Created"},
            row -> new Object[]{str(row, "bookingId"), route(row), str(row, "type"), str(row, "status"), num(row, "passengerCount"),
                str(row, "createdAt")});
        documents = new Page("LIST_TICKETS", "tickets", new String[]{"Ticket", "Booking", "Passenger", "Issued"},
            row -> new Object[]{str(row, "ticketNumber"), str(row, "bookingId"), str(child(row, "passenger"), "fullName"), str(row, "issuedAt")});
        history = new Page("GET_TRANSACTION_HISTORY", "transactions", new String[]{"Transaction", "Type", "Booking", "Amount", "Date"},
            row -> new Object[]{str(row, "transactionId"), str(row, "kind"), str(row, "bookingId"), vnd(num(row, "amount")),
                str(row, "createdAt")});
        bookings = reservations.build(Ui.row(Ui.title("Bookings")), Ui.button("Details", this::showBooking));
        tickets = documents.build(Ui.row(Ui.title("Tickets")), Ui.button("Details", () -> withTicket(this::showTicket)),
            Ui.button("Cancel ticket", () -> withTicket(this::cancel)), Ui.button("Change ticket", () -> withTicket(this::change)),
            Ui.button("Print ticket", () -> withTicket(this::print)));
        balance.setFont(Ui.FONT.deriveFont(Font.BOLD, 20f));
        wallet = history.build(Ui.row(Ui.title("Wallet"), balance));
        var openNotification = Ui.button("Read notification", this::readNotification);
        openNotification.setEnabled(false);
        eventTable.getSelectionModel().addListSelectionListener(event -> openNotification.setEnabled(eventTable.getSelectedRow() >= 0));
        notifications = Ui.page(Ui.row(Ui.title("Notifications")), new JScrollPane(eventTable), Ui.row(openNotification));
    }

    void refreshSelected(Component tab) {
        if (tab == bookings) reservations.load();
        if (tab == tickets) documents.load();
        if (tab == wallet) history.load();
    }

    void clear() {
        for (var page : List.of(reservations, documents, history)) page.clear();
        Ui.model(eventTable, EVENTS, List.of());
        balance.setText("");
    }

    void addNotification(JsonObject event) {
        var model = (javax.swing.table.DefaultTableModel) eventTable.getModel();
        String title = str(event, "title");
        String message = str(event, "message");
        if (title.isBlank()) title = str(event, "event").replace('_', ' ');
        if (title.isBlank()) title = "Notification";
        if (message.isBlank() && event.has("flightId")) {
            message = String.join(" · ", List.of("flightId", "status", "departTime", "reason").stream()
                .map(field -> str(event, field)).filter(value -> !value.isBlank()).toList());
        }
        model.insertRow(0, new Object[]{title, message, str(event, "createdAt")});
    }

    private void readNotification() {
        int row = eventTable.getSelectedRow();
        if (row < 0) return;
        var body = new JTextArea(eventTable.getValueAt(row, 1).toString(), 5, 42);
        body.setEditable(false);
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        Ui.show(window.frame, eventTable.getValueAt(row, 0).toString(), new JScrollPane(body));
    }

    private void showBooking() {
        var row = reservations.selection();
        if (row == null) return;
        window.submit(() -> window.call("GET_BOOKING", obj("bookingId", str(row, "bookingId"), "offset", 0, "limit", 10)),
            this::bookingDetails);
    }

    private void bookingDetails(JsonObject response) {
        var booking = child(response, "booking");
        var contact = child(booking, "contact");
        String[] flights = {"Flight", "Route", "Departure", "Arrival", "Class", "Status"};
        String[] passengers = {"Ticket", "Passenger"};
        var flightTable = Ui.table(flights);
        var people = Ui.table(passengers);
        Ui.model(flightTable, flights, rows(booking, "flights").stream().map(row -> new Object[]{str(row, "flightNumber"),
            route(row), str(row, "departTime"), str(row, "arriveTime"), str(row, "classType"), str(row, "status")}).toList());
        Ui.model(people, passengers, rows(response, "tickets").stream().map(row -> new Object[]{str(row, "ticketNumber"),
            str(child(row, "passenger"), "fullName")}).toList());
        Ui.show(window.frame, "Booking " + str(booking, "bookingId"), Ui.stack(
            Ui.form("Status", new JLabel(str(booking, "status")), "Total", new JLabel(vnd(num(booking, "total"))),
                "Email", new JLabel(str(contact, "email")), "Phone", new JLabel(str(contact, "phone"))),
            Ui.tableScroll(flightTable, 180), Ui.tableScroll(people, 140)));
    }

    private void withTicket(java.util.function.Consumer<JsonObject> action) {
        var ticket = documents.selection();
        if (ticket != null) action.accept(ticket);
    }

    private JTable couponTable(JsonObject ticket) {
        var table = Ui.table(COUPONS);
        Ui.model(table, COUPONS, rows(ticket, "coupons").stream().map(row -> {
            var flight = child(row, "flight");
            return new Object[]{str(flight, "flightNumber"), str(flight, "airline"), route(flight), str(flight, "classType"),
                str(row, "status")};
        }).toList());
        return table;
    }

    private void showTicket(JsonObject ticket) {
        Ui.show(window.frame, "Ticket " + str(ticket, "ticketNumber"), Ui.stack(
            Ui.form("Passenger", new JLabel(str(child(ticket, "passenger"), "fullName")),
                "Booking", new JLabel(str(ticket, "bookingId")), "Issued", new JLabel(str(ticket, "issuedAt"))),
            Ui.tableScroll(couponTable(ticket), 180)));
    }

    private void cancel(JsonObject ticket) {
        var id = str(ticket, "ticketNumber");
        if (!Ui.confirm(window.frame, "Cancel ticket", "Ticket " + id, "Cancel ticket")) return;
        window.submit(() -> window.call("CANCEL_TICKET", obj("ticketNumber", id,
            "idempotencyKey", UUID.randomUUID().toString())), reply -> {
            long refund = reply.has("transaction") && reply.get("transaction").isJsonObject()
                ? num(child(reply, "transaction"), "amount") : 0;
            Ui.show(window.frame, "Ticket " + id, Ui.form("Refund", new JLabel(vnd(refund)),
                "Wallet balance", new JLabel(vnd(num(reply, "balance")))));
            documents.load();
        });
    }

    private void change(JsonObject ticket) {
        if (rows(ticket, "coupons").stream().anyMatch(row -> !"OPEN".equals(str(row, "status")))) {
            window.status("Ticket cannot be changed");
            return;
        }
        window.changeTicket(ticket);
    }

    private void print(JsonObject ticket) {
        var table = couponTable(ticket);
        var passenger = str(child(ticket, "passenger"), "fullName");
        var footer = "Booking " + str(ticket, "bookingId") + "  ·  " + str(ticket, "issuedAt");
        try {
            table.print(JTable.PrintMode.FIT_WIDTH,
                printText("Ticket " + str(ticket, "ticketNumber") + "  ·  " + passenger), printText(footer));
        } catch (PrinterException | HeadlessException error) {
            Ui.error(window.frame, "Printer unavailable");
        }
    }

    private static MessageFormat printText(String text) {
        return new MessageFormat("'" + text.replace("'", "''") + "'");
    }

    private final class Page {
        private static final int LIMIT = 12;
        final String command;
        final String key;
        final String[] columns;
        final Function<JsonObject, Object[]> mapper;
        final JTable table;
        final ArrayDeque<Integer> history = new ArrayDeque<>();
        final JButton previous = Ui.button("Previous", this::previous);
        final JButton next = Ui.button("Next", this::next);
        List<JsonObject> records = List.of();
        int offset;

        Page(String command, String key, String[] columns, Function<JsonObject, Object[]> mapper) {
            this.command = command;
            this.key = key;
            this.columns = columns;
            this.mapper = mapper;
            table = Ui.table(columns);
            updateButtons();
        }

        JPanel build(Component heading, Component... actions) {
            var footer = Ui.row(actions);
            footer.add(Ui.button("Refresh", this::load));
            footer.add(previous);
            footer.add(next);
            return Ui.page(heading, new JScrollPane(table), footer);
        }

        void clear() {
            records = List.of();
            history.clear();
            offset = 0;
            Ui.model(table, columns, List.of());
            updateButtons();
        }

        void load() { fetch(offset, () -> {}); }
        void previous() { if (!history.isEmpty()) fetch(history.peek(), history::pop); }
        void next() {
            int current = offset;
            if (!records.isEmpty()) fetch(offset + records.size(), () -> history.push(current));
        }

        private void fetch(int start, Runnable navigation) {
            window.submit(() -> window.call(command, obj("offset", start, "limit", LIMIT)), response -> {
                records = rows(response, key);
                offset = start;
                navigation.run();
                Ui.model(table, columns, records.stream().map(mapper).toList());
                if (response.has("balance")) balance.setText(vnd(num(response, "balance")));
                updateButtons();
            });
        }

        JsonObject selection() {
            int index = table.getSelectedRow();
            return index < 0 ? null : records.get(table.convertRowIndexToModel(index));
        }

        void updateButtons() {
            previous.setEnabled(!history.isEmpty());
            next.setEnabled(records.size() == LIMIT);
        }
    }
}
