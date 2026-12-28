package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.*;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static flight.client.Jsons.*;

final class FlightSearch {
    private static final String[] COLUMNS = {"Airline", "Flight", "Time"};
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final int PAGE_SIZE = 8;

    final JPanel page;
    private final FlightWindow window;
    private final JComboBox<Airport> origin = new JComboBox<>();
    private final JComboBox<Airport> destination = new JComboBox<>();
    private final DateField outboundDate = new DateField(LocalDate.now().toString(), 10);
    private final JSpinner passengers = new JSpinner(new SpinnerNumberModel(1, 1, 6, 1));
    private final JRadioButton oneWay = new JRadioButton("One-way", true);
    private final JRadioButton returnTrip = new JRadioButton("Return");
    private final JTable flights = Ui.table(COLUMNS);
    private final JComboBox<Fare> cabin = new JComboBox<>();
    private final JLabel tripTitle = Ui.title("Your selection");
    private final JLabel resultsTitle = new JLabel("Results");
    private final JButton showDetails = Ui.button("View details", this::showFlight);
    private final JButton select = Ui.button("Select", this::selectCurrentFare);
    private final JButton continueBooking = Ui.button("Continue", this::checkout);
    private final JButton previous = Ui.button("Previous", this::previousPage);
    private final JButton compare = Ui.button("Compare", this::compareFlights);
    private final JButton next = Ui.button("Next", this::nextPage);
    private final JToggleButton outboundSlot = new JToggleButton("Outbound", true);
    private final JToggleButton returnSlot = new JToggleButton("Return");
    private final JPanel outboundCard = new JPanel(new BorderLayout(0, 8));
    private final JPanel returnCard = new JPanel(new BorderLayout(0, 8));
    private final ArrayDeque<Integer> offsets = new ArrayDeque<>();
    private List<JsonObject> results = List.of();
    private JsonObject filter;
    private Fare outbound;
    private Fare returning;
    private JsonObject exchange;
    private int offset;
    private int pageFlights;
    private long searchVersion;

    FlightSearch(FlightWindow window) {
        this.window = window;
        origin.setPrototypeDisplayValue(new Airport("SGN", "Ho Chi Minh City"));
        destination.setPrototypeDisplayValue(new Airport("SGN", "Ho Chi Minh City"));
        var trip = new ButtonGroup();
        trip.add(oneWay);
        trip.add(returnTrip);
        oneWay.addActionListener(event -> changeTripType());
        returnTrip.addActionListener(event -> changeTripType());
        passengers.addChangeListener(event -> updateButtons());
        flights.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        flights.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) showCabins();
        });
        cabin.addActionListener(event -> updateButtons());
        outboundDate.addActionListener(event -> search());
        var slots = new ButtonGroup();
        slots.add(outboundSlot);
        slots.add(returnSlot);
        outboundSlot.addActionListener(event -> renderSelection());
        returnSlot.addActionListener(event -> renderSelection());

        var searchFields = Ui.form("From", origin, "To", destination, "Date", outboundDate, "Passengers", passengers);
        var controls = Ui.stack(Ui.title("Search flights"), Ui.row(new JLabel("Trip"), oneWay, returnTrip),
            searchFields, Ui.row(Ui.button("Search", this::search), Ui.button("Swap airports", this::swapAirports)));

        var table = new JPanel(new BorderLayout(0, 5));
        table.setOpaque(false);
        table.add(resultsTitle, BorderLayout.NORTH);
        var flightScroll = new JScrollPane(flights);
        flightScroll.setPreferredSize(new Dimension(465, 255));
        table.add(flightScroll, BorderLayout.CENTER);
        table.add(Ui.stack(Ui.row(Ui.field("Cabin and fare", cabin)), Ui.row(showDetails, select, compare), Ui.row(previous, next)),
            BorderLayout.SOUTH);

        var selection = Ui.stack(outboundCard, Box.createVerticalStrut(10), returnCard);
        var selectionArea = new JPanel(new BorderLayout());
        selectionArea.setOpaque(false);
        selectionArea.add(selection, BorderLayout.NORTH);
        var left = Ui.page(controls, table, null);
        var right = Ui.page(tripTitle, selectionArea, trailingActions(continueBooking));
        left.setMinimumSize(new Dimension(460, 0));
        right.setMinimumSize(new Dimension(320, 0));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setContinuousLayout(true);
        split.setResizeWeight(.56);
        split.setDividerLocation(560);
        split.setBorder(null);
        page = new JPanel(new BorderLayout());
        page.add(split);
        renderSelection();
        updateButtons();
    }

    void loadAirports() {
        if (origin.getItemCount() > 0) return;
        window.submit(() -> {
            var airports = new ArrayList<Airport>();
            for (int offset = 0;;) {
                var page = rows(window.call("LIST_AIRPORTS", obj("offset", offset, "limit", 50)), "airports");
                if (page.isEmpty()) break;
                for (var row : page) airports.add(new Airport(str(row, "iataCode"), str(row, "city")));
                offset += page.size();
            }
            var names = new java.util.HashMap<String, String>();
            for (int offset = 0;;) {
                var page = rows(window.call("LIST_AIRLINES", obj("offset", offset, "limit", 50)), "airlines");
                if (page.isEmpty()) break;
                for (var row : page) {
                    String code = str(row, "code");
                    String name = str(row, "name");
                    if (!code.isEmpty() && !name.isEmpty()) names.put(code, name);
                }
                offset += page.size();
            }
            FlightDetails.setAirlines(names);
            return airports;
        }, airports -> {
            for (var airport : airports) {
                origin.addItem(airport);
                destination.addItem(airport);
            }
            if (airports.size() > 0) origin.setSelectedIndex(0);
            if (airports.size() > 1) destination.setSelectedIndex(1);
        });
    }

    private boolean isReturn() { return returnTrip.isSelected(); }

    private int passengerCount() { return (int) passengers.getValue(); }

    private void swapAirports() {
        var from = origin.getSelectedItem();
        origin.setSelectedItem(destination.getSelectedItem());
        destination.setSelectedItem(from);

    }

    private void changeTripType() {
        if (!isReturn()) outboundSlot.setSelected(true);
        renderSelection();
    }

    void exchange(JsonObject ticket) {
        clearTrip();
        exchange = ticket;
        passengers.setValue(1);
        passengers.setEnabled(false);
        returnTrip.setEnabled(false);
        tripTitle.setText("Change ticket " + str(ticket, "ticketNumber"));
        loadAirports();
    }

    void clearTrip() {
        exchange = null;
        outbound = null;
        returning = null;
        oneWay.setSelected(true);
        passengers.setValue(1);
        passengers.setEnabled(true);
        returnTrip.setEnabled(true);
        outboundSlot.setSelected(true);
        tripTitle.setText("Your selection");
        invalidateResults();
        renderSelection();
    }

    private void search() {
        if (window.isBusy() || !commitPassengers()) return;
        if (origin.getItemCount() == 0) {
            loadAirports();
            return;
        }
        var from = (Airport) origin.getSelectedItem();
        var to = (Airport) destination.getSelectedItem();
        if (from == null || to == null || from.equals(to)) {
            window.status("Choose two different airports");
            return;
        }
        try {
            var date = LocalDate.parse(outboundDate.getText().strip());
            invalidateResults();
            load(obj("origin", from.code(), "destination", to.code(), "departDate", date.toString()), 0, () -> {});
        } catch (java.time.DateTimeException error) {
            window.status("Enter a valid outbound date");
        }
    }

    private void previousPage() {
        if (filter != null && !offsets.isEmpty()) load(filter, offsets.peek(), offsets::pop);
    }

    private void nextPage() {
        if (filter == null || pageFlights == 0) return;
        int preceding = offset;
        load(filter, offset + pageFlights, () -> offsets.push(preceding));
    }

    private void load(JsonObject criteria, int start, Runnable navigation) {
        if (window.isBusy()) return;
        var request = obj("filter", criteria, "offset", start, "limit", PAGE_SIZE);
        long version = searchVersion;
        window.submit(() -> window.call("SEARCH_FLIGHTS", request), reply -> {
            if (version != searchVersion) return;
            var page = rows(reply, "flights");
            results = page;
            filter = criteria;
            offset = start;
            pageFlights = page.size();
            navigation.run();
            flights.clearSelection();
            Ui.model(flights, COLUMNS, results.stream().map(flight -> new Object[]{
                FlightDetails.airlineName(str(flight, "airline")), str(flight, "flightNumber"), clock(flight, "departTime")
            }).toList());
            if (!results.isEmpty()) flights.setRowSelectionInterval(0, 0);
            else window.status("No flights found on this page");
            showCabins();
        });
    }

    private void invalidateResults() {
        ++searchVersion;
        results = List.of();
        filter = null;
        pageFlights = 0;
        offsets.clear();
        flights.clearSelection();
        Ui.model(flights, COLUMNS, List.of());
        showCabins();
    }

    private void showCabins() {
        int selected = flights.getSelectedRow();
        var items = new DefaultComboBoxModel<Fare>();
        if (flights.getSelectedRowCount() == 1 && flights.convertRowIndexToModel(selected) < results.size()) {
            var flight = results.get(flights.convertRowIndexToModel(selected));
            for (var offer : rows(flight, "classes")) items.addElement(new Fare(flight, offer));
            for (int i = 0; i < items.getSize(); i++) {
                if (items.getElementAt(i).available() >= passengerCount()) {
                    items.setSelectedItem(items.getElementAt(i));
                    break;
                }
            }
        }
        cabin.setModel(items);
        updateButtons();
    }

    private void updateButtons() {
        var fare = (Fare) cabin.getSelectedItem();
        select.setEnabled(fare != null && fare.available() >= passengerCount());
        showDetails.setEnabled(flights.getSelectedRowCount() == 1);
        compare.setEnabled(flights.getSelectedRowCount() == 2);
        cabin.setEnabled(cabin.getItemCount() > 0);
        continueBooking.setEnabled(outbound != null && outbound.available() >= passengerCount()
            && (!isReturn() || compatibleReturn() && returning.available() >= passengerCount()));
        previous.setEnabled(!offsets.isEmpty());
        next.setEnabled(pageFlights == PAGE_SIZE);
    }

    private boolean compatibleReturn() {
        return outbound != null && returning != null && connects(outbound.preview(), returning.preview());
    }

    private void selectFare(Fare fare) {
        if (fare == null) return;
        if (fare.available() < passengerCount()) {
            window.status("Not enough seats for the selected passengers");
            return;
        }
        boolean returnLeg = isReturn() && returnSlot.isSelected();
        if (returnLeg) returning = fare;
        else outbound = fare;
        renderSelection();
        if (isReturn() && outbound != null && returning != null && !compatibleReturn()) {
            window.status("Choose a return flight on the reverse route departing after the outbound arrives");
        } else window.status(returnLeg ? "Return selected" : "Outbound selected");
    }

    private void selectCurrentFare() { selectFare((Fare) cabin.getSelectedItem()); }

    private void renderSelection() {
        fillCard(outboundCard, outboundSlot, outbound, false);
        fillCard(returnCard, returnSlot, returning, true);
        returnCard.setVisible(isReturn());
        updateButtons();
        page.revalidate();
        page.repaint();
    }

    private void fillCard(JPanel card, JToggleButton slot, Fare fare, boolean returnLeg) {
        card.removeAll();
        boolean active = slot.isSelected();
        slot.setText((returnLeg ? "Return" : "Outbound") + (active ? " · Selecting" : ""));
        slot.setFont(Ui.FONT.deriveFont(active ? Font.BOLD : Font.PLAIN));
        card.setOpaque(true);
        card.setBackground(active ? new Color(230, 242, 255) : Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(active ? Ui.BLUE : new Color(206, 215, 226), 2),
            BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        var header = new JPanel(new BorderLayout(10, 0));
        header.setOpaque(false);
        header.add(slot, BorderLayout.WEST);
        card.add(header, BorderLayout.NORTH);
        if (fare == null) {
            card.add(new JLabel("No flight selected"), BorderLayout.CENTER);
        } else {
            var flight = fare.preview();
            var departure = OffsetDateTime.parse(str(flight, "departTime"));
            var arrival = OffsetDateTime.parse(str(flight, "arriveTime"));
            var date = new JLabel(DAY.format(departure), SwingConstants.RIGHT);
            date.setForeground(Ui.INK);
            header.add(date, BorderLayout.EAST);
            var airline = new JLabel(FlightDetails.airlineName(str(flight, "airline"))
                + " · " + str(flight, "flightNumber"));
            airline.setFont(Ui.FONT.deriveFont(Font.BOLD));
            String arrivalDay = arrival.toLocalDate().equals(departure.toLocalDate()) ? "" : " (" + DAY.format(arrival) + ")";
            var route = new JLabel(str(flight, "origin") + " " + CLOCK.format(departure)
                + " → " + str(flight, "destination") + " " + CLOCK.format(arrival) + arrivalDay);
            card.add(Ui.stack(airline, Box.createVerticalStrut(3), route, Box.createVerticalStrut(3),
                new JLabel(fare.toString())), BorderLayout.CENTER);
            card.add(trailingActions(Ui.button("Details", () -> showDetails(flight, fare, null)),
                Ui.button("Remove", () -> remove(returnLeg))), BorderLayout.SOUTH);
        }
        enableCardSelection(card, slot);
    }

    private static JPanel trailingActions(Component... actions) {
        var row = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        row.setOpaque(false);
        for (var action : actions) row.add(action);
        return row;
    }

    private void enableCardSelection(Component component, JToggleButton slot) {
        if (component instanceof AbstractButton) return;
        if (component == outboundCard || component == returnCard) {
            for (var listener : component.getMouseListeners()) {
                if (listener instanceof SlotClick) component.removeMouseListener(listener);
            }
        }
        component.addMouseListener(new SlotClick(slot));
        if (component instanceof Container container) {
            for (var child : container.getComponents()) enableCardSelection(child, slot);
        }
    }

    private static final class SlotClick extends java.awt.event.MouseAdapter {
        private final JToggleButton slot;

        SlotClick(JToggleButton slot) { this.slot = slot; }

        @Override public void mousePressed(java.awt.event.MouseEvent event) {
            if (!slot.isSelected() && SwingUtilities.isLeftMouseButton(event)) slot.doClick();
        }
    }

    private void remove(boolean returnLeg) {
        if (returnLeg) returning = null;
        else outbound = null;
        renderSelection();
    }

    private void showFlight() {
        int index = flights.getSelectedRow();
        if (index < 0) return;
        var flight = results.get(flights.convertRowIndexToModel(index));
        var fare = (Fare) cabin.getSelectedItem();
        long version = searchVersion;
        Runnable choose = fare == null || fare.available() < passengerCount() ? null : () -> {
            if (version == searchVersion) selectFare(fare);
        };
        showDetails(flight, fare, choose);
    }

    private void compareFlights() {
        int[] selected = flights.getSelectedRows();
        if (selected.length != 2 || filter == null) return;
        var first = results.get(flights.convertRowIndexToModel(selected[0]));
        var second = results.get(flights.convertRowIndexToModel(selected[1]));
        var criteria = filter;
        window.submit(() -> {
            var a = detail(str(first, "flightId"));
            var b = detail(str(second, "flightId"));
            var statistics = new ArrayList<JsonObject>();
            for (String sampling : List.of("MIN", "AVERAGE", "MAX")) {
                statistics.add(window.call("GET_FLIGHT_STATS", obj("filter", criteria, "sampling", sampling)));
            }
            return comparison(a, b, statistics);
        }, rows -> {
            String[] columns = {"Metric", str(first, "flightNumber"), str(second, "flightNumber"),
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

    private void showDetails(JsonObject flight, Fare fare, Runnable choose) {
        window.submit(() -> detail(str(flight, "flightId")), full -> FlightDetails.showSearch(window.frame, full,
            airportName(str(full, "origin")), airportName(str(full, "destination")),
            fare == null ? "" : fare.toString(), choose));
    }

    private String airportName(String code) {
        for (int i = 0; i < origin.getItemCount(); i++) {
            var airport = origin.getItemAt(i);
            if (airport.code().equals(code)) return airport.toString();
        }
        return code;
    }

    private JsonObject detail(String id) throws Exception {
        return rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").getFirst();
    }

    private void checkout() {
        if (!commitPassengers() || outbound == null || isReturn() && !compatibleReturn()) return;
        var selected = isReturn() ? List.of(outbound, returning) : List.of(outbound);
        int travelers = passengerCount();
        if (selected.stream().anyMatch(fare -> fare.available() < travelers)) {
            window.status("Not enough seats for the selected passengers");
            return;
        }
        var original = exchange;
        window.submit(() -> {
            var details = new ArrayList<JsonObject>();
            for (var fare : selected) details.add(detail(fare.id()));
            return new Checkout(window, selected, details, original, travelers, num(window.call("GET_BALANCE"), "balance"));
        }, checkout -> checkout.show(() -> {
            clearTrip();
            window.showTickets();
        }));
    }

    private boolean commitPassengers() {
        try {
            passengers.commitEdit();
            return true;
        } catch (java.text.ParseException error) {
            window.status("Enter a passenger count from 1 to 6");
            return false;
        }
    }

    static boolean connects(JsonObject outbound, JsonObject returning) {
        return str(outbound, "destination").equals(str(returning, "origin"))
            && str(outbound, "origin").equals(str(returning, "destination"))
            && OffsetDateTime.parse(str(returning, "departTime")).isAfter(OffsetDateTime.parse(str(outbound, "arriveTime")));
    }

    private static String clock(JsonObject flight, String field) {
        return CLOCK.format(OffsetDateTime.parse(str(flight, field)));
    }

    private record Airport(String code, String city) {
        @Override public String toString() { return city + " (" + code + ")"; }
    }

    record Fare(JsonObject preview, JsonObject cabinDetail) {
        String id() { return str(preview, "flightId"); }
        String cabin() { return str(cabinDetail, "classType"); }
        long unitFare() { return num(cabinDetail, "price"); }
        long available() { return num(cabinDetail, "seatCount"); }
        String label() { return str(preview, "flightNumber") + " · " + route(preview) + " · "
            + str(preview, "departTime") + " · " + cabin(); }
        @Override public String toString() { return cabin() + " · " + vnd(unitFare()) + " · " + available() + " seats"; }
    }
}
