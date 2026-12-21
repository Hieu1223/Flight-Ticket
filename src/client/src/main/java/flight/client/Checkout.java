package flight.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static flight.client.Jsons.*;

final class Checkout {
    private final FlightWindow window;
    private final List<FlightSearch.Fare> fares;
    private final List<JsonObject> flights;
    private final JsonObject original;
    private final int passengerCount;
    private final long balance;
    private final String operation = UUID.randomUUID().toString();
    private final List<Traveler> travelers = new ArrayList<>();

    Checkout(FlightWindow window, List<FlightSearch.Fare> fares, List<JsonObject> flights, JsonObject original, int passengerCount, long balance) {
        this.window = window;
        this.fares = fares;
        this.passengerCount = passengerCount;
        this.flights = flights;
        this.original = original;
        this.balance = balance;
    }

    void show(Runnable purchased) {
        var email = Ui.text("", 27);
        var phone = Ui.text("", 27);
        var passengerTabs = new JTabbedPane();
        long baseFare = airfare();
        var price = new JLabel(vnd(baseFare));
        var charges = Ui.form("Estimated total", price, "Wallet balance", new JLabel(vnd(balance)));
        for (int i = 0; i < passengerCount; ++i) {
            JsonObject passenger = original == null ? null : child(original, "passenger");
            var traveler = new Traveler(passenger, flights, () -> price.setText(vnd(total())));
            travelers.add(traveler);
            var scroll = new JScrollPane(traveler.form);
            scroll.setPreferredSize(new Dimension(610, 340));
            passengerTabs.addTab(passenger == null ? "Passenger " + (i + 1) : str(passenger, "fullName"), scroll);
        }
        var dialog = new JDialog(window.frame, original == null ? "Payment" : "Change ticket", Dialog.ModalityType.APPLICATION_MODAL);
        var confirm = new JButton(original == null ? "Pay with wallet" : "Confirm change");
        confirm.setFont(Ui.FONT);
        var close = Ui.button("Cancel", dialog::dispose);
        confirm.addActionListener(event -> {
            try {
                var request = request(email.getText().strip(), phone.getText().strip());
                confirm.setEnabled(false);
                close.setEnabled(false);
                dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
                window.submit(() -> window.call(original == null ? "RESERVE_BOOKING" : "CHANGE_TICKET", request), reply -> {
                    dialog.dispose();
                    showReceipt(reply);
                    purchased.run();
                }, failure -> {
                    confirm.setEnabled(true);
                    close.setEnabled(true);
                    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                    window.report(failure);
                    String error = failure instanceof Connection.ProtocolError rejected ? rejected.code : "Connection interrupted";
                    Ui.error(dialog, error.startsWith("E_") ? window.statusText() : error);
                });
            } catch (IllegalArgumentException error) {
                Ui.error(dialog, error.getMessage());
            }
        });
        var recap = Ui.stack(fares.stream().map(fare -> new JLabel(fare.label())).toArray(Component[]::new));
        if (original == null) recap.add(Ui.form("Email", email, "Phone", phone));
        var controls = Ui.stack(charges, Ui.row(confirm, close));
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(Ui.page(recap, passengerTabs, controls));
        dialog.getRootPane().setDefaultButton(confirm);
        dialog.pack();
        dialog.setLocationRelativeTo(window.frame);
        dialog.setVisible(true);
    }

    private long total() {
        return airfare() + travelers.stream().mapToLong(Traveler::price).sum();
    }

    private long airfare() {
        return fares.stream().mapToLong(FlightSearch.Fare::unitFare).sum() * passengerCount;
    }

    private JsonObject request(String email, String phone) {
        var picks = new JsonArray();
        for (int i = 0; i < fares.size(); ++i) {
            var fare = fares.get(i);
            var flight = flights.get(i);
            picks.add(obj("flightId", fare.id(), "startLeg", 1, "endLeg", rows(flight, "legs").size(),
                "classType", fare.cabin(), "airline", str(flight, "airline")));
        }
        var booking = obj("flights", picks);
        if (original == null) {
            if (email.isBlank() || phone.isBlank()) throw new IllegalArgumentException("Enter an email address and phone number");
            var people = new JsonArray();
            for (var traveler : travelers) people.add(traveler.passenger());
            booking.add("passengers", people);
            booking.add("contact", obj("email", email, "phone", phone));
        } else booking.add("addOns", travelers.get(0).addOns());
        var request = obj("idempotencyKey", operation, "booking", booking);
        if (original != null) request.addProperty("ticketNumber", str(original, "ticketNumber"));
        return request;
    }

    private void showReceipt(JsonObject reply) {
        var summary = Ui.form("Booking", new JLabel(str(reply, "bookingId")), "Status", new JLabel(str(reply, "status")),
            "Charged", new JLabel(vnd(num(child(reply, "transaction"), "amount"))),
            "Wallet balance", new JLabel(vnd(num(reply, "balance"))));
        var content = Ui.stack(summary);
        if (reply.has("refundTransaction") && reply.get("refundTransaction").isJsonObject())
            content.add(Ui.form("Refund", new JLabel(vnd(num(child(reply, "refundTransaction"), "amount")))));
        if (reply.has("ticketNumber")) content.add(Ui.form("Ticket", new JLabel(str(reply, "ticketNumber"))));
        Ui.show(window.frame, "Booking", content);
    }

    private static final class Traveler {
        final JPanel form = Ui.stack();
        final JTextField name;
        final DateField birth;
        final JTextField document;
        final List<AddOns> options = new ArrayList<>();

        Traveler(JsonObject passenger, List<JsonObject> flights, Runnable changed) {
            name = Ui.text(passenger == null ? "" : str(passenger, "fullName"), 23);
            birth = new DateField(passenger == null ? "" : str(passenger, "birthDate"), 15);
            document = Ui.text(passenger == null ? "" : str(passenger, "idNumber"), 23);
            name.setEditable(passenger == null);
            birth.setEditable(passenger == null);
            document.setEditable(passenger == null);
            form.add(Ui.form("Full name", name, "Date of birth", birth, "Document number", document));
            for (var flight : flights) {
                var addOns = new AddOns(flight, changed);
                if (!addOns.choices.isEmpty()) {
                    options.add(addOns);
                    form.add(Ui.row(new JLabel(str(flight, "flightNumber") + " · " + route(flight))));
                    form.add(addOns.form);
                }
            }
        }

        long price() {
            return options.stream().mapToLong(AddOns::price).sum();
        }

        JsonArray addOns() {
            var result = new JsonArray();
            for (var option : options) if (option.hasSelections()) result.add(option.request());
            return result;
        }

        JsonObject passenger() {
            try {
                var date = LocalDate.parse(birth.getText().strip());
                if (name.getText().isBlank() || document.getText().isBlank() || !date.isBefore(LocalDate.now()))
                    throw new IllegalArgumentException("Enter the passenger's name, birth date and document number");
                return obj("fullName", name.getText().strip(), "birthDate", date.toString(),
                    "idNumber", document.getText().strip(), "addOns", addOns());
            } catch (java.time.DateTimeException error) {
                throw new IllegalArgumentException("Invalid date of birth");
            }
        }
    }

    private static final class AddOns {
        final JsonObject flight;
        final JPanel form;
        final List<Choice> choices = new ArrayList<>();

        AddOns(JsonObject flight, Runnable changed) {
            this.flight = flight;
            var fields = new ArrayList<>();
            for (var bag : rows(flight, "baggageOptions")) {
                add(fields, "Baggage " + num(bag, "weightKg") + " kg", bag, true, changed);
            }
            for (var service : rows(flight, "extraServiceOptions")) {
                add(fields, str(service, "name"), service, false, changed);
            }
            form = Ui.form(fields.toArray());
        }

        private void add(List<Object> fields, String name, JsonObject value, boolean baggage, Runnable changed) {
            var amount = new JSpinner(new SpinnerNumberModel(0, 0, 6, 1));
            amount.addChangeListener(event -> changed.run());
            choices.add(new Choice(baggage, value, amount));
            fields.add(name + " · " + vnd(num(value, "price")));
            fields.add(amount);
        }

        boolean hasSelections() { return choices.stream().anyMatch(option -> option.count() > 0); }

        long price() {
            return choices.stream().mapToLong(choice -> choice.count() * num(choice.option(), "price")).sum();
        }

        JsonObject request() {
            var baggage = new JsonArray();
            var services = new JsonArray();
            for (var choice : choices) {
                int count = choice.count();
                if (count == 0) continue;
                if (choice.baggage()) baggage.add(obj("weightKg", num(choice.option(), "weightKg"), "quantity", count));
                else services.add(obj("code", str(choice.option(), "code"), "quantity", count));
            }
            return obj("flightId", str(flight, "flightId"), "startLeg", 1, "endLeg", rows(flight, "legs").size(),
                "baggage", baggage, "extraServices", services);
        }
    }

    private record Choice(boolean baggage, JsonObject option, JSpinner spinner) {
        int count() { return ((Number) spinner.getValue()).intValue(); }
    }
}
