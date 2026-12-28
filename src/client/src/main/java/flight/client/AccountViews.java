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
    private static final int NOTIFICATION_LIMIT = 20;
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
    private final ArrayDeque<Integer> notificationOffsets = new ArrayDeque<>();
    private final JButton notificationPrevious = Ui.button("Previous", this::previousNotifications);
    private final JButton notificationNext = Ui.button("Next", this::nextNotifications);
    private final JLabel notificationCount = new JLabel();
    private int notificationOffset;
    private int notificationPageSize;
    private boolean hasMoreNotifications;
    private boolean notificationsLoaded;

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
        notificationPrevious.setEnabled(false);
        notificationNext.setEnabled(false);
        notifications = Ui.page(Ui.row(Ui.title("Notifications")), new JScrollPane(eventTable),
            Ui.row(openNotification, Ui.button("Refresh", this::refreshNotifications),
                notificationPrevious, notificationNext, notificationCount));
    }

    void refreshSelected(Component tab) {
        if (tab == bookings) reservations.load();
        if (tab == tickets) documents.load();
        if (tab == wallet) history.load();
        if (tab == notifications) loadNotifications(notificationOffset, () -> {});
    }

    void clear() {
        for (var page : List.of(reservations, documents, history)) page.clear();
        Ui.model(eventTable, EVENTS, List.of());
        notificationOffsets.clear();
        notificationOffset = 0;
        notificationPageSize = 0;
        hasMoreNotifications = false;
        notificationsLoaded = false;
        notificationCount.setText("");
        notificationPrevious.setEnabled(false);
        notificationNext.setEnabled(false);
        balance.setText("");
    }

    private void refreshNotifications() {
        notificationOffsets.clear();
        loadNotifications(0, () -> {});
    }

    private void previousNotifications() {
        if (!notificationOffsets.isEmpty()) loadNotifications(notificationOffsets.peek(), notificationOffsets::pop);
    }

    private void nextNotifications() {
        if (!hasMoreNotifications || notificationPageSize == 0) return;
        int current = notificationOffset;
        loadNotifications(notificationOffset + notificationPageSize, () -> notificationOffsets.push(current));
    }

    private void loadNotifications(int start, Runnable navigation) {
        window.submit(() -> window.call("GET_NOTIFICATION_HISTORY", obj("offset", start, "limit", NOTIFICATION_LIMIT)),
            response -> {
                var items = rows(response, "notifications");
                notificationOffset = start;
                notificationPageSize = items.size();
                hasMoreNotifications = response.has("nextOffset") && !response.get("nextOffset").isJsonNull();
                notificationsLoaded = true;
                navigation.run();
                var tableRows = items.stream().map(this::formatNotification).toList();
                Ui.model(eventTable, EVENTS, tableRows);
                long total = num(response, "total");
                notificationCount.setText(items.isEmpty() ? "No notifications"
                    : (start + 1) + "–" + (start + items.size()) + " of " + total);
                notificationPrevious.setEnabled(!notificationOffsets.isEmpty());
                notificationNext.setEnabled(hasMoreNotifications);
            });
    }

    private Object[] formatNotification(JsonObject event) {
        String title = str(event, "title");
        String message = str(event, "message");
        if (title.isBlank()) title = str(event, "event").replace('_', ' ');
        if (title.isBlank()) title = "Notification";
        if (message.isBlank() && event.has("flightId")) {
            message = String.join(" · ", List.of("flightId", "status", "departTime", "reason").stream()
                .map(field -> str(event, field)).filter(value -> !value.isBlank()).toList());
        }
        return new Object[]{title, message, str(event, "createdAt")};
    }

    void addNotification(JsonObject event) {
        if (!notificationsLoaded) return;
        if (notificationOffset != 0) return;
        var row = formatNotification(event);
        var model = (javax.swing.table.DefaultTableModel) eventTable.getModel();
        for (int i = 0; i < model.getRowCount(); i++) {
            if (java.util.Objects.equals(model.getValueAt(i, 0), row[0])
                && java.util.Objects.equals(model.getValueAt(i, 1), row[1])
                && java.util.Objects.equals(model.getValueAt(i, 2), row[2])) return;
        }
        model.insertRow(0, row);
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
        String bookingId = str(ticket, "bookingId");
        window.submit(
            () -> window.call("GET_BOOKING", obj("bookingId", bookingId, "offset", 0, "limit", 20)),
            response -> showPrintPreview(ticket, child(response, "booking")));
    }

    private void showPrintPreview(JsonObject ticket, JsonObject booking) {
        var receipt = new TicketReceiptPanel(ticket, booking);
        var dialog = new JDialog(window.frame, "Print ticket · " + str(ticket, "ticketNumber"),
            Dialog.ModalityType.APPLICATION_MODAL);
        var printButton = Ui.button("Print", () -> {
            var job = java.awt.print.PrinterJob.getPrinterJob();
            job.setJobName("Ticket " + str(ticket, "ticketNumber"));
            job.setPrintable(receipt);
            if (!job.printDialog()) return;
            try {
                job.print();
                dialog.dispose();
            } catch (PrinterException | HeadlessException error) {
                Ui.error(dialog, "Printer unavailable");
            }
        });
        var closeButton = Ui.button("Close", dialog::dispose);
        var backdrop = new JPanel(new GridBagLayout());
        backdrop.setBackground(new Color(226, 232, 240));
        backdrop.setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        backdrop.add(receipt);
        var scroll = new JScrollPane(backdrop);
        scroll.setPreferredSize(new Dimension(720, 620));
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(Ui.page(null, scroll, Ui.row(printButton, closeButton)));
        dialog.getRootPane().setDefaultButton(printButton);
        dialog.pack();
        dialog.setLocationRelativeTo(window.frame);
        dialog.setVisible(true);
    }

    private static final class TicketReceiptPanel extends JPanel implements java.awt.print.Printable {
        private static final int CARD_WIDTH = 640;
        private static final Color NAVY = new Color(20, 41, 64);
        private static final Color ACCENT = new Color(22, 88, 148);
        private static final Color MUTED = new Color(90, 106, 125);
        private static final Color LINE = new Color(214, 222, 232);
        private static final Color SOFT = new Color(246, 249, 253);

        TicketReceiptPanel(JsonObject ticket, JsonObject booking) {
            setLayout(new GridBagLayout());
            setBackground(Color.WHITE);
            setBorder(BorderFactory.createLineBorder(LINE, 1));
            int row = 0;

            // Header banner
            var header = new JPanel(new GridLayout(2, 1, 0, 3));
            header.setBackground(NAVY);
            header.setBorder(BorderFactory.createEmptyBorder(18, 24, 18, 24));
            var title = new JLabel("FLIGHT TICKET RECEIPT", SwingConstants.CENTER);
            title.setFont(new Font("Segoe UI", Font.BOLD, 20));
            title.setForeground(Color.WHITE);
            var subtitle = new JLabel("Electronic Ticket (E-TKT)", SwingConstants.CENTER);
            subtitle.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            subtitle.setForeground(new Color(202, 217, 235));
            header.add(title);
            header.add(subtitle);
            addRow(header, row++);

            // Ticket & booking metadata
            var meta = new JPanel(new GridLayout(2, 2, 16, 10));
            meta.setBackground(SOFT);
            meta.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, LINE),
                BorderFactory.createEmptyBorder(14, 24, 14, 24)));
            meta.add(metaItem("TICKET NUMBER", str(ticket, "ticketNumber"), true));
            meta.add(metaItem("BOOKING REFERENCE", str(ticket, "bookingId"), true));
            meta.add(metaItem("ISSUED AT", formatReceiptTime(str(ticket, "issuedAt")), false));
            meta.add(metaStatus("STATUS", str(booking, "status")));
            addRow(meta, row++);

            // Passenger section
            var passenger = child(ticket, "passenger");
            var contact = booking.has("contact") && booking.get("contact").isJsonObject()
                ? child(booking, "contact") : obj();
            var paxGrid = new JPanel(new GridLayout(2, 2, 16, 8));
            paxGrid.setOpaque(false);
            paxGrid.add(metaItem("NAME", str(passenger, "fullName").toUpperCase(java.util.Locale.ROOT), true));
            paxGrid.add(metaItem("ID / PASSPORT", str(passenger, "idNumber"), false));
            paxGrid.add(metaItem("BIRTH DATE", str(passenger, "birthDate"), false));
            String contactText = String.join("  ·  ",
                List.of(str(contact, "email"), str(contact, "phone")).stream().filter(s -> !s.isBlank()).toList());
            paxGrid.add(metaItem("CONTACT", contactText.isBlank() ? "—" : contactText, false));
            addRow(section("PASSENGER", paxGrid), row++);

            // Coupon section
            var bookingFlights = rows(booking, "flights");
            var coupons = rows(ticket, "coupons");
            var bookedPassenger = findPassenger(booking, passenger);
            var couponList = new JPanel(new GridBagLayout());
            couponList.setOpaque(false);
            for (int i = 0; i < coupons.size(); i++) {
                var coupon = coupons.get(i);
                var flight = child(coupon, "flight");
                int seq = (int) num(coupon, "sequence");
                JsonObject segment = seq >= 1 && seq <= bookingFlights.size() ? bookingFlights.get(seq - 1) : obj();
                var cc = new GridBagConstraints();
                cc.gridx = 0;
                cc.gridy = i;
                cc.weightx = 1.0;
                cc.fill = GridBagConstraints.HORIZONTAL;
                cc.insets = new Insets(i == 0 ? 0 : 10, 0, 0, 0);
                couponList.add(couponCard(seq, coupon, flight, segment, bookedPassenger), cc);
            }
            addRow(section("COUPON", couponList), row++);

            // Summary section
            var summary = new JPanel(new BorderLayout());
            summary.setBackground(SOFT);
            summary.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 1, 0, LINE),
                BorderFactory.createEmptyBorder(14, 24, 14, 24)));
            summary.add(metaItem("BOOKING TOTAL", vnd(num(booking, "total")), true), BorderLayout.WEST);
            summary.add(metaItem("COUPONS", Integer.toString(coupons.size()), true), BorderLayout.EAST);
            addRow(summary, row++);

            // Footer
            var footer = new JPanel(new GridLayout(2, 1, 0, 3));
            footer.setBackground(Color.WHITE);
            footer.setBorder(BorderFactory.createEmptyBorder(14, 24, 18, 24));
            var note1 = new JLabel("Please arrive at the airport with your ID/passport matching this ticket.");
            var note2 = new JLabel("Keep your Booking Reference and Ticket Number for changes or refunds.");
            for (var n : List.of(note1, note2)) {
                n.setFont(new Font("Segoe UI", Font.PLAIN, 11));
                n.setForeground(MUTED);
                footer.add(n);
            }
            addRow(footer, row);
        }

        private void addRow(JComponent component, int row) {
            var gc = new GridBagConstraints();
            gc.gridx = 0;
            gc.gridy = row;
            gc.weightx = 1.0;
            gc.fill = GridBagConstraints.HORIZONTAL;
            gc.anchor = GridBagConstraints.NORTHWEST;
            add(component, gc);
        }

        private static JPanel section(String heading, JComponent body) {
            var panel = new JPanel(new BorderLayout(0, 8));
            panel.setBackground(Color.WHITE);
            panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, LINE),
                BorderFactory.createEmptyBorder(14, 24, 16, 24)));
            var label = new JLabel(heading);
            label.setFont(new Font("Segoe UI", Font.BOLD, 11));
            label.setForeground(ACCENT);
            panel.add(label, BorderLayout.NORTH);
            panel.add(body, BorderLayout.CENTER);
            return panel;
        }

        private static JPanel metaItem(String label, String value, boolean emphasized) {
            var panel = new JPanel(new BorderLayout(0, 2));
            panel.setOpaque(false);
            var key = new JLabel(label);
            key.setFont(new Font("Segoe UI", Font.BOLD, 10));
            key.setForeground(MUTED);
            var val = new JLabel(value.isBlank() ? "—" : value);
            val.setFont(new Font("Segoe UI", emphasized ? Font.BOLD : Font.PLAIN, emphasized ? 14 : 13));
            val.setForeground(NAVY);
            panel.add(key, BorderLayout.NORTH);
            panel.add(val, BorderLayout.CENTER);
            return panel;
        }

        private static JPanel metaStatus(String label, String status) {
            var panel = new JPanel(new BorderLayout(0, 2));
            panel.setOpaque(false);
            var key = new JLabel(label);
            key.setFont(new Font("Segoe UI", Font.BOLD, 10));
            key.setForeground(MUTED);
            var wrap = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
            wrap.setOpaque(false);
            wrap.add(statusBadge(status));
            panel.add(key, BorderLayout.NORTH);
            panel.add(wrap, BorderLayout.CENTER);
            return panel;
        }

        private static JLabel statusBadge(String status) {
            var badge = new JLabel(status.isBlank() ? "—" : status);
            badge.setOpaque(true);
            badge.setFont(new Font("Segoe UI", Font.BOLD, 10));
            badge.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
            Color bg, fg;
            switch (status) {
                case "CONFIRMED", "OPEN" -> { bg = new Color(220, 245, 229); fg = new Color(20, 108, 56); }
                case "CANCELLED" -> { bg = new Color(252, 226, 226); fg = new Color(160, 35, 35); }
                default -> { bg = new Color(254, 240, 209); fg = new Color(145, 92, 10); }
            }
            badge.setBackground(bg);
            badge.setForeground(fg);
            return badge;
        }

        private static JPanel couponCard(int seq, JsonObject coupon, JsonObject flight, JsonObject segment,
                                         JsonObject bookedPassenger) {
            var card = new JPanel(new GridBagLayout());
            card.setBackground(Color.WHITE);
            card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(LINE, 1),
                BorderFactory.createEmptyBorder(12, 16, 12, 16)));

            // Top line: sequence + flight + airline | class + status badge
            var top = new JPanel(new BorderLayout(8, 0));
            top.setOpaque(false);
            String code = str(flight, "flightNumber");
            String airline = str(flight, "airline");
            String carrier = FlightDetails.airlineName(airline);
            String carrierText = carrier.equals(airline) ? airline : carrier + " (" + airline + ")";
            var flightLabel = new JLabel("Coupon " + seq + "  ·  " + code + "  ·  " + carrierText);
            flightLabel.setFont(new Font("Segoe UI", Font.BOLD, 13));
            flightLabel.setForeground(NAVY);
            var right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
            right.setOpaque(false);
            var cabin = new JLabel(str(flight, "classType"));
            cabin.setFont(new Font("Segoe UI", Font.BOLD, 11));
            cabin.setForeground(MUTED);
            right.add(cabin);
            right.add(statusBadge(str(coupon, "status")));
            top.add(flightLabel, BorderLayout.WEST);
            top.add(right, BorderLayout.EAST);
            addCardRow(card, top, 0, 0);

            // Route line: ORIGIN  ------>  DESTINATION
            var routeRow = new JPanel(new GridBagLayout());
            routeRow.setOpaque(false);
            var gc = new GridBagConstraints();
            gc.gridy = 0;
            gc.anchor = GridBagConstraints.CENTER;

            var from = new JLabel(str(flight, "origin"));
            from.setFont(new Font("Segoe UI", Font.BOLD, 24));
            from.setForeground(NAVY);
            gc.gridx = 0; gc.weightx = 0;
            routeRow.add(from, gc);

            var arrow = new JComponent() {
                @Override public Dimension getPreferredSize() { return new Dimension(180, 20); }
                @Override protected void paintComponent(Graphics g) {
                    var g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    int y = getHeight() / 2;
                    int x1 = 16, x2 = getWidth() - 16;
                    g2.setColor(ACCENT);
                    g2.setStroke(new BasicStroke(2f));
                    g2.drawLine(x1, y, x2, y);
                    g2.fillPolygon(new int[]{x2 - 8, x2, x2 - 8}, new int[]{y - 5, y, y + 5}, 3);
                    g2.fillOval(x1 - 3, y - 3, 6, 6);
                    g2.dispose();
                }
            };
            gc.gridx = 1; gc.weightx = 1; gc.fill = GridBagConstraints.HORIZONTAL;
            routeRow.add(arrow, gc);

            var to = new JLabel(str(flight, "destination"));
            to.setFont(new Font("Segoe UI", Font.BOLD, 24));
            to.setForeground(NAVY);
            gc.gridx = 2; gc.weightx = 0; gc.fill = GridBagConstraints.NONE;
            routeRow.add(to, gc);
            addCardRow(card, routeRow, 1, 10);

            // Times row
            var times = new JPanel(new GridLayout(1, 2, 16, 0));
            times.setOpaque(false);
            times.add(metaItem("DEPARTS", segment.has("departTime") ? formatReceiptTime(str(segment, "departTime")) : "—", false));
            times.add(metaItem("ARRIVES", segment.has("arriveTime") ? formatReceiptTime(str(segment, "arriveTime")) : "—", false));
            addCardRow(card, times, 2, 10);

            // Add-ons row
            String addOns = formatAddOns(bookedPassenger, segment);
            addCardRow(card, metaItem("ADD-ONS", addOns.isEmpty() ? "None" : addOns, false), 3, 8);

            return card;
        }

        private static void addCardRow(JPanel card, JComponent component, int row, int topGap) {
            var gc = new GridBagConstraints();
            gc.gridx = 0;
            gc.gridy = row;
            gc.weightx = 1.0;
            gc.fill = GridBagConstraints.HORIZONTAL;
            gc.insets = new Insets(topGap, 0, 0, 0);
            card.add(component, gc);
        }

        @Override public Dimension getPreferredSize() {
            var size = super.getPreferredSize();
            return new Dimension(CARD_WIDTH, size.height);
        }

        @Override public Dimension getMaximumSize() {
            return getPreferredSize();
        }

        @Override public int print(Graphics graphics, java.awt.print.PageFormat pageFormat, int pageIndex) {
            if (pageIndex > 0) return java.awt.print.Printable.NO_SUCH_PAGE;
            setSize(getPreferredSize());
            addNotify();
            validate();
            layoutTree(this);
            var g2 = (Graphics2D) graphics.create();
            double scaleX = pageFormat.getImageableWidth() / getWidth();
            double scaleY = pageFormat.getImageableHeight() / getHeight();
            double scale = Math.min(1.0, Math.min(scaleX, scaleY));
            g2.translate(pageFormat.getImageableX(), pageFormat.getImageableY());
            g2.scale(scale, scale);
            printAll(g2);
            g2.dispose();
            return java.awt.print.Printable.PAGE_EXISTS;
        }

        private static void layoutTree(Container container) {
            container.doLayout();
            for (var child : container.getComponents()) {
                if (child instanceof Container sub) layoutTree(sub);
            }
        }
    }

    private static JsonObject findPassenger(JsonObject booking, JsonObject target) {
        String id = str(target, "idNumber");
        String name = str(target, "fullName");
        for (var p : rows(booking, "passengers")) {
            if (id.equals(str(p, "idNumber")) && name.equals(str(p, "fullName"))) return p;
        }
        return obj();
    }

    private static String formatAddOns(JsonObject passenger, JsonObject segment) {
        String flightId = str(segment, "flightId");
        if (flightId.isEmpty()) return "";
        var parts = new java.util.ArrayList<String>();
        for (var entry : rows(passenger, "addOns")) {
            if (!flightId.equals(str(entry, "flightId"))) continue;
            for (var bag : rows(entry, "baggage")) {
                parts.add("Baggage " + num(bag, "weightKg") + " kg ×" + num(bag, "quantity"));
            }
            for (var svc : rows(entry, "extraServices")) {
                parts.add(str(svc, "code") + " ×" + num(svc, "quantity"));
            }
        }
        return String.join(", ", parts);
    }

    private static String formatReceiptTime(String value) {
        try {
            return java.time.OffsetDateTime.parse(value)
                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm XXX"));
        } catch (java.time.DateTimeException error) {
            return value;
        }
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
