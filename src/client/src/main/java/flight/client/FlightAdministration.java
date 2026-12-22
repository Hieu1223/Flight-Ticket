package flight.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;

import static flight.client.Jsons.*;

final class FlightAdministration {
    private static final int PAGE_SIZE = 20;
    private static final String[] COLUMNS = {"Flight", "Airline", "Route", "Departure", "Arrival", "Status"};
    final JPanel page;
    private final FlightWindow window;
    private final JTextField flightId = Ui.text("", 20);
    private final DateField dateFilter = new DateField(LocalDate.now().toString(), 10);
    private final JTable flights = Ui.table(COLUMNS);
    private List<JsonObject> displayed = List.of();
    private String activeDate = "";
    private int offset;
    private final JButton previous = Ui.button("Previous", () -> load(Math.max(0, offset - PAGE_SIZE), activeDate));
    private final JButton next = Ui.button("Next", this::nextPage);
    private final JLabel count = new JLabel();
    private final JLabel result = new JLabel();

    FlightAdministration(FlightWindow window) {
        this.window = window;
        flights.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        flights.getSelectionModel().addListSelectionListener(event -> {
            int row = flights.getSelectedRow();
            if (row >= 0) flightId.setText(str(displayed.get(flights.convertRowIndexToModel(row)), "flightId"));
        });
        dateFilter.addActionListener(event -> refresh());
        previous.setEnabled(false);
        next.setEnabled(false);
        var filters = Ui.row(Ui.field("Operating date (optional)", dateFilter), Ui.button("Show flights", this::refresh));
        var controls = Ui.row(Ui.field("Flight ID", flightId), Ui.button("Details", this::details),
            Ui.button("Edit flight", this::update), Ui.button("Cancel flight", this::cancel), Ui.button("Add flight", this::create));
        page = Ui.page(Ui.stack(Ui.title("Flight administration"), filters, controls), Ui.tableScroll(flights, 370),
            Ui.stack(Ui.row(previous, next, count), result));
    }

    void refresh() {
        try {
            String date = dateFilter.getText().strip();
            load(0, date.isEmpty() ? "" : LocalDate.parse(date).toString());
        } catch (java.time.DateTimeException error) {
            window.status("Enter a valid operating date");
        }
    }

    private void nextPage() { load(offset + displayed.size(), activeDate); }

    private void load(int start, String date) {
        var request = obj("offset", start, "limit", PAGE_SIZE);
        if (!date.isEmpty()) request.addProperty("operatingDate", date);
        window.submit(() -> window.call("LIST_FLIGHTS", request), reply -> {
            flights.clearSelection();
            flightId.setText("");
            displayed = rows(reply, "flights");
            offset = start;
            activeDate = date;
            Ui.model(flights, COLUMNS, displayed.stream().map(flight -> new Object[]{
                str(flight, "flightNumber"), str(flight, "airline"), route(flight),
                str(flight, "departTime"), str(flight, "arriveTime"), str(flight, "status")
            }).toList());
            long total = num(reply, "total");
            count.setText(displayed.isEmpty() ? "No flights" : (start + 1) + "–" + (start + displayed.size()) + " of " + total);
            previous.setEnabled(start > 0);
            next.setEnabled(!displayed.isEmpty() && start + displayed.size() < total);
        });
    }

    private void details() {
        String id = id();
        if (id != null) window.submit(() -> detail(id), flight -> FlightDetails.show(window.frame, flight));
    }

    private void create() { editor(null); }

    private void update() {
        String id = id();
        if (id != null) window.submit(() -> detail(id), this::editor);
    }

    private JsonObject detail(String id) throws Exception {
        return rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").get(0);
    }

    private String id() {
        String id = flightId.getText().strip();
        if (id.isEmpty()) {
            window.status("Enter a flight ID");
            return null;
        }
        return id;
    }

    private void cancel() {
        String id = id();
        if (id == null) return;
        var reason = Ui.text("", 30);
        if (!Ui.confirm(window.frame, "Cancel flight", Ui.form("Flight ID", new JLabel(id), "Reason", reason), "Cancel flight")) return;
        window.submit(() -> window.call("CANCEL_FLIGHT", obj("flightId", id, "reason", reason.getText().strip())),
            reply -> {
                result.setText(id + " · " + str(reply, "status") + " · " + num(reply, "affectedBookings") + " bookings");
                load(offset, activeDate);
            });
    }

    private void editor(JsonObject flight) {
        boolean creating = flight == null;
        var airline = Ui.text(creating ? "" : str(flight, "airline"), 10);
        var number = Ui.text(creating ? "" : str(flight, "flightNumber"), 10);
        var date = new DateField(creating ? "" : str(flight, "operatingDate"), 10);
        var note = Ui.text(creating ? "" : str(flight, "airlineNote"), 38);
        var status = new JComboBox<>(new String[]{"SCHEDULED", "BOARDING", "DEPARTED", "LANDED"});
        if (!creating) status.setSelectedItem(str(flight, "status"));
        airline.setEditable(creating);
        number.setEditable(creating);
        date.setEditable(creating);
        status.setEnabled(!creating);
        var tabs = new JTabbedPane();
        var leg = new Editor(creating, 12, "Origin", "Destination", "Departure", "Arrival");
        leg.table.setRowHeight(38);
        leg.table.putClientProperty("terminateEditOnFocusLost", false);
        leg.table.setAutoResizeMode(JTable.AUTO_RESIZE_LAST_COLUMN);
        for (int column=2;column<=3;column++) {
            leg.table.getColumnModel().getColumn(column).setPreferredWidth(300);
            leg.table.getColumnModel().getColumn(column).setCellEditor(new DateField.TimeEditor());
        }
        var fare = new Editor(creating, 72, "Origin", "Destination", "Class", "Seats", "Fare VND");
        var baggage = new Editor(creating, 16, "Weight kg", "Price VND");
        var extras = new Editor(creating, 16, "Code", "Service", "Price VND");
        if (!creating) {
            for (var item : rows(flight, "legs"))
                leg.add(str(item, "origin"), str(item, "destination"), str(item, "departTime"), str(item, "arriveTime"));
            for (var item : rows(flight, "baggageOptions")) baggage.add(num(item, "weightKg"), num(item, "price"));
            for (var item : rows(flight, "extraServiceOptions"))
                extras.add(str(item, "code"), str(item, "name"), num(item, "price"));
        }
        tabs.addTab("Journey", leg.panel);
        tabs.addTab("Segment fares", fare.panel);
        tabs.addTab("Baggage", baggage.panel);
        tabs.addTab("Extra services", extras.panel);
        var form = Ui.form("Airline", airline, "Flight number", number, "Operating date", date, "Status", status, "Airline note", note);
        var dialog = new JDialog(window.frame, creating ? "Create flight" : "Update flight", Dialog.ModalityType.APPLICATION_MODAL);
        var save = Ui.button(creating ? "Create" : "Save", () -> {
            try {
                var request = creating
                    ? obj("airline", upper(airline.getText()), "flightNumber", upper(number.getText()),
                        "operatingDate", LocalDate.parse(date.getText().strip()).toString())
                    : obj("flightId", str(flight, "flightId"), "status", status.getSelectedItem());
                var text = note.getText().strip();
                if (!creating || !text.isEmpty()) request.add("airlineNote", obj("value", text.isEmpty() ? null : text).get("value"));
                if (leg.included()) request.add("legs", legs(leg));
                if (fare.included()) request.add("segmentFares", fares(fare));
                if (baggage.included()) request.add("baggageOptions", baggage(baggage));
                if (extras.included()) request.add("extraServiceOptions", services(extras));
                dialog.dispose();
                window.submit(() -> window.call(creating ? "CREATE_FLIGHT" : "UPDATE_FLIGHT", request), reply -> {
                    var saved = child(reply, "flight");
                    flightId.setText(str(saved, "flightId"));
                    result.setText(str(saved, "flightNumber") + " · " + route(saved) + " · "
                        + str(saved, "departTime") + " · " + str(saved, "status"));
                    dateFilter.setText(str(saved, "operatingDate"));
                    refresh();
                });
            } catch (java.time.DateTimeException error) {
                Ui.error(dialog, "Invalid operating date or flight time");
            } catch (IllegalArgumentException error) {
                Ui.error(dialog, error.getMessage());
            }
        });
        dialog.setContentPane(Ui.page(form, tabs, Ui.row(save, Ui.button("Cancel", dialog::dispose))));
        dialog.pack();
        dialog.setLocationRelativeTo(window.frame);
        dialog.setVisible(true);
    }

    private static JsonArray legs(Editor grid) {
        var values = new JsonArray();
        for (var row : grid.values()) values.add(obj("position", values.size() + 1, "origin", upper(row.get(0)),
            "destination", upper(row.get(1)), "departTime", dateTime(row.get(2)), "arriveTime", dateTime(row.get(3))));
        if (values.isEmpty()) throw new IllegalArgumentException("Add at least one flight leg");
        return values;
    }

    private static JsonArray fares(Editor grid) {
        var values = new JsonArray();
        for (var row : grid.values()) values.add(obj("origin", upper(row.get(0)), "destination", upper(row.get(1)),
            "classType", upper(row.get(2)), "seatCount", amount(row.get(3), "seat count"),
            "price", amount(row.get(4), "fare")));
        if (values.isEmpty()) throw new IllegalArgumentException("Add at least one segment fare");
        return values;
    }

    private static JsonArray baggage(Editor grid) {
        var values = new JsonArray();
        for (var row : grid.values()) values.add(obj("weightKg", amount(row.get(0), "baggage weight"),
            "price", amount(row.get(1), "baggage price")));
        return values;
    }

    private static JsonArray services(Editor grid) {
        var values = new JsonArray();
        for (var row : grid.values()) values.add(obj("code", upper(row.get(0)), "name", row.get(1),
            "price", amount(row.get(2), "service price")));
        return values;
    }

    private static String dateTime(String input) {
        return OffsetDateTime.parse(input.replace(' ', 'T')).format(java.time.format.DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX"));
    }

    private static long amount(String text, String field) {
        try {
            long amount = Long.parseLong(text);
            if (amount < 0) throw new NumberFormatException();
            return amount;
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("Invalid " + field);
        }
    }

    private static final class Editor {
        final JPanel panel;
        final JTable table;
        final DefaultTableModel model;
        final JCheckBox include = new JCheckBox("Replace");
        final boolean creating;

        Editor(boolean creating, int max, String... headers) {
            this.creating = creating;
            table = Ui.table(headers);
            model = new DefaultTableModel(headers, 0);
            table.setModel(model);
            table.putClientProperty("terminateEditOnFocusLost", true);
            var buttons = Ui.row(Ui.button("Add row", () -> {
                if (model.getRowCount() >= max || !finish()) return;
                model.addRow(new Object[headers.length]);
                include.setSelected(true);
            }), Ui.button("Remove row", () -> {
                int row = table.getSelectedRow();
                if (row >= 0 && finish()) {
                    model.removeRow(row);
                    include.setSelected(true);
                }
            }));
            if (!creating) buttons.add(include);
            panel = Ui.page(null, Ui.tableScroll(table, 180), buttons);
            model.addTableModelListener(event -> {
                if (event.getType() == javax.swing.event.TableModelEvent.UPDATE) include.setSelected(true);
            });
        }

        void add(Object... values) { model.addRow(values); }
        boolean included() { return creating || include.isSelected() || table.isEditing(); }
        boolean finish() { return !table.isEditing() || table.getCellEditor().stopCellEditing(); }
        List<List<String>> values() {
            if (!finish()) throw new IllegalArgumentException("Invalid table entry");
            var result = new ArrayList<List<String>>();
            for (int row = 0; row < model.getRowCount(); ++row) {
                var columns = new ArrayList<String>();
                for (int column = 0; column < model.getColumnCount(); ++column) {
                    Object value = model.getValueAt(row, column);
                    columns.add(value == null ? "" : value.toString().strip());
                }
                result.add(columns);
            }
            return result;
        }
    }
}
