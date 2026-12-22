package flight.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.*;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static flight.client.Jsons.*;

final class FlightSearch {
    private static final String[] COLUMNS = {"Flight", "Airline", "Route", "Departure", "Arrival", "Class", "Per passenger", "Seats"};
    private static final int PAGE_SIZE = 8;
    final JPanel page;
    private final FlightWindow window;
    private final JTextField origin = Ui.text("", 5);
    private final JTextField destination = Ui.text("", 5);
    private final JComboBox<String> mode = new JComboBox<>(new String[]{"One-way", "Return"});
    private final DateField outboundDate = new DateField("", 10);
    private final DateField returnDate = new DateField("", 10);
    private final JPanel returnDateField = Ui.field("Return date", returnDate);
    private final JTextField airline = Ui.text("", 6);
    private final JTable flights = Ui.table(COLUMNS);
    private final DefaultListModel<String> tripRows = new DefaultListModel<>();
    private final JList<String> trip = new JList<>(tripRows);
    private final JLabel tripTitle = Ui.title("Selected flights");
    private final JLabel resultsTitle = Ui.title("Outbound flights");
    private final JButton select = Ui.button("Select outbound", this::selectFlight);
    private final JButton searchReturn = Ui.button("Search return", this::searchReturn);
    private final JButton reserve = Ui.button("Continue to booking", this::checkout);
    private final JButton remove = Ui.button("Remove", this::removeSelected);
    private final JButton previous = Ui.button("Previous", this::previousPage);
    private final JButton next = Ui.button("Next", this::nextPage);
    private final ArrayDeque<Integer> offsets = new ArrayDeque<>();
    private final List<Fare> selected = new ArrayList<>();
    private List<Fare> results = List.of();
    private JsonObject filter;
    private int offset;
    private int pageFlights;
    private JsonObject exchange;
    private boolean returnResults;
    private long searchVersion;

    FlightSearch(FlightWindow window) {
        this.window = window;
        flights.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        flights.getSelectionModel().addListSelectionListener(event -> updateButtons());
        trip.setVisibleRowCount(2);
        trip.setFont(Ui.FONT);
        trip.getSelectionModel().addListSelectionListener(event -> updateButtons());

        var submit = Ui.button("Search flights", this::search);
        submit.setForeground(Ui.BLUE);
        var controls = Ui.stack(
            Ui.row(Ui.field("Trip", mode), Ui.field("From", origin), Ui.field("To", destination),
                Ui.button("Swap airports", this::swapAirports),
                Ui.field("Outbound date", outboundDate), returnDateField, Ui.field("Airline", airline)),
            Ui.row(submit, searchReturn, Ui.button("Airports", this::airports)));
        origin.addActionListener(event -> search());
        destination.addActionListener(event -> search());
        outboundDate.addActionListener(event -> search());
        returnDate.addActionListener(event -> {
            if (selected.isEmpty()) search();
            else searchReturn();
        });
        airline.addActionListener(event -> search());
        mode.addActionListener(event -> {
            clearSelection();
            updateButtons();
        });

        var actions = Ui.row(Ui.button("Flight details", this::showFlight), Ui.button("Compare", this::compare),
            select, previous, next);
        var overview = new JPanel(new BorderLayout(0, 5));
        overview.setOpaque(false);
        overview.add(Ui.row(resultsTitle), BorderLayout.NORTH);
        overview.add(Ui.tableScroll(flights, 310), BorderLayout.CENTER);
        overview.add(actions, BorderLayout.SOUTH);

        var tripPanel = new JPanel(new BorderLayout(0, 5));
        tripPanel.setOpaque(false);
        tripPanel.add(tripTitle, BorderLayout.NORTH);
        tripPanel.add(new JScrollPane(trip), BorderLayout.CENTER);
        tripPanel.add(Ui.row(remove, Ui.button("Clear", this::clearTrip), reserve), BorderLayout.SOUTH);
        page = Ui.page(controls, overview, tripPanel);
        updateButtons();
    }

    private boolean isReturn() {
        return mode.getSelectedIndex() == 1;
    }

    private void swapAirports() {
        String from = origin.getText();
        origin.setText(destination.getText());
        destination.setText(from);
        clearTrip();
    }

    private void updateButtons() {
        reserve.setEnabled(selected.size() == (isReturn() ? 2 : 1));
        remove.setEnabled(trip.getSelectedIndex() >= 0);
        previous.setEnabled(!offsets.isEmpty());
        next.setEnabled(pageFlights == PAGE_SIZE);
        returnDateField.setVisible(isReturn());
        searchReturn.setVisible(isReturn());
        searchReturn.setEnabled(!selected.isEmpty());
        select.setEnabled(flights.getSelectedRowCount() == 1);
        select.setText(returnResults ? "Select return" : "Select outbound");
        resultsTitle.setText(returnResults ? "Return flights" : "Outbound flights");
    }

    void exchange(JsonObject ticket) {
        clearTrip();
        exchange = ticket;
        mode.setSelectedIndex(0);
        tripTitle.setText("Change ticket " + str(ticket, "ticketNumber"));
    }

    void clearTrip() {
        clearSelection();
        exchange = null;
        tripTitle.setText("Selected flights");
    }

    private void clearSelection() {
        selected.clear();
        tripRows.clear();
        ++searchVersion;
        returnResults = false;
        invalidateResults();
    }

    private void search() {
        var request = obj("origin", upper(origin.getText()), "destination", upper(destination.getText()));
        if (str(request, "origin").length() != 3 || str(request, "destination").length() != 3) {
            window.status("Select an origin and destination");
            return;
        }
        try {
            var outbound = date(outboundDate);
            if (outbound != null) request.addProperty("departDate", outbound.toString());
            if (isReturn()) {
                var back = date(returnDate);
                if (outbound != null && back != null && back.isBefore(outbound)) {
                    window.status("Return date precedes the outbound date");
                    return;
                }
            }
        } catch (java.time.DateTimeException error) {
            window.status("Invalid departure date");
            return;
        }
        if (!airline.getText().isBlank()) request.addProperty("airline", upper(airline.getText()));
        clearSelection();
        load(request, 0, false, () -> {});
    }

    private static LocalDate date(DateField input) {
        String value = input.getText().strip();
        return value.isEmpty() ? null : LocalDate.parse(value);
    }

    private void searchReturn() {
        if (!isReturn() || selected.isEmpty()) return;
        var outbound = selected.get(0).preview();
        var request = obj("origin", str(outbound, "destination"), "destination", str(outbound, "origin"));
        try {
            LocalDate arrival = OffsetDateTime.parse(str(outbound, "arriveTime")).toLocalDate();
            LocalDate back = date(returnDate);
            if (back == null) {
                back = arrival;
                returnDate.setText(back.toString());
            }
            if (back.isBefore(arrival)) {
                window.status("Return date precedes outbound arrival");
                return;
            }
            request.addProperty("departDate", back.toString());
        } catch (java.time.DateTimeException error) {
            window.status("Invalid return date");
            return;
        }
        if (!airline.getText().isBlank()) request.addProperty("airline", upper(airline.getText()));
        load(request, 0, true, offsets::clear);
    }

    private void previousPage() {
        if (!offsets.isEmpty()) load(filter, offsets.peek(), returnResults, offsets::pop);
    }

    private void nextPage() {
        if (pageFlights == 0) return;
        int preceding = offset;
        load(filter, offset + pageFlights, returnResults, () -> offsets.push(preceding));
    }

    private void load(JsonObject criteria, int start, boolean returning, Runnable navigation) {
        var request = obj("filter", criteria, "offset", start, "limit", PAGE_SIZE);
        long version = searchVersion;
        var outbound = returning ? selected.get(0).preview() : null;
        window.submit(() -> window.call("SEARCH_FLIGHTS", request), reply -> {
            if (version != searchVersion) return;
            results = fares(reply).stream().filter(fare -> outbound == null || connects(outbound, fare.preview())).toList();
            filter = criteria;
            offset = start;
            returnResults = returning;
            pageFlights = rows(reply, "flights").size();
            navigation.run();
            Ui.model(flights, COLUMNS, results.stream().map(Fare::tableRow).toList());
            if (results.isEmpty()) window.status("No flights found");
            updateButtons();
        });
    }

    private static boolean connects(JsonObject outbound, JsonObject returning) {
        return str(outbound,"destination").equals(str(returning,"origin"))
            && str(outbound,"origin").equals(str(returning,"destination"))
            && OffsetDateTime.parse(str(returning,"departTime")).isAfter(OffsetDateTime.parse(str(outbound,"arriveTime")));
    }

    static List<Fare> fares(JsonObject response) {
        return rows(response, "flights").stream()
            .flatMap(flight -> rows(flight, "classes").stream().map(cabin -> new Fare(flight, cabin)))
            .toList();
    }

    private void invalidateResults() {
        results = List.of();
        filter = null;
        pageFlights = 0;
        offsets.clear();
        Ui.model(flights, COLUMNS, List.of());
        updateButtons();
    }

    private void selectFlight() {
        int row = flights.getSelectedRow();
        if (row < 0 || flights.getSelectedRowCount() != 1) {
            window.status("Select one flight");
            return;
        }
        Fare fare = results.get(flights.convertRowIndexToModel(row));
        if (fare.available() == 0) {
            window.status("No seats available");
            return;
        }
        if (returnResults) {
            if (selected.isEmpty() || !connects(selected.get(0).preview(), fare.preview())) {
                window.status("Return flight must depart after outbound arrival");
                return;
            }
            if (selected.size() == 2) selected.set(1, fare);
            else selected.add(fare);
        } else {
            selected.clear();
            selected.add(fare);
        }
        showTrip();
        if (!returnResults && isReturn()) searchReturn();
    }

    private void showTrip() {
        tripRows.clear();
        for (int i = 0; i < selected.size(); ++i)
            tripRows.addElement((i == 0 ? "Outbound  ·  " : "Return  ·  ") + selected.get(i).label());
        updateButtons();
    }

    private void removeSelected() {
        int index = trip.getSelectedIndex();
        if (index < 0) return;
        if (index == 0) clearSelection();
        else {
            selected.remove(index);
            showTrip();
        }
    }

    private void showFlight() {
        int index = flights.getSelectedRow();
        if (index < 0) return;
        var offer = results.get(flights.convertRowIndexToModel(index));
        window.submit(() -> details(List.of(offer)).get(0), flight -> FlightDetails.show(window.frame, flight));
    }

    private void compare() {
        int[] indices = flights.getSelectedRows();
        if (indices.length != 2) {
            window.status("Select two flights");
            return;
        }
        Fare first = results.get(flights.convertRowIndexToModel(indices[0]));
        Fare second = results.get(flights.convertRowIndexToModel(indices[1]));
        if (first.id().equals(second.id())) {
            window.status("Select two different flights");
            return;
        }
        var criteria = filter;
        window.submit(() -> {
            var full = details(List.of(first, second));
            var benchmarks = new ArrayList<JsonObject>();
            for (String mode : List.of("MIN", "AVERAGE", "MAX"))
                benchmarks.add(window.call("GET_FLIGHT_STATS", obj("filter", criteria, "sampling", mode)));
            return comparison(full.get(0), full.get(1), benchmarks);
        }, rows -> {
            String[] columns = {"Metric", str(first.preview(), "flightNumber"), str(second.preview(), "flightNumber"),
                "Minimum", "Average", "Maximum"};
            var table = Ui.table(columns);
            Ui.model(table, columns, rows);
            Ui.show(window.frame, "Flight comparison", Ui.tableScroll(table, 234));
        });
    }

    private static List<Object[]> comparison(JsonObject first, JsonObject second, List<JsonObject> benchmark) {
        var result = new ArrayList<Object[]>();
        for (String[] metric : List.of(new String[]{"Departure", "departTime"}, new String[]{"Arrival", "arriveTime"}))
            result.add(new Object[]{metric[0], str(first, metric[1]), str(second, metric[1]), "", "", ""});
        result.add(metric("Duration", duration(first), duration(second), benchmark, "DURATION", ""));
        result.add(metric("Stops", rows(first, "legs").size() - 1, rows(second, "legs").size() - 1, benchmark, "STOPS", ""));
        for (String type : List.of("ECONOMY", "BUSINESS", "FIRST")) {
            String a = fare(first, type);
            String b = fare(second, type);
            if (!a.isEmpty() || !b.isEmpty()) result.add(metric(type, a, b, benchmark, "FARE", type));
        }
        return result;
    }

    private static Object[] metric(String title, Object first, Object second, List<JsonObject> stats, String kind, String cabin) {
        Object[] row = {title, first, second, "", "", ""};
        for (int i = 0; i < stats.size(); ++i)
            for (var value : rows(stats.get(i), "stats"))
                if (str(value, "metric").equals(kind) && str(value, "classType").equals(cabin))
                    row[i + 3] = switch (kind) {
                        case "FARE" -> vnd(num(value, "value"));
                        case "DURATION" -> time(Math.round(value.get("value").getAsDouble()));
                        default -> str(value, "value");
                    };
        return row;
    }

    private static String time(long minutes) { return minutes / 60 + "h " + minutes % 60 + "m"; }

    private static String duration(JsonObject flight) {
        return time(Duration.between(OffsetDateTime.parse(str(flight, "departTime")),
            OffsetDateTime.parse(str(flight, "arriveTime"))).toMinutes());
    }

    private static String fare(JsonObject flight, String cabin) {
        return rows(flight, "classes").stream().filter(row -> str(row, "classType").equals(cabin))
            .findFirst().map(row -> vnd(num(row, "price"))).orElse("");
    }

    private void airports() {
        window.submit(() -> window.call("LIST_AIRPORTS", obj("offset", 0, "limit", 50)), reply -> {
            String[] columns = {"Code", "Airport", "City", "Country"};
            var table = Ui.table(columns);
            var airports = rows(reply, "airports");
            Ui.model(table, columns, airports.stream().map(row -> new Object[]{str(row, "iataCode"), str(row, "name"),
                str(row, "city"), str(row, "country")}).toList());
            var buttons = Ui.row(Ui.button("Set origin", () -> pickAirport(table, airports, origin)),
                Ui.button("Set destination", () -> pickAirport(table, airports, destination)));
            Ui.show(window.frame, "Airports", Ui.page(null, Ui.tableScroll(table, 250), buttons));
        });
    }

    private static void pickAirport(JTable table, List<JsonObject> airports, JTextField field) {
        int selected = table.getSelectedRow();
        if (selected < 0) return;
        field.setText(str(airports.get(table.convertRowIndexToModel(selected)), "iataCode"));
        SwingUtilities.getWindowAncestor(table).dispose();
    }

    private List<JsonObject> details(List<Fare> selections) throws Exception {
        var ids = new JsonArray();
        for (var selection : selections) ids.add(selection.id());
        List<JsonObject> result = new ArrayList<>();
        for (var id : ids)
            result.addAll(rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights"));
        return result;
    }

    private void checkout() {
        if (!window.signedIn()) {
            window.status("Sign in required");
            return;
        }
        var copy = List.copyOf(selected);
        var original = exchange;
        if (copy.size() != (isReturn() ? 2 : 1)) return;
        int count = 1;
        if (original == null) {
            int seats = (int) copy.stream().mapToLong(Fare::available).min().orElse(0);
            if (seats == 0) {
                window.status("No seats available");
                return;
            }
            var passengers = new JSpinner(new SpinnerNumberModel(1, 1, Math.min(6, seats), 1));
            if (!Ui.confirm(window.frame, "Passengers", Ui.form("Passenger count", passengers), "Continue")) return;
            count = ((Number) passengers.getValue()).intValue();
        }
        int travelers = count;
        window.submit(() -> new Checkout(window, copy, details(copy), original, travelers,
            num(window.call("GET_BALANCE"), "balance")), checkout -> checkout.show(() -> {
                clearTrip();
                window.showTickets();
            }));
    }

    record Fare(JsonObject preview, JsonObject cabinDetail) {
        String id() { return str(preview, "flightId"); }
        String cabin() { return str(cabinDetail, "classType"); }
        long unitFare() { return num(cabinDetail, "price"); }
        long available() { return num(cabinDetail, "seatCount"); }
        String label() { return str(preview, "flightNumber") + "  ·  " + route(preview) + "  ·  "
            + str(preview, "departTime") + "  ·  " + cabin(); }
        Object[] tableRow() {
            return new Object[]{str(preview, "flightNumber"), str(preview, "airline"), route(preview),
                str(preview, "departTime"), str(preview, "arriveTime"), cabin(), vnd(unitFare()), available()};
        }
    }
}
