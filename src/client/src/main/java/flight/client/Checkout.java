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
        show(purchased, () -> {});
    }

    void show(Runnable purchased, Runnable onSoldOut) {
        var email = Ui.text("", 27);
        email.setToolTipText("E-ticket codes will be sent to this email address");
        var passengerTabs = new JTabbedPane();
        long totalFare = airfare();
        long remaining = balance - totalFare;
        var totalLabel = new JLabel(vnd(totalFare), SwingConstants.RIGHT);
        totalLabel.setFont(Ui.FONT.deriveFont(Font.BOLD, 15f));
        totalLabel.setForeground(Ui.INK);
        var balanceLabel = new JLabel(vnd(balance), SwingConstants.RIGHT);
        balanceLabel.setFont(Ui.FONT);
        var remainingLabel = new JLabel(remaining >= 0
            ? vnd(remaining) + (original == null ? "" : " (+ refund of original ticket)")
            : "-" + vnd(-remaining) + (original == null ? " (shortfall)" : " (before refund)"), SwingConstants.RIGHT);
        remainingLabel.setFont(Ui.FONT.deriveFont(Font.BOLD));
        remainingLabel.setForeground(remaining >= 0 ? new Color(20, 108, 56) : new Color(185, 28, 28));
        var chargesForm = Ui.form(
            "Trip total" + (passengerCount > 1 ? " (" + passengerCount + " passengers)" : ""), totalLabel,
            "Current wallet balance", balanceLabel,
            "Balance after payment", remainingLabel);
        chargesForm.setOpaque(false);
        var charges = Ui.card(chargesForm);
        for (int i = 0; i < passengerCount; ++i) {
            JsonObject passenger = original == null ? null : child(original, "passenger");
            var traveler = new Traveler(passenger);
            travelers.add(traveler);
            String title = passenger == null ? "Passenger " + (i + 1) : str(passenger, "fullName");
            passengerTabs.addTab(title, scroll(traveler.form));
        }
        var dialog = new JDialog(window.frame, original == null ? "Book flights" : "Change ticket", Dialog.ModalityType.APPLICATION_MODAL);
        var confirm = Ui.primaryButton(original == null ? "Pay with wallet" : "Confirm change", () -> {});
        var soldOut = new boolean[]{false};
        var close = Ui.navButton("Cancel", dialog::dispose);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent event) {
                if (soldOut[0]) onSoldOut.run();
            }
        });
        var stages = new CardLayout();
        var cards = new JPanel(stages);
        var step = new JLabel();
        step.setFont(Ui.FONT.deriveFont(Font.BOLD, 18f));
        step.setForeground(Ui.INK);
        var back = Ui.navButton("Back", () -> {});
        var next = Ui.primaryButton("Next", () -> {});

        Runnable passengers = () -> {
            stages.show(cards, "passengers");
            step.setText("Step 1 of 2 · Passengers");
            back.setVisible(false);
            next.setVisible(true);
            confirm.setVisible(false);
            dialog.getRootPane().setDefaultButton(next);
        };
        Runnable review = () -> {
            stages.show(cards, "review");
            step.setText(original == null ? "Step 2 of 2 · Review & pay" : "Review ticket change");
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
                    showReceipt(reply, original == null ? email.getText().strip() : "");
                    purchased.run();
                }, failure -> {
                    confirm.setEnabled(true);
                    back.setEnabled(original == null && failure instanceof Connection.ProtocolError);
                    close.setEnabled(true);
                    dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                    window.report(failure);
                    String error = failure instanceof Connection.ProtocolError rejected ? rejected.code : "Connection interrupted";
                    if ("E_SOLD_OUT".equals(error)) soldOut[0] = true;
                    Ui.error(dialog, error.startsWith("E_") ? window.statusText() : error);
                });
            } catch (IllegalArgumentException error) {
                Ui.error(dialog, error.getMessage());
            }
        });
        var recapRows = new ArrayList<Component>();
        for (int i = 0; i < fares.size(); i++) {
            var fare = fares.get(i);
            String legTag = fares.size() == 2 ? (i == 0 ? "Outbound · " : "Return · ") : "";
            var left = new JLabel(legTag + fare.label());
            left.setFont(Ui.FONT.deriveFont(Font.BOLD, 13.5f));
            left.setForeground(Ui.INK);
            String priceText = passengerCount > 1
                ? vnd(fare.unitFare()) + " × " + passengerCount + " = " + vnd(fare.unitFare() * passengerCount)
                : vnd(fare.unitFare());
            var price = new JLabel(priceText);
            price.setFont(Ui.FONT.deriveFont(Font.BOLD, 13.5f));
            price.setForeground(Ui.INK);
            var right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
            right.setOpaque(false);
            right.add(Ui.classBadge(fare.cabin()));
            right.add(price);
            var line = new JPanel(new BorderLayout(12, 0));
            line.setOpaque(false);
            line.add(left, BorderLayout.WEST);
            line.add(right, BorderLayout.EAST);
            if (i > 0) recapRows.add(Box.createVerticalStrut(6));
            recapRows.add(Ui.card(line));
        }
        var recap = Ui.stack(recapRows.toArray(Component[]::new));
        var contactHint = new JLabel("E-ticket codes will be sent to this email address.");
        contactHint.setFont(Ui.FONT.deriveFont(12f));
        contactHint.setForeground(new Color(90, 106, 125));
        var contactForm = Ui.form("Contact email", email);
        contactForm.setOpaque(false);
        var contact = Ui.card(Ui.stack(contactForm, Box.createVerticalStrut(2), contactHint));
        var reviewItems = new ArrayList<Component>();
        reviewItems.add(recap);
        reviewItems.add(Box.createVerticalStrut(10));
        reviewItems.add(charges);
        if (original == null && remaining < 0) {
            var warningText = new JLabel("Insufficient wallet balance: you need " + vnd(-remaining)
                + " more to complete this booking. Submitting will be rejected by the server (E_INSUFFICIENT_BALANCE).");
            warningText.setFont(Ui.FONT.deriveFont(Font.BOLD, 12.5f));
            warningText.setForeground(new Color(160, 35, 35));
            var banner = new JPanel(new BorderLayout());
            banner.setOpaque(true);
            banner.setBackground(new Color(252, 226, 226));
            banner.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(252, 165, 165)),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
            banner.add(warningText, BorderLayout.CENTER);
            reviewItems.add(Box.createVerticalStrut(10));
            reviewItems.add(banner);
        } else if (original != null) {
            var noteText = new JLabel("Your original ticket will be refunded to your wallet before the replacement ticket is charged.");
            noteText.setFont(Ui.FONT.deriveFont(12.5f));
            noteText.setForeground(new Color(3, 105, 161));
            var banner = new JPanel(new BorderLayout());
            banner.setOpaque(true);
            banner.setBackground(new Color(224, 242, 254));
            banner.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(147, 197, 253)),
                BorderFactory.createEmptyBorder(8, 12, 8, 12)));
            banner.add(noteText, BorderLayout.CENTER);
            reviewItems.add(Box.createVerticalStrut(10));
            reviewItems.add(banner);
        }
        cards.add(Ui.page(contact, passengerTabs, null), "passengers");
        var reviewPanel = new JPanel(new BorderLayout());
        reviewPanel.setOpaque(false);
        reviewPanel.add(Ui.stack(reviewItems.toArray(Component[]::new)), BorderLayout.NORTH);
        cards.add(reviewPanel, "review");
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(Ui.page(step, cards, Ui.row(back, next, confirm, close)));
        Ui.escapeToClose(dialog, close);
        dialog.setMinimumSize(new Dimension(650, 440));
        if (original == null) passengers.run();
        else review.run();
        dialog.pack();
        dialog.setLocationRelativeTo(window.frame);
        dialog.setVisible(true);
    }

    private static JScrollPane scroll(JPanel form) {
        var topAligned = new JPanel(new BorderLayout());
        topAligned.setBackground(Color.WHITE);
        topAligned.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        form.setOpaque(false);
        topAligned.add(form, BorderLayout.NORTH);
        var scroll = new JScrollPane(topAligned);
        scroll.setPreferredSize(new Dimension(610, 290));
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

    private void showReceipt(JsonObject reply, String email) {
        var tx = child(reply, "transaction");
        String charged = vnd(num(tx, "amount")) + " (" + str(tx, "status") + ")";
        long balanceAfter = num(reply, "balance");
        window.updateBalance(balanceAfter);
        var fields = new ArrayList<Object>();
        fields.add("Booking");
        fields.add(new JLabel(str(reply, "bookingId")));
        var statusWrap = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        statusWrap.setOpaque(false);
        statusWrap.add(Ui.statusBadge(str(reply, "status")));
        fields.add("Status");
        fields.add(statusWrap);
        fields.add("Charged");
        var chargedLabel = new JLabel(charged);
        chargedLabel.setFont(Ui.FONT.deriveFont(Font.BOLD));
        fields.add(chargedLabel);
        if (reply.has("refundTransaction") && reply.get("refundTransaction").isJsonObject()) {
            var refund = child(reply, "refundTransaction");
            fields.add("Refund");
            fields.add(new JLabel(vnd(num(refund, "amount")) + " (" + str(refund, "status") + ")"));
        }
        fields.add("Wallet balance");
        fields.add(new JLabel(vnd(balanceAfter)));
        if (reply.has("ticketNumbers") && reply.get("ticketNumbers").isJsonArray()) {
            var list = new ArrayList<String>();
            for (var el : reply.getAsJsonArray("ticketNumbers")) list.add(el.getAsString());
            fields.add("Tickets");
            fields.add(new JLabel(String.join(", ", list)));
        } else if (reply.has("ticketNumber")) {
            fields.add("Ticket");
            fields.add(new JLabel(str(reply, "ticketNumber")));
        }
        var form = Ui.form(fields.toArray());
        form.setOpaque(false);
        var content = Ui.stack(Ui.card(form));
        if (!email.isEmpty()) {
            var note = new JLabel("E-ticket code(s) queued for delivery to " + email);
            note.setFont(Ui.FONT.deriveFont(Font.ITALIC, 12f));
            note.setForeground(new Color(90, 106, 125));
            content.add(Box.createVerticalStrut(8));
            content.add(note);
        }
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
