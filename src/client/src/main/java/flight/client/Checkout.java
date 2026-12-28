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
    private String operation = UUID.randomUUID().toString();
    private JsonObject lastDraft;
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
        var passengerTabs = new JTabbedPane();
        long totalFare = airfare();
        var charges = Ui.form("Flight fares", new JLabel(vnd(totalFare)),
            "Total", new JLabel(vnd(totalFare)),
            "Wallet balance", new JLabel(vnd(balance)));
        for (int i = 0; i < passengerCount; ++i) {
            JsonObject passenger = original == null ? null : child(original, "passenger");
            var traveler = new Traveler(passenger);
            travelers.add(traveler);
            String title = passenger == null ? "Passenger " + (i + 1) : str(passenger, "fullName");
            passengerTabs.addTab(title, scroll(traveler.form));
        }
        var dialog = new JDialog(window.frame, original == null ? "Book flights" : "Change ticket", Dialog.ModalityType.APPLICATION_MODAL);
        var confirm = Ui.primaryButton(original == null ? "Pay with wallet" : "Confirm change", () -> {});
        var close = Ui.navButton("Cancel", dialog::dispose);
        var stages = new CardLayout();
        var cards = new JPanel(stages);
        var step = new JLabel();
        var back = Ui.navButton("Back", () -> {});
        var next = Ui.primaryButton("Next", () -> {});

        Runnable passengers = () -> {
            stages.show(cards, "passengers");
            step.setText("Passengers");
            back.setVisible(false);
            next.setVisible(true);
            confirm.setVisible(false);
            dialog.getRootPane().setDefaultButton(next);
        };
        Runnable review = () -> {
            stages.show(cards, "review");
            step.setText("Review & pay");
            back.setVisible(original == null);
            next.setVisible(false);
            confirm.setVisible(true);
            dialog.getRootPane().setDefaultButton(confirm);
        };
        next.addActionListener(event -> {
            try {
                request(email.getText().strip(), passengerTabs);
                review.run();
            } catch (IllegalArgumentException error) {
                Ui.error(dialog, error.getMessage());
            }
        });
        back.addActionListener(event -> passengers.run());
        confirm.addActionListener(event -> {
            try {
                var request = request(email.getText().strip(), passengerTabs);
                confirm.setEnabled(false);
                back.setEnabled(false);
                close.setEnabled(false);
                dialog.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
                window.submit(() -> window.call(original == null ? "RESERVE_BOOKING" : "CHANGE_TICKET", request), reply -> {
                    dialog.dispose();
                    showReceipt(reply);
                    purchased.run();
                }, failure -> {
                    confirm.setEnabled(true);
                    back.setEnabled(original == null && failure instanceof Connection.ProtocolError);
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
        var contact = Ui.form("Email", email);
        cards.add(Ui.page(contact, passengerTabs, null), "passengers");
        cards.add(Ui.stack(recap, charges, new JLabel("Payment method: Wallet")), "review");
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(Ui.page(step, cards, Ui.row(back, next, confirm, close)));
        if (original == null) passengers.run();
        else review.run();
        dialog.pack();
        dialog.setLocationRelativeTo(window.frame);
        dialog.setVisible(true);
    }

    private static JScrollPane scroll(JPanel form) {
        var scroll = new JScrollPane(form);
        scroll.setPreferredSize(new Dimension(610, 310));
        return scroll;
    }

    private long airfare() {
        return fares.stream().mapToLong(FlightSearch.Fare::unitFare).sum() * passengerCount;
    }

    private JsonObject request(String email, JTabbedPane passengerTabs) {
        var picks = new JsonArray();
        for (int i = 0; i < fares.size(); ++i) {
            var fare = fares.get(i);
            var flight = flights.get(i);
            picks.add(obj("flightId", fare.id(), "startLeg", 1, "endLeg", rows(flight, "legs").size(),
                "classType", fare.cabin(), "airline", str(flight, "airline")));
        }
        var booking = obj("flights", picks);
        if (original == null) {
            if (email.isBlank()) throw new IllegalArgumentException("Enter an email address");
            var people = new JsonArray();
            for (int i = 0; i < travelers.size(); ++i) {
                try {
                    people.add(travelers.get(i).passenger(i + 1));
                } catch (IllegalArgumentException error) {
                    passengerTabs.setSelectedIndex(i);
                    throw error;
                }
            }
            booking.add("passengers", people);
            booking.add("contact", obj("email", email));
        }
        if (lastDraft != null && !lastDraft.equals(booking)) operation = UUID.randomUUID().toString();
        lastDraft = booking;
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
        Ui.show(window.frame, original == null ? "Booking confirmed" : "Ticket changed", content);
    }

    private static final class Traveler {
        final JPanel form = Ui.stack();
        final JTextField name;
        final DateField birth;
        final JTextField document;

        Traveler(JsonObject passenger) {
            name = Ui.text(passenger == null ? "" : str(passenger, "fullName"), 23);
            birth = new DateField(passenger == null ? "" : str(passenger, "birthDate"), 15, LocalDate.of(2000, 1, 1));
            birth.setToolTipText("YYYY-MM-DD or DD/MM/YYYY");
            document = Ui.text(passenger == null ? "" : str(passenger, "idNumber"), 23);
            name.setEditable(passenger == null);
            birth.setEditable(passenger == null);
            document.setEditable(passenger == null);
            form.add(Ui.form("Full name", name, "Date of birth", birth, "Document number", document));
        }

        JsonObject passenger(int index) {
            String prefix = "Passenger " + index + ": ";
            String fullName = name.getText().strip();
            String docNumber = document.getText().strip();
            String rawBirth = birth.getText().strip();
            if (fullName.isEmpty() || docNumber.isEmpty())
                throw new IllegalArgumentException(prefix + "Enter full name and document number");
            if (rawBirth.isEmpty())
                throw new IllegalArgumentException(prefix + "Enter date of birth (YYYY-MM-DD or DD/MM/YYYY)");
            var date = DateField.parseFlexible(rawBirth);
            if (date == null)
                throw new IllegalArgumentException(prefix + "Invalid date of birth (use YYYY-MM-DD or DD/MM/YYYY)");
            if (!date.isBefore(LocalDate.now()))
                throw new IllegalArgumentException(prefix + "Date of birth must be before today");
            birth.setText(date.toString());
            return obj("fullName", fullName, "birthDate", date.toString(), "idNumber", docNumber);
        }
    }
}
