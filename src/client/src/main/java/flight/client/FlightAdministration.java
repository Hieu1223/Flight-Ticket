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
    private final DateField dateFilter = new DateField(LocalDate.now().toString(), 10);
    private final JTable flights = Ui.table(COLUMNS);
    private List<JsonObject> displayed = List.of();
    private String activeDate = "";
    private int offset;
    private final JButton previous = Ui.button("Previous", () -> load(Math.max(0, offset - PAGE_SIZE), activeDate));
    private final JButton next = Ui.button("Next", this::nextPage);
    private final JButton details = Ui.button("Details", this::details);
    private final JButton edit = Ui.button("Edit flight", this::update);
    private final JButton cancel = Ui.button("Cancel flight", this::cancel);
    private final JLabel count = new JLabel();
    private final JLabel result = new JLabel();

    FlightAdministration(FlightWindow window) {
        this.window = window;
        flights.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        flights.getSelectionModel().addListSelectionListener(event -> updateActions());
        dateFilter.addActionListener(event -> refresh());
        previous.setEnabled(false);
        next.setEnabled(false);
        updateActions();
        var filters = Ui.row(Ui.field("Operating date", dateFilter), Ui.button("Show flights", this::refresh),
            Ui.button("All dates", () -> {
                dateFilter.setText("");
                refresh();
            }));
        var actions = Ui.row(Ui.button("Add flight", () -> editor(null)), details, edit, cancel);
        page = Ui.page(Ui.stack(Ui.title("Flight administration"), filters, actions), Ui.tableScroll(flights, 370),
            Ui.stack(Ui.row(previous, next, count), result));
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
        details.setEnabled(flight != null);
        edit.setEnabled(flight != null && !status.equals("CANCELLED"));
        cancel.setEnabled(flight != null && !status.equals("CANCELLED") && !status.equals("LANDED"));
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
        var selected = selection();
        String selectedId = selected == null ? "" : str(selected, "flightId");
        window.submit(() -> window.call("LIST_FLIGHTS", request), reply -> {
            flights.clearSelection();
            displayed = rows(reply, "flights");
            offset = start;
            activeDate = date;
            Ui.model(flights, COLUMNS, displayed.stream().map(flight -> new Object[]{
                str(flight, "flightNumber"), str(flight, "airline"), route(flight),
                str(flight, "departTime"), str(flight, "arriveTime"), str(flight, "status")
            }).toList());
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

    private void details() {
        var flight = selection();
        if (flight == null) return;
        String id = str(flight, "flightId");
        window.submit(() -> rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").getFirst(),
            data -> FlightDetails.show(window.frame, data));
    }

    private void update() {
        var flight = selection();
        if (flight == null) return;
        String id = str(flight, "flightId");
        window.submit(() -> child(window.call("GET_ADMIN_FLIGHT", obj("flightId", id)), "flight"), this::editor);
    }

    private void cancel() {
        var flight = selection();
        if (flight == null) return;
        String id = str(flight, "flightId");
        var dialog = new JDialog(window.frame, "Cancel flight", Dialog.ModalityType.APPLICATION_MODAL);
        var reason = Ui.text("", 30);
        var close = Ui.button("Back", dialog::dispose);
        var confirm = new JButton("Confirm cancellation");
        confirm.addActionListener(event -> {
            String text = reason.getText().strip();
            if (text.isEmpty() || text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 200) {
                Ui.error(dialog, "Enter a cancellation reason of up to 200 UTF-8 bytes.");
                return;
            }
            save(dialog, confirm, close, "CANCEL_FLIGHT", obj("flightId", id, "reason", text), reply -> {
                result.setText(str(flight, "flightNumber") + " cancelled · " + num(reply, "affectedBookings") + " affected bookings");
                load(offset, activeDate);
            });
        });
        var form = Ui.form("Flight", new JLabel(str(flight, "flightNumber") + " · " + route(flight)),
            "Departure", new JLabel(str(flight, "departTime")), "Reason", reason);
        showDialog(dialog, form, confirm, close);
    }

    private void editor(JsonObject flight) {
        boolean creating = flight == null;
        var airline = Ui.text(creating ? "" : str(flight, "airline"), 10);
        var number = Ui.text(creating ? "" : str(flight, "flightNumber"), 10);
        String defaultDate = dateFilter.getText().strip();
        if (defaultDate.isEmpty()) defaultDate = LocalDate.now().toString();
        var date = new DateField(creating ? defaultDate : str(flight, "operatingDate"), 10);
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
            for (var item : rows(flight, "segmentFares"))
                fare.add(str(item, "origin"), str(item, "destination"), str(item, "classType"),
                    num(item, "seatCount"), num(item, "price"));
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
        var close = Ui.button("Close", dialog::dispose);
        var submit = new JButton(creating ? "Create" : "Save");
        submit.addActionListener(event -> {
            try {
                if (!leg.finish() || !fare.finish() || !baggage.finish() || !extras.finish()) {
                    throw new IllegalArgumentException("Finish editing the current table cell.");
                }
                var request = creating
                    ? obj("airline", upper(airline.getText()), "flightNumber", upper(number.getText()),
                        "operatingDate", LocalDate.parse(date.getText().strip()).toString())
                    : obj("flightId", str(flight, "flightId"));
                if (!creating && !str(flight, "status").equals(status.getSelectedItem())) {
                    request.addProperty("status", (String) status.getSelectedItem());
                }
                var text = note.getText().strip();
                String earlier = creating ? "" : str(flight, "airlineNote");
                if (!text.equals(earlier)) request.add("airlineNote", obj("value", text.isEmpty() ? null : text).get("value"));
                if (leg.included()) request.add("legs", legs(leg));
                if (fare.included()) request.add("segmentFares", fares(fare));
                if (baggage.included()) request.add("baggageOptions", baggage(baggage));
                if (extras.included()) request.add("extraServiceOptions", services(extras));
                if (!creating && request.size() == 1) {
                    dialog.dispose();
                    return;
                }
                save(dialog, submit, close, creating ? "CREATE_FLIGHT" : "UPDATE_FLIGHT", request, reply -> {
                    var saved = child(reply, "flight");
                    result.setText(str(saved, "flightNumber") + " · " + route(saved) + " · " + str(saved, "status"));
                    if (creating) {
                        dateFilter.setText(str(saved, "operatingDate"));
                        refresh();
                    } else load(offset, activeDate);
                });
            } catch (java.time.DateTimeException error) {
                Ui.error(dialog, "Enter a valid operating date and include a UTC offset in each flight time.");
            } catch (IllegalArgumentException error) {
                Ui.error(dialog, error.getMessage());
            }
        });
        var hint = new JLabel("Flight times use local date and time with UTC offset, e.g. 2027-01-15T08:20:00+07:00.");
        showDialog(dialog, Ui.page(Ui.stack(form, hint), tabs, null), submit, close);
    }

    private void save(JDialog dialog, JButton submit, JButton close, String handler, JsonObject request,
                      java.util.function.Consumer<JsonObject> success) {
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
        private boolean changed;
        final boolean creating;

        Editor(boolean creating, int max, String... headers) {
            this.creating = creating;
            table = Ui.table(headers);
            model = new DefaultTableModel(headers, 0) {
                @Override public void setValueAt(Object value, int row, int column) {
                    var old = getValueAt(row, column);
                    if (!java.util.Objects.toString(old, "").equals(java.util.Objects.toString(value, ""))) {
                        super.setValueAt(value, row, column);
                        changed = true;
                    }
                }
            };
            table.setModel(model);
            table.putClientProperty("terminateEditOnFocusLost", true);
            var buttons = Ui.row(Ui.button("Add row", () -> {
                if (model.getRowCount() >= max || !finish()) return;
                model.addRow(new Object[headers.length]);
                changed = true;
            }), Ui.button("Remove row", () -> {
                int row = table.getSelectedRow();
                if (row >= 0 && finish()) {
                    model.removeRow(row);
                    changed = true;
                }
            }));
            panel = Ui.page(null, Ui.tableScroll(table, 180), buttons);
        }

        void add(Object... values) { model.addRow(values); }
        boolean included() { return creating || changed; }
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
