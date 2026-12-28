package flight.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static flight.client.Jsons.*;

final class FlightAdministration {
    private static final int PAGE_SIZE = 20;
    private static final String[] COLUMNS = {"Flight", "Airline", "Route", "Departure", "Arrival", "Status"};
    private static final String[] CABINS = {"ECONOMY", "BUSINESS", "FIRST"};
    private static final DateTimeFormatter DISPLAY_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm XXX");
    private static final DateTimeFormatter WIRE_TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX");

    final JPanel page;
    private final FlightWindow window;
    private final DateField dateFilter = new DateField(LocalDate.now().toString(), 10);
    private final JTextField flightNumberFilter = Ui.text("", 8);
    private final JComboBox<String> airlineFilter = new JComboBox<>(new String[]{"All"});
    private final JComboBox<String> statusFilter = new JComboBox<>(new String[]{"All", "SCHEDULED", "DELAYED", "CANCELLED"});
    private boolean updatingFilters;
    private final JTable flights = Ui.table(COLUMNS);
    private List<JsonObject> displayed = List.of();
    private List<String> airportCodes = List.of();
    private List<String> airlineCodes = List.of();
    private String activeDate = "";
    private String activeFlightNumber = "";
    private String activeAirline = "";
    private String activeStatus = "";
    private int offset;
    private final JButton previous = Ui.navButton("Previous", () -> load(Math.max(0, offset - PAGE_SIZE), activeDate, activeFlightNumber, activeAirline, activeStatus));
    private final JButton next = Ui.navButton("Next", this::nextPage);
    private final JButton refreshButton = Ui.button("Refresh", () -> load(offset, activeDate, activeFlightNumber, activeAirline, activeStatus));
    private final JButton details = Ui.button("Details", this::details);
    private final JButton edit = Ui.button("Edit flight", this::update);
    private final JButton cancel = Ui.button("Cancel flight", this::cancel);
    private final JLabel count = new JLabel();
    private final JLabel result = new JLabel(" ");

    FlightAdministration(FlightWindow window) {
        this.window = window;
        flights.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        flights.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) updateActions();
        });
        flights.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)
                    && flights.rowAtPoint(event.getPoint()) >= 0) {
                    var flight = selection();
                    if (flight == null) return;
                    if ("CANCELLED".equals(str(flight, "status"))) details();
                    else update();
                }
            }
        });
        configureMainTableWidths();
        dateFilter.addActionListener(event -> refresh());
        flightNumberFilter.addActionListener(event -> refresh());
        airlineFilter.addActionListener(event -> { if (!updatingFilters) refresh(); });
        statusFilter.addActionListener(event -> { if (!updatingFilters) refresh(); });
        flightNumberFilter.setToolTipText("Filter by flight number (partial match)");
        airlineFilter.setToolTipText("Filter by airline code");
        statusFilter.setToolTipText("Filter by flight status");
        previous.setEnabled(false);
        next.setEnabled(false);
        updateActions();

        var showFlightsBtn = Ui.compactPrimaryButton("Show flights", this::refresh);
        var allDatesBtn = Ui.button("All dates", () -> {
            dateFilter.setText("");
            refresh();
        });
        allDatesBtn.setToolTipText("Clear operating date filter and show all dates");
        var buttonStrip = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 0));
        buttonStrip.setOpaque(false);
        buttonStrip.add(showFlightsBtn);
        buttonStrip.add(allDatesBtn);
        buttonStrip.add(refreshButton);
        var filters = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 4));
        filters.setOpaque(false);
        filters.add(Ui.field("Operating date", dateFilter));
        filters.add(Ui.field("Flight #", flightNumberFilter));
        filters.add(Ui.field("Airline", airlineFilter));
        filters.add(Ui.field("Status", statusFilter));
        filters.add(Ui.field(" ", buttonStrip));
        var actions = Ui.row(details, edit, cancel);
        var topRow = new JPanel(new BorderLayout(12, 0));
        topRow.setOpaque(false);
        topRow.add(Ui.title("Flight administration"), BorderLayout.WEST);
        topRow.add(actions, BorderLayout.EAST);
        var header = new JPanel(new BorderLayout(0, 6));
        header.setOpaque(false);
        header.add(topRow, BorderLayout.NORTH);
        header.add(filters, BorderLayout.CENTER);

        result.setForeground(Ui.INK);
        count.setFont(Ui.FONT.deriveFont(13f));
        count.setForeground(new Color(90, 106, 125));
        var paging = new JPanel(new BorderLayout(10, 0));
        paging.setOpaque(false);
        paging.add(Ui.row(previous, next, count), BorderLayout.WEST);
        paging.add(result, BorderLayout.EAST);

        page = Ui.page(header, Ui.tableScroll(flights, 390), paging);
    }

    private void configureMainTableWidths() {
        int[] widths = {95, 75, 115, 195, 195, 115};
        for (int i = 0; i < widths.length; i++) {
            flights.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        flights.getColumnModel().getColumn(1).setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                                     boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                String code = value == null ? "" : value.toString();
                setFont(Ui.FONT);
                setHorizontalAlignment(SwingConstants.CENTER);
                setBorder(new javax.swing.border.EmptyBorder(0, 8, 0, 8));
                String name = FlightDetails.airlineName(code);
                setToolTipText(name.equals(code) ? null : name);
                return this;
            }
        });
        flights.getColumnModel().getColumn(2).setCellRenderer(Ui.centerRenderer());
        flights.getColumnModel().getColumn(3).setCellRenderer(Ui.centerRenderer());
        flights.getColumnModel().getColumn(4).setCellRenderer(Ui.centerRenderer());
        flights.getColumnModel().getColumn(5).setCellRenderer(Ui.statusRenderer());
    }

    void clear() {
        displayed = List.of();
        airportCodes = List.of();
        airlineCodes = List.of();
        activeDate = "";
        activeFlightNumber = "";
        activeAirline = "";
        activeStatus = "";
        offset = 0;
        updatingFilters = true;
        try {
            dateFilter.setText(LocalDate.now().toString());
            flightNumberFilter.setText("");
            airlineFilter.setModel(new DefaultComboBoxModel<>(new String[]{"All"}));
            statusFilter.setSelectedIndex(0);
        } finally {
            updatingFilters = false;
        }
        count.setText("");
        result.setText(" ");
        flights.clearSelection();
        Ui.model(flights, COLUMNS, List.of());
        configureMainTableWidths();
        previous.setEnabled(false);
        next.setEnabled(false);
        updateActions();
    }

    private JsonObject selection() {
        int row = flights.getSelectedRow();
        if (row < 0) return null;
        int index = flights.convertRowIndexToModel(row);
        return index < displayed.size() ? displayed.get(index) : null;
    }

    private void updateActions() {
        var flight = selection();
        String status = flight == null ? "" : str(flight, "status");
        boolean editable = flight != null && !status.equals("CANCELLED");
        details.setEnabled(flight != null);
        edit.setEnabled(editable);
        cancel.setEnabled(editable);
        details.setToolTipText(flight != null ? "View full flight schedule, availability, and segment fares" : "Select a flight");
        edit.setToolTipText(editable ? "Update flight status, schedule, or segment fares (or double-click a row)"
            : flight != null ? "Cancelled flights cannot be edited" : "Select a flight");
        cancel.setToolTipText(editable ? "Cancel flight and refund affected bookings"
            : flight != null ? "Flight is already cancelled" : "Select a flight");
    }

    void refresh() {
        String date = dateFilter.getText().strip();
        String isoDate = "";
        if (!date.isEmpty()) {
            var parsed = DateField.parseFlexible(date);
            if (parsed == null) {
                window.status("Enter a valid operating date (YYYY-MM-DD or DD/MM/YYYY)");
                return;
            }
            isoDate = parsed.toString();
            dateFilter.setText(isoDate);
        }
        String number = upper(flightNumberFilter.getText());
        String airline = selectedAirlineFilter();
        String status = selectedStatusFilter();
        load(0, isoDate, number, airline, status);
    }

    private String selectedAirlineFilter() {
        Object selected = airlineFilter.getSelectedItem();
        if (selected == null || "All".equals(selected.toString())) return "";
        return upper(selected.toString());
    }

    private String selectedStatusFilter() {
        Object selected = statusFilter.getSelectedItem();
        if (selected == null || "All".equals(selected.toString())) return "";
        return upper(selected.toString());
    }

    private void nextPage() { load(offset + displayed.size(), activeDate, activeFlightNumber, activeAirline, activeStatus); }

    private void load(int start, String date, String flightNumber, String airline, String status) {
        var filter = obj();
        if (!date.isEmpty()) filter.addProperty("operatingDate", date);
        if (!flightNumber.isEmpty()) filter.addProperty("flightNumber", flightNumber);
        if (!airline.isEmpty()) filter.addProperty("airline", airline);
        if (!status.isEmpty()) filter.addProperty("status", status);
        var request = obj("filter", filter, "offset", start, "limit", PAGE_SIZE);
        var selected = selection();
        String selectedId = selected == null ? "" : str(selected, "flightId");
        window.submit(() -> {
            if (airportCodes.isEmpty()) loadAirportsQuietly();
            boolean airlinesWereEmpty = airlineCodes.isEmpty();
            if (airlinesWereEmpty) loadAirlinesQuietly();
            return obj("reply", window.call("SEARCH_FLIGHTS", request), "refreshAirlines", airlinesWereEmpty);
        }, wrapper -> {
            if (wrapper.get("refreshAirlines").getAsBoolean()) populateAirlineFilter();
            var reply = child(wrapper, "reply");
            flights.clearSelection();
            displayed = rows(reply, "flights");
            offset = start;
            activeDate = date;
            activeFlightNumber = flightNumber;
            activeAirline = airline;
            activeStatus = status;
            Ui.model(flights, COLUMNS, displayed.stream().map(flight -> new Object[]{
                str(flight, "flightNumber"),
                str(flight, "airline"),
                route(flight),
                formatTime(str(flight, "departTime")),
                formatTime(str(flight, "arriveTime")),
                str(flight, "status")
            }).toList());
            configureMainTableWidths();
            for (int i = 0; i < displayed.size(); i++) {
                if (selectedId.equals(str(displayed.get(i), "flightId"))) {
                    flights.setRowSelectionInterval(i, i);
                    break;
                }
            }
            updateActions();
            long total = num(reply, "total");
            count.setText(displayed.isEmpty() ? "No flights" : (start + 1) + "–" + (start + displayed.size()) + " of " + total);
            previous.setEnabled(start > 0);
            next.setEnabled(!displayed.isEmpty() && start + displayed.size() < total);
        });
    }

    private void loadAirportsQuietly() {
        try {
            var codes = new ArrayList<String>();
            for (int start = 0; ; ) {
                var page = rows(window.call("LIST_AIRPORTS", obj("offset", start, "limit", 50)), "airports");
                if (page.isEmpty()) break;
                for (var row : page) codes.add(str(row, "iataCode"));
                start += page.size();
            }
            airportCodes = List.copyOf(codes);
        } catch (Exception ignored) {
            // Admin can still enter IATA codes manually if airport lookup fails.
        }
    }

    private void loadAirlinesQuietly() {
        try {
            var codes = new ArrayList<String>();
            var names = new java.util.HashMap<String, String>();
            for (int start = 0; ; ) {
                var page = rows(window.call("LIST_AIRLINES", obj("offset", start, "limit", 50)), "airlines");
                if (page.isEmpty()) break;
                for (var row : page) {
                    String code = str(row, "code");
                    String name = str(row, "name");
                    if (!code.isEmpty()) {
                        codes.add(code);
                        if (!name.isEmpty()) names.put(code, name);
                    }
                }
                start += page.size();
            }
            airlineCodes = List.copyOf(codes);
            FlightDetails.setAirlines(names);
        } catch (Exception ignored) {
            // Admin can still type airline codes manually if airline lookup fails.
        }
    }

    private void populateAirlineFilter() {
        String current = selectedAirlineFilter();
        updatingFilters = true;
        try {
            var model = new DefaultComboBoxModel<String>();
            model.addElement("All");
            for (String code : airlineCodes) model.addElement(code);
            airlineFilter.setModel(model);
            airlineFilter.setSelectedItem(current.isEmpty() ? "All" : current);
        } finally {
            updatingFilters = false;
        }
    }

    private void details() {
        var flight = selection();
        if (flight == null) return;
        String id = str(flight, "flightId");
        window.submit(() -> rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").getFirst(),
            data -> FlightDetails.show(window.frame, data));
    }

    private void update() {
        var flight = selection();
        if (flight == null || "CANCELLED".equals(str(flight, "status"))) return;
        String id = str(flight, "flightId");
        window.submit(() -> {
            if (airportCodes.isEmpty()) loadAirportsQuietly();
            if (airlineCodes.isEmpty()) loadAirlinesQuietly();
            return rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").getFirst();
        }, data -> {
            populateAirlineFilter();
            editor(data);
        });
    }

    private void cancel() {
        var flight = selection();
        if (flight == null) return;
        String id = str(flight, "flightId");
        window.submit(() -> window.call("GET_FLIGHT_IMPACT", obj("flightId", id)),
            impact -> showCancelDialog(flight, impact));
    }

    private void showCancelDialog(JsonObject flight, JsonObject impact) {
        String id = str(flight, "flightId");
        var dialog = new JDialog(window.frame, "Cancel flight", Dialog.ModalityType.APPLICATION_MODAL);
        var reason = Ui.text("", 32);
        var close = Ui.navButton("Back", dialog::dispose);
        var confirm = Ui.dangerButton("Confirm cancellation", () -> {});
        confirm.addActionListener(event -> {
            String text = reason.getText().strip();
            if (text.isEmpty() || text.getBytes(StandardCharsets.UTF_8).length > 200) {
                Ui.error(dialog, "Enter a cancellation reason of up to 200 UTF-8 bytes.");
                return;
            }
            save(dialog, confirm, close, "CANCEL_FLIGHT", obj("flightId", id, "reason", text), reply -> {
                result.setText(str(flight, "flightNumber") + " cancelled · " + num(reply, "affectedBookings") + " affected bookings");
                load(offset, activeDate, activeFlightNumber, activeAirline, activeStatus);
            });
        });
        long affectedBookings = num(impact, "affectedBookings");
        long affectedTickets = num(impact, "affectedTickets");
        long affectedCoupons = num(impact, "affectedCoupons");
        long estimatedRefund = num(impact, "estimatedRefund");
        var warning = new JTextArea(affectedBookings == 0
            ? "No active bookings will be affected by cancelling this flight."
            : "Cancelling will refund " + affectedCoupons + " open coupon(s) across "
                + affectedBookings + " booking(s) and " + affectedTickets + " ticket(s).");
        warning.setEditable(false);
        warning.setLineWrap(true);
        warning.setWrapStyleWord(true);
        warning.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        warning.setForeground(affectedBookings == 0 ? new Color(20, 108, 56) : new Color(160, 35, 35));
        warning.setBackground(affectedBookings == 0 ? new Color(220, 245, 229) : new Color(252, 226, 226));
        warning.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(affectedBookings == 0 ? new Color(134, 239, 172) : new Color(252, 165, 165)),
            BorderFactory.createEmptyBorder(8, 12, 8, 12)));
        var statusWrap = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        statusWrap.setOpaque(false);
        statusWrap.add(Ui.statusBadge(str(flight, "status")));
        var form = Ui.form(
            "Flight", new JLabel(str(flight, "flightNumber") + " · " + route(flight)),
            "Departure", new JLabel(formatTime(str(flight, "departTime"))),
            "Status", statusWrap,
            "Affected bookings", new JLabel(Long.toString(affectedBookings)),
            "Affected tickets", new JLabel(Long.toString(affectedTickets)),
            "Affected coupons", new JLabel(Long.toString(affectedCoupons)),
            "Estimated refund", new JLabel(vnd(estimatedRefund)),
            "Reason", reason);
        form.setOpaque(false);
        dialog.setMinimumSize(new Dimension(560, 380));
        showDialog(dialog, Ui.stack(warning, Box.createVerticalStrut(10), Ui.card(form)), confirm, close);
        SwingUtilities.invokeLater(reason::requestFocusInWindow);
    }

    private void editor(JsonObject flight) {
        var airline = Ui.text(str(flight, "airline"), 10);
        var number = Ui.text(str(flight, "flightNumber"), 12);
        var date = new DateField(str(flight, "operatingDate"), 10);
        var status = new JComboBox<>(new String[]{"SCHEDULED", "DELAYED"});
        status.setSelectedItem(str(flight, "status"));
        airline.setEditable(false);
        number.setEditable(false);
        date.setEditable(false);
        status.setEnabled(true);

        var tabs = new JTabbedPane();
        var leg = new Editor(false, 12, new String[]{"Origin", "Destination", "Departure", "Arrival"}, null);
        leg.table.setRowHeight(42);
        leg.table.putClientProperty("terminateEditOnFocusLost", false);
        leg.table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        leg.table.getColumnModel().getColumn(0).setPreferredWidth(85);
        leg.table.getColumnModel().getColumn(1).setPreferredWidth(85);
        applyAirportEditor(leg.table, 0);
        applyAirportEditor(leg.table, 1);
        for (int column = 2; column <= 3; column++) {
            leg.table.getColumnModel().getColumn(column).setPreferredWidth(300);
            leg.table.getColumnModel().getColumn(column).setCellEditor(new DateField.TimeEditor());
        }
        leg.setRowTemplate(() -> {
            String opDate = safeDate(date.getText().strip());
            int rows = leg.model.getRowCount();
            if (rows == 0) {
                return new Object[]{"", "", opDate + "T", opDate + "T"};
            }
            String prevDest = cellText(leg.model, rows - 1, 1);
            String prevArrive = cellText(leg.model, rows - 1, 3);
            String nextDate = prevArrive.length() >= 10 ? prevArrive.substring(0, 10) : opDate;
            return new Object[]{prevDest, "", nextDate + "T", nextDate + "T"};
        });

        var fare = new Editor(false, 72, new String[]{"Origin", "Destination", "Class", "Seats", "Fare VND"}, null);
        fare.table.setRowHeight(30);
        int[] fareWidths = {90, 95, 115, 85, 140};
        for (int i = 0; i < fareWidths.length; i++) fare.table.getColumnModel().getColumn(i).setPreferredWidth(fareWidths[i]);
        applyAirportEditor(fare.table, 0);
        applyAirportEditor(fare.table, 1);
        fare.table.getColumnModel().getColumn(2).setCellEditor(new DefaultCellEditor(new JComboBox<>(CABINS)));
        fare.setRowTemplate(() -> {
            int legCount = leg.model.getRowCount();
            String from = legCount > 0 ? cellText(leg.model, 0, 0) : "";
            String to = legCount > 0 ? cellText(leg.model, legCount - 1, 1) : "";
            return new Object[]{from, to, "", "", ""};
        });

        for (var item : rows(flight, "legs"))
            leg.add(str(item, "origin"), str(item, "destination"), str(item, "departTime"), str(item, "arriveTime"));
        for (var item : rows(flight, "segmentFares"))
            fare.add(str(item, "origin"), str(item, "destination"), str(item, "classType"),
                num(item, "seatCount"), num(item, "price"));

        tabs.addTab("Journey", leg.panel);
        tabs.addTab("Segment fares", fare.panel);

        var form = Ui.form(
            "Airline", airline,
            "Flight number", number,
            "Operating date", date,
            "Status", status);
        var dialog = new JDialog(window.frame, "Update flight · " + str(flight, "flightNumber"),
            Dialog.ModalityType.APPLICATION_MODAL);
        var close = Ui.navButton("Close", dialog::dispose);
        var submit = Ui.primaryButton("Save", () -> {});
        submit.addActionListener(event -> {
            try {
                if (!leg.finish() || !fare.finish()) {
                    throw new IllegalArgumentException("Finish editing the current table cell.");
                }
                var request = obj("flightId", str(flight, "flightId"));
                if (!str(flight, "status").equals(status.getSelectedItem())) {
                    request.addProperty("status", (String) status.getSelectedItem());
                }
                if (leg.included()) request.add("legs", legs(leg));
                if (fare.included()) request.add("segmentFares", fares(fare));
                if (request.size() == 1) {
                    dialog.dispose();
                    return;
                }
                save(dialog, submit, close, "UPDATE_FLIGHT", request, reply -> {
                    var saved = child(reply, "flight");
                    result.setText(str(saved, "flightNumber") + " · " + route(saved) + " · " + str(saved, "status"));
                    load(offset, activeDate, activeFlightNumber, activeAirline, activeStatus);
                });
            } catch (IllegalArgumentException error) {
                Ui.error(dialog, error.getMessage());
            }
        });
        var hint = new JLabel("Flight times use local date and time with UTC offset, e.g. 2027-01-15T08:20:00+07:00.");
        hint.setForeground(new Color(65, 85, 110));
        dialog.setMinimumSize(new Dimension(880, 560));
        showDialog(dialog, Ui.page(Ui.stack(form, Box.createVerticalStrut(4), hint), tabs, null), submit, close);
    }

    private void applyAirportEditor(JTable table, int column) {
        if (airportCodes.isEmpty()) return;
        var combo = new JComboBox<>(airportCodes.toArray(String[]::new));
        combo.setEditable(true);
        table.getColumnModel().getColumn(column).setCellEditor(new DefaultCellEditor(combo));
    }

    private void save(JDialog dialog, JButton submit, JButton close, String handler, JsonObject request,
                      Consumer<JsonObject> success) {
        submit.setEnabled(false);
        close.setEnabled(false);
        dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        window.submit(() -> window.call(handler, request), reply -> {
            dialog.dispose();
            success.accept(reply);
        }, failure -> {
            submit.setEnabled(true);
            close.setEnabled(true);
            dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
            window.report(failure);
            Ui.error(dialog, window.statusText());
        });
    }

    private void showDialog(JDialog dialog, JComponent body, JButton submit, JButton close) {
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(Ui.page(null, body, Ui.row(submit, close)));
        dialog.getRootPane().setDefaultButton(submit);
        Ui.escapeToClose(dialog, close);
        dialog.pack();
        dialog.setLocationRelativeTo(window.frame);
        dialog.setVisible(true);
    }

    private static JsonArray legs(Editor grid) {
        var values = new JsonArray();
        var rows = grid.values();
        if (rows.isEmpty()) throw new IllegalArgumentException("Add at least one flight leg.");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            int legNum = i + 1;
            String from = upper(row.get(0));
            String to = upper(row.get(1));
            if (from.isEmpty() || to.isEmpty()) {
                throw new IllegalArgumentException("Leg " + legNum + ": enter both origin and destination airports.");
            }
            if (from.equals(to)) {
                throw new IllegalArgumentException("Leg " + legNum + ": origin and destination must be different.");
            }
            String depart = dateTime(row.get(2), "Leg " + legNum + " departure");
            String arrive = dateTime(row.get(3), "Leg " + legNum + " arrival");
            values.add(obj("position", legNum, "origin", from, "destination", to,
                "departTime", depart, "arriveTime", arrive));
        }
        return values;
    }

    private static JsonArray fares(Editor grid) {
        var values = new JsonArray();
        var rows = grid.values();
        if (rows.isEmpty()) throw new IllegalArgumentException("Add at least one segment fare.");
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String label = "Fare row " + (i + 1);
            String from = upper(row.get(0));
            String to = upper(row.get(1));
            String cabin = upper(row.get(2));
            if (from.isEmpty() || to.isEmpty()) {
                throw new IllegalArgumentException(label + ": enter both origin and destination airports.");
            }
            if (cabin.isEmpty()) {
                throw new IllegalArgumentException(label + ": choose a class (ECONOMY, BUSINESS, or FIRST).");
            }
            values.add(obj("origin", from, "destination", to, "classType", cabin,
                "seatCount", amount(row.get(3), label + " seat count"),
                "price", amount(row.get(4), label + " fare")));
        }
        return values;
    }

    private static String dateTime(String input, String field) {
        try {
            return OffsetDateTime.parse(input.replace(' ', 'T')).format(WIRE_TIME);
        } catch (DateTimeException error) {
            throw new IllegalArgumentException(field + ": use YYYY-MM-DDTHH:mm:ss+07:00 format.");
        }
    }

    private static String formatTime(String value) {
        try {
            return OffsetDateTime.parse(value).format(DISPLAY_TIME);
        } catch (DateTimeException error) {
            return value;
        }
    }

    private static String safeDate(String value) {
        try {
            return LocalDate.parse(value).toString();
        } catch (DateTimeException error) {
            return LocalDate.now().toString();
        }
    }

    private static String cellText(DefaultTableModel model, int row, int column) {
        Object value = model.getValueAt(row, column);
        return value == null ? "" : value.toString().strip();
    }

    private static long amount(String text, String field) {
        try {
            long amount = Long.parseLong(text);
            if (amount < 0) throw new NumberFormatException();
            return amount;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Invalid " + field + ".");
        }
    }

    private static final class Editor {
        final JPanel panel;
        final JTable table;
        final DefaultTableModel model;
        private Supplier<Object[]> template;
        private boolean changed;
        final boolean creating;

        Editor(boolean creating, int max, String[] headers, Supplier<Object[]> template) {
            this.creating = creating;
            this.template = template;
            table = Ui.table(headers);
            model = new DefaultTableModel(headers, 0) {
                @Override public void setValueAt(Object value, int row, int column) {
                    var old = getValueAt(row, column);
                    if (!Objects.toString(old, "").equals(Objects.toString(value, ""))) {
                        super.setValueAt(value, row, column);
                        changed = true;
                    }
                }
            };
            table.setModel(model);
            table.putClientProperty("terminateEditOnFocusLost", true);
            var buttons = Ui.row(Ui.button("Add row", () -> {
                if (model.getRowCount() >= max || !finish()) return;
                Object[] initial = this.template != null ? this.template.get() : new Object[headers.length];
                model.addRow(initial);
                int index = model.getRowCount() - 1;
                table.setRowSelectionInterval(index, index);
                table.scrollRectToVisible(table.getCellRect(index, 0, true));
                changed = true;
            }), Ui.button("Remove row", () -> {
                int row = table.getSelectedRow();
                if (row >= 0 && finish()) {
                    model.removeRow(row);
                    changed = true;
                }
            }));
            panel = Ui.page(null, Ui.tableScroll(table, 220), buttons);
        }

        void setRowTemplate(Supplier<Object[]> template) { this.template = template; }
        void add(Object... values) { model.addRow(values); }
        boolean included() { return creating || changed; }
        boolean finish() { return !table.isEditing() || table.getCellEditor().stopCellEditing(); }

        List<List<String>> values() {
            if (!finish()) throw new IllegalArgumentException("Invalid table entry.");
            var result = new ArrayList<List<String>>();
            for (int row = 0; row < model.getRowCount(); ++row) {
                var columns = new ArrayList<String>();
                for (int column = 0; column < model.getColumnCount(); ++column) {
                    columns.add(cellText(model, row, column));
                }
                result.add(columns);
            }
            return result;
        }
    }
}
