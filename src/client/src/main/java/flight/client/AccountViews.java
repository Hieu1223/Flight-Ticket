package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.*;
import java.awt.print.PrinterException;
import java.util.List;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Function;

import static flight.client.Jsons.*;

final class AccountViews {
    private static final String[] EVENTS = {"Event", "Title", "Message", "Time"};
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
    private final java.util.List<JsonObject> transientNotifications = new java.util.ArrayList<>();
    private final JButton notificationPrevious = Ui.navButton("Previous", this::previousNotifications);
    private final JButton notificationNext = Ui.navButton("Next", this::nextNotifications);
    private final JLabel notificationCount = new JLabel();
    private final JButton bookingDetailsButton = Ui.button("Details", this::showBooking);
    private final JButton ticketDetailsButton = Ui.button("Details", () -> withTicket(this::showTicket));
    private final JButton cancelTicketButton = Ui.button("Cancel ticket", () -> withTicket(this::cancel));
    private final JButton changeTicketButton = Ui.button("Change ticket", () -> withTicket(this::change));
    private final JButton printTicketButton = Ui.button("Print ticket", () -> withTicket(this::print));
    private int notificationOffset;
    private int notificationPageSize;
    private boolean hasMoreNotifications;
    private boolean notificationsLoaded;

    AccountViews(FlightWindow window) {
        this.window = window;
        reservations = new Page("LIST_BOOKINGS", "bookings",
            new String[]{"Booking", "Route", "Type", "Status", "Passengers", "Total", "Created"},
            row -> new Object[]{str(row, "bookingId"),
                "RETURN".equals(str(row, "type"))
                    ? str(row, "origin") + " ↔ " + str(row, "destination")
                    : route(row),
                str(row, "type"), str(row, "status"),
                num(row, "passengerCount"), vnd(num(row, "total")), Ui.formatLocalTime(str(row, "createdAt"))}, -1, 3)
            .widths(90, 115, 85, 145, 90, 130, 145)
            .alignRight(4, 5)
            .alignCenter(2)
            .onUpdate(this::updateBookingActions);
        reservations.table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) updateBookingActions();
        });
        reservations.table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)
                    && reservations.table.rowAtPoint(event.getPoint()) >= 0) {
                    showBooking();
                }
            }
        });
        documents = new Page("LIST_TICKETS", "tickets",
            new String[]{"Ticket", "Booking", "Passenger", "Class", "Status", "Fare", "Issued"},
            row -> new Object[]{str(row, "ticketNumber"), str(row, "bookingId"), str(row, "passengerName"),
                str(row, "classes"), str(row, "status"), vnd(num(row, "total")),
                Ui.formatLocalTime(str(row, "issuedAt"))}, 3, 4)
            .widths(95, 85, 165, 115, 105, 125, 140)
            .alignRight(5)
            .onUpdate(this::updateTicketActions);
        documents.table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) updateTicketActions();
        });
        documents.table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)
                    && documents.table.rowAtPoint(event.getPoint()) >= 0) {
                    withTicket(AccountViews.this::showTicket);
                }
            }
        });
        history = new Page("GET_TRANSACTION_HISTORY", "transactions",
            new String[]{"Transaction", "Type", "Booking", "Tickets", "Amount", "Status", "Date"},
            row -> new Object[]{str(row, "transactionId"), str(row, "kind"),
                str(row, "bookingId").isEmpty() ? "—" : str(row, "bookingId"),
                ticketList(row),
                vnd(num(row, "amount")), str(row, "status"),
                Ui.formatLocalTime(str(row, "createdAt"))}, -1, 1, 5)
            .widths(155, 85, 75, 225, 125, 105, 130)
            .alignRight(4);
        bookings = reservations.build(Ui.row(Ui.title("Bookings")), bookingDetailsButton);
        tickets = documents.build(Ui.row(Ui.title("Tickets")), ticketDetailsButton,
            cancelTicketButton, changeTicketButton, printTicketButton);
        balance.setFont(Ui.FONT.deriveFont(Font.BOLD, 19f));
        balance.setForeground(Ui.BLUE);
        wallet = history.build(Ui.row(Ui.title("Wallet"), balance));
        var openNotification = Ui.button("Read notification", this::readNotification);
        openNotification.setEnabled(false);
        eventTable.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) openNotification.setEnabled(eventTable.getSelectedRow() >= 0);
        });
        eventTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)
                    && eventTable.rowAtPoint(event.getPoint()) >= 0) {
                    readNotification();
                }
            }
        });
        configureEventTable();
        notificationCount.setFont(Ui.FONT.deriveFont(13f));
        notificationCount.setForeground(new Color(90, 106, 125));
        notificationPrevious.setEnabled(false);
        notificationNext.setEnabled(false);
        notifications = Ui.page(Ui.row(Ui.title("Notifications")), new JScrollPane(eventTable),
            Ui.row(openNotification, Ui.button("Refresh", this::refreshNotifications),
                notificationPrevious, notificationNext, notificationCount));
        updateBookingActions();
        updateTicketActions();
    }

    private void updateBookingActions() {
        boolean hasSelection = reservations.selection() != null;
        bookingDetailsButton.setEnabled(hasSelection);
        bookingDetailsButton.setToolTipText(hasSelection
            ? "View flights, passenger tickets, and payment details (or double-click a row)"
            : "Select a booking to view details");
    }

    private void updateTicketActions() {
        var ticket = documents.selection();
        boolean hasSelection = ticket != null;
        String status = ticket == null ? "" : str(ticket, "status");
        boolean cancellable = "OPEN".equals(status) || "PARTIAL".equals(status);
        boolean changeable = "OPEN".equals(status);
        ticketDetailsButton.setEnabled(hasSelection);
        printTicketButton.setEnabled(hasSelection);
        cancelTicketButton.setEnabled(cancellable);
        changeTicketButton.setEnabled(changeable);
        ticketDetailsButton.setToolTipText(hasSelection
            ? "View full e-ticket receipt and coupon details (or double-click a row)"
            : "Select a ticket to view details");
        printTicketButton.setToolTipText(hasSelection
            ? "Open printable e-ticket receipt"
            : "Select a ticket to print");
        cancelTicketButton.setToolTipText(cancellable
            ? "Cancel remaining OPEN coupons on this ticket and refund to wallet"
            : hasSelection ? "Only OPEN or PARTIAL tickets can be cancelled" : "Select a ticket to cancel");
        changeTicketButton.setToolTipText(changeable
            ? "Exchange this ticket for a new flight itinerary"
            : hasSelection ? "Only OPEN tickets can be changed" : "Select a ticket to change");
    }

    private void configureEventTable() {
        int[] widths = {145, 115, 535, 140};
        for (int i = 0; i < widths.length && i < eventTable.getColumnModel().getColumnCount(); i++) {
            eventTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        eventTable.getColumnModel().getColumn(0).setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                                     boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                String text = value == null ? "" : value.toString();
                setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
                setHorizontalAlignment(SwingConstants.CENTER);
                setBorder(new javax.swing.border.EmptyBorder(0, 8, 0, 8));
                if (!isSelected) {
                    int modelRow = table.convertRowIndexToModel(row);
                    String msg = modelRow >= 0 && modelRow < table.getModel().getRowCount()
                        ? java.util.Objects.toString(table.getModel().getValueAt(modelRow, 2), "") : "";
                    if ("FLIGHT_CHANGED".equals(text) && msg.contains("CANCELLED")) {
                        setBackground(Ui.statusBackground("CANCELLED"));
                        setForeground(Ui.statusForeground("CANCELLED"));
                    } else if ("FLIGHT_CHANGED".equals(text) && msg.contains("DELAYED")) {
                        setBackground(Ui.statusBackground("DELAYED"));
                        setForeground(Ui.statusForeground("DELAYED"));
                    } else if ("FLIGHT_CHANGED".equals(text)) {
                        setBackground(Ui.statusBackground("BOOKING"));
                        setForeground(Ui.statusForeground("BOOKING"));
                    } else {
                        setBackground(Ui.statusBackground(""));
                        setForeground(Ui.statusForeground(""));
                    }
                }
                return this;
            }
        });
    }

    void setBalance(long amount) {
        balance.setText("Balance: " + vnd(amount));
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
        configureEventTable();
        notificationOffsets.clear();
        transientNotifications.clear();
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
                var tableRows = new java.util.ArrayList<Object[]>();
                if (start == 0) {
                    for (var pending : transientNotifications) tableRows.add(formatNotification(pending));
                }
                for (var item : items) tableRows.add(formatNotification(item));
                Ui.model(eventTable, EVENTS, tableRows);
                configureEventTable();
                long total = num(response, "total");
                notificationCount.setText(tableRows.isEmpty() ? "No notifications"
                    : (start + 1) + "–" + (start + items.size()) + " of " + total);
                notificationPrevious.setEnabled(!notificationOffsets.isEmpty());
                notificationNext.setEnabled(hasMoreNotifications);
            });
    }

    private static final java.util.regex.Pattern ISO_TIMESTAMP =
        java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:Z|[+-]\\d{2}:\\d{2})");
    private static final java.time.format.DateTimeFormatter COMPACT_TIMESTAMP =
        java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm XXX");

    private static String formatEmbeddedTimestamps(String message) {
        if (message == null || message.isEmpty()) return "";
        var matcher = ISO_TIMESTAMP.matcher(message);
        var out = new StringBuilder();
        while (matcher.find()) {
            String raw = matcher.group();
            String formatted;
            try {
                formatted = java.time.OffsetDateTime.parse(raw).format(COMPACT_TIMESTAMP);
            } catch (java.time.DateTimeException ignored) {
                formatted = raw;
            }
            matcher.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(formatted));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private Object[] formatNotification(JsonObject event) {
        String eventName = str(event, "event");
        String title = str(event, "title");
        String message = formatEmbeddedTimestamps(str(event, "message"));
        if (title.isBlank()) title = eventName.replace('_', ' ');
        if (title.isBlank()) title = "Notification";
        return new Object[]{eventName.isBlank() ? "EVENT" : eventName, title, message, Ui.formatLocalTime(str(event, "createdAt"))};
    }

    void addNotification(JsonObject event) {
        if ("DEBUG_NOTIFICATION".equals(str(event, "event")) && !notificationsLoaded) {
            transientNotifications.add(0, event);
            return;
        }
        if (!notificationsLoaded) return;
        if (notificationOffset != 0) return;
        var row = formatNotification(event);
        var model = (javax.swing.table.DefaultTableModel) eventTable.getModel();
        for (int i = 0; i < model.getRowCount(); i++) {
            if (java.util.Objects.equals(model.getValueAt(i, 0), row[0])
                && java.util.Objects.equals(model.getValueAt(i, 1), row[1])
                && java.util.Objects.equals(model.getValueAt(i, 2), row[2])
                && java.util.Objects.equals(model.getValueAt(i, 3), row[3])) return;
        }
        model.insertRow(0, row);
    }

    private void readNotification() {
        int row = eventTable.getSelectedRow();
        if (row < 0) return;
        var body = new JTextArea(eventTable.getValueAt(row, 2).toString(), 5, 42);
        body.setEditable(false);
        body.setLineWrap(true);
        body.setWrapStyleWord(true);
        var meta = Ui.form(
            "Event", new JLabel(eventTable.getValueAt(row, 0).toString()),
            "Title", new JLabel(eventTable.getValueAt(row, 1).toString()),
            "Time", new JLabel(eventTable.getValueAt(row, 3).toString()));
        Ui.show(window.frame, eventTable.getValueAt(row, 1).toString(),
            Ui.stack(meta, Box.createVerticalStrut(8), new JScrollPane(body)));
    }

    private void showBooking() {
        var row = reservations.selection();
        if (row == null) return;
        window.submit(() -> window.call("GET_BOOKING", obj("bookingId", str(row, "bookingId"))),
            this::bookingDetails);
    }

    private void bookingDetails(JsonObject response) {
        var booking = child(response, "booking");
        var contact = child(booking, "contact");
        var ticketSummaries = rows(response, "tickets");
        String[] flights = {"Flight", "Airline", "Route", "Departure", "Arrival", "Class", "Fare", "Status"};
        String[] passengers = {"Ticket", "Passenger", "Fare", "Status", "Issued"};
        var flightTable = Ui.table(flights);
        var people = Ui.table(passengers);
        Ui.model(flightTable, flights, rows(booking, "flights").stream().map(row -> new Object[]{
            str(row, "flightNumber"), FlightDetails.airlineName(str(row, "airline")), route(row),
            Ui.formatFlightTime(str(row, "departTime")), Ui.formatFlightTime(str(row, "arriveTime")),
            str(row, "classType"), vnd(num(row, "unitPrice")), str(row, "status")}).toList());
        flightTable.getColumnModel().getColumn(5).setCellRenderer(Ui.classRenderer());
        flightTable.getColumnModel().getColumn(7).setCellRenderer(Ui.statusRenderer());
        int[] flightWidths = {75, 110, 95, 130, 130, 85, 110, 95};
        for (int i = 0; i < flightWidths.length; i++) flightTable.getColumnModel().getColumn(i).setPreferredWidth(flightWidths[i]);
        flightTable.getColumnModel().getColumn(6).setCellRenderer(Ui.rightRenderer());
        Ui.model(people, passengers, ticketSummaries.stream().map(row -> new Object[]{
            str(row, "ticketNumber"),
            str(row, "passengerName"),
            vnd(num(row, "total")),
            str(row, "status"),
            Ui.formatLocalTime(str(row, "issuedAt"))}).toList());
        int[] peopleWidths = {105, 220, 140, 115, 160};
        for (int i = 0; i < peopleWidths.length; i++) people.getColumnModel().getColumn(i).setPreferredWidth(peopleWidths[i]);
        people.getColumnModel().getColumn(2).setCellRenderer(Ui.rightRenderer());
        people.getColumnModel().getColumn(3).setCellRenderer(Ui.statusRenderer());
        people.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) {
                    int row = people.rowAtPoint(event.getPoint());
                    if (row >= 0 && row < ticketSummaries.size()) {
                        openTicketView(ticketSummaries.get(people.convertRowIndexToModel(row)), false);
                    }
                }
            }
        });
        var statusWrap = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        statusWrap.setOpaque(false);
        statusWrap.add(Ui.statusBadge(str(booking, "status")));
        var headerWrap = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        headerWrap.setOpaque(false);
        headerWrap.add(Ui.form(
            "Status", statusWrap,
            "Total", new JLabel(vnd(num(booking, "total"))),
            "Email", new JLabel(str(contact, "email")),
            "Created", new JLabel(Ui.formatLocalTime(str(booking, "createdAt")))));
        var hint = new JLabel("Double-click a ticket row to view full ticket details");
        hint.setFont(Ui.FONT.deriveFont(Font.ITALIC, 12f));
        hint.setForeground(new Color(90, 106, 125));
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        var content = Ui.stack(headerWrap, Box.createVerticalStrut(6),
            sizedScroll(flightTable, 840, 130), Box.createVerticalStrut(8), hint,
            Box.createVerticalStrut(4), sizedScroll(people, 840, 120));
        Ui.show(window.frame, "Booking " + str(booking, "bookingId"), content);
    }

    private void withTicket(java.util.function.Consumer<JsonObject> action) {
        var ticket = documents.selection();
        if (ticket != null) action.accept(ticket);
    }

    private void showTicket(JsonObject ticket) {
        openTicketView(ticket, false);
    }

    private static JScrollPane sizedScroll(JTable table, int width, int height) {
        var pane = new JScrollPane(table);
        pane.setPreferredSize(new Dimension(width, height));
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        return pane;
    }

    private void cancel(JsonObject ticket) {
        var id = str(ticket, "ticketNumber");
        var prompt = Ui.stack(
            Ui.form("Ticket", new JLabel(id),
                "Passenger", new JLabel(str(ticket, "passengerName")),
                "Fare", new JLabel(vnd(num(ticket, "total")))),
            Box.createVerticalStrut(6),
            new JLabel("Open coupons on this ticket will be cancelled and refunded to your wallet."));
        if (!Ui.confirm(window.frame, "Cancel ticket", prompt, "Cancel ticket")) return;
        window.submit(() -> window.call("CANCEL_TICKET", obj("ticketNumber", id,
            "idempotencyKey", UUID.randomUUID().toString())), reply -> {
            String refundText = "0 VND";
            if (reply.has("transaction") && reply.get("transaction").isJsonObject()) {
                var tx = child(reply, "transaction");
                refundText = vnd(num(tx, "amount")) + " (" + str(tx, "status") + ")";
            }
            long newBalance = num(reply, "balance");
            window.updateBalance(newBalance);
            Ui.show(window.frame, "Ticket " + id, Ui.form(
                "Status", new JLabel(str(reply, "status")),
                "Refund", new JLabel(refundText),
                "Wallet balance", new JLabel(vnd(newBalance))));
            documents.load();
        });
    }

    private void change(JsonObject ticket) {
        if (!"OPEN".equals(str(ticket, "status"))) {
            window.status("Ticket cannot be changed");
            return;
        }
        String id = str(ticket, "ticketNumber");
        window.submit(() -> window.call("GET_TICKET", obj("ticketNumber", id)), reply -> {
            var fresh = child(reply, "ticket");
            if (!"OPEN".equals(str(fresh, "status"))) {
                window.status("Ticket cannot be changed");
                return;
            }
            window.changeTicket(fresh);
        });
    }

    private void print(JsonObject ticket) {
        openTicketView(ticket, true);
    }

    private void openTicketView(JsonObject ticket, boolean printing) {
        String ticketNumber = str(ticket, "ticketNumber");
        window.submit(
            () -> window.call("GET_TICKET", obj("ticketNumber", ticketNumber)),
            response -> showTicketDialog(child(response, "ticket"), printing));
    }

    private void showTicketDialog(JsonObject ticket, boolean printing) {
        var receipt = new TicketReceiptPanel(ticket);
        String prefix = printing ? "Print ticket · " : "Ticket · ";
        var dialog = new JDialog(window.frame, prefix + str(ticket, "ticketNumber"),
            Dialog.ModalityType.APPLICATION_MODAL);
        var printButton = Ui.primaryButton("Print", () -> {});
        printButton.addActionListener(event -> {
            var job = java.awt.print.PrinterJob.getPrinterJob();
            job.setJobName("Ticket " + str(ticket, "ticketNumber"));
            job.setPrintable(receipt);
            if (!job.printDialog()) return;
            printButton.setEnabled(false);
            printButton.setText("Printing…");
            dialog.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
            Connection.daemon(() -> {
                try {
                    job.print();
                    SwingUtilities.invokeLater(() -> {
                        if (dialog.isDisplayable()) dialog.dispose();
                    });
                } catch (PrinterException | HeadlessException error) {
                    SwingUtilities.invokeLater(() -> {
                        if (!dialog.isDisplayable()) return;
                        dialog.setCursor(Cursor.getDefaultCursor());
                        printButton.setText("Print");
                        printButton.setEnabled(true);
                        Ui.error(dialog, "Printer unavailable");
                    });
                }
            }, "flight-print").start();
        });
        printButton.setToolTipText("Send this e-ticket receipt to a printer or PDF writer");
        var closeButton = Ui.navButton("Close", dialog::dispose);
        var backdrop = new JPanel(new GridBagLayout());
        backdrop.setBackground(new Color(226, 232, 240));
        backdrop.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        backdrop.add(receipt);
        var scroll = new JScrollPane(backdrop);
        scroll.setPreferredSize(new Dimension(700, 675));
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setContentPane(Ui.page(null, scroll, Ui.row(printButton, closeButton)));
        Ui.escapeToClose(dialog, closeButton);
        dialog.getRootPane().setDefaultButton(printing ? printButton : closeButton);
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

        TicketReceiptPanel(JsonObject ticket) {
            setLayout(new GridBagLayout());
            setBackground(Color.WHITE);
            setBorder(BorderFactory.createLineBorder(LINE, 1));
            int row = 0;

            // Header banner styled by ticket seat-class tier
            var coupons = rows(ticket, "coupons");
            String statusText = str(ticket, "status");
            String tier = ticketTier(coupons);
            var header = new JPanel(new BorderLayout(12, 0));
            header.setBackground(tier.equals("MIXED") ? NAVY : Ui.classAccent(tier));
            header.setBorder(BorderFactory.createEmptyBorder(12, 24, 12, 24));
            var title = new JLabel("FLIGHT TICKET");
            title.setFont(new Font("Segoe UI", Font.BOLD, 19));
            title.setForeground(Color.WHITE);
            var tierLabel = new JLabel(tier.equals("MIXED") ? "MIXED CABIN" : tier + " CLASS");
            tierLabel.setFont(new Font("Segoe UI", Font.BOLD, 12));
            tierLabel.setOpaque(true);
            tierLabel.setBackground(tier.equals("MIXED") ? new Color(226, 232, 240) : Ui.classBackground(tier));
            tierLabel.setForeground(tier.equals("MIXED") ? NAVY : Ui.classForeground(tier));
            tierLabel.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
            header.add(title, BorderLayout.WEST);
            header.add(tierLabel, BorderLayout.EAST);
            addRow(header, row++);

            // Ticket & booking metadata
            var meta = new JPanel(new GridLayout(2, 2, 16, 6));
            meta.setBackground(SOFT);
            meta.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, LINE),
                BorderFactory.createEmptyBorder(10, 24, 10, 24)));
            meta.add(metaItem("TICKET NUMBER", str(ticket, "ticketNumber"), true));
            meta.add(metaItem("BOOKING REFERENCE", str(ticket, "bookingId"), true));
            meta.add(metaItem("ISSUED", Ui.formatLocalTime(str(ticket, "issuedAt")), false));
            meta.add(metaStatus("STATUS", statusText));
            addRow(meta, row++);

            // Passenger section
            var passenger = child(ticket, "passenger");
            var contact = ticket.has("contact") && ticket.get("contact").isJsonObject()
                ? child(ticket, "contact") : obj();
            var paxGrid = new JPanel(new GridLayout(2, 2, 16, 8));
            paxGrid.setOpaque(false);
            paxGrid.add(metaItem("NAME", str(passenger, "fullName").toUpperCase(java.util.Locale.ROOT), true));
            paxGrid.add(metaItem("ID / PASSPORT", str(passenger, "idNumber"), false));
            paxGrid.add(metaItem("BIRTH DATE", str(passenger, "birthDate"), false));
            String contactText = str(contact, "email");
            paxGrid.add(metaItem("EMAIL", contactText.isBlank() ? "—" : contactText, false));
            addRow(section("PASSENGER", paxGrid), row++);

            // Coupon section (self-contained from GET_TICKET)
            var couponList = new JPanel(new GridBagLayout());
            couponList.setOpaque(false);
            boolean roundTrip = coupons.size() == 2
                && str(child(coupons.get(0), "flight"), "origin").equals(str(child(coupons.get(1), "flight"), "destination"));
            for (int i = 0; i < coupons.size(); i++) {
                var coupon = coupons.get(i);
                var flight = child(coupon, "flight");
                int seq = (int) num(coupon, "sequence");
                String direction = roundTrip ? (i == 0 ? "Outbound" : "Return") : "";
                var cc = new GridBagConstraints();
                cc.gridx = 0;
                cc.gridy = i;
                cc.weightx = 1.0;
                cc.fill = GridBagConstraints.HORIZONTAL;
                cc.insets = new Insets(i == 0 ? 0 : 6, 0, 0, 0);
                couponList.add(couponCard(seq, direction, coupon, flight), cc);
            }
            addRow(section("COUPONS", couponList), row++);

            // Summary section
            var summary = new JPanel(new BorderLayout());
            summary.setBackground(SOFT);
            summary.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, LINE),
                BorderFactory.createEmptyBorder(10, 24, 10, 24)));
            summary.add(metaItem("TICKET TOTAL", vnd(num(ticket, "total")), true), BorderLayout.WEST);
            summary.add(metaItem("COUPONS", Integer.toString(coupons.size()), true), BorderLayout.EAST);
            addRow(summary, row);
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
            var panel = new JPanel(new BorderLayout(0, 6));
            panel.setBackground(Color.WHITE);
            panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, LINE),
                BorderFactory.createEmptyBorder(10, 24, 12, 24)));
            var label = new JLabel(heading);
            label.setFont(new Font("Segoe UI", Font.BOLD, 11));
            label.setForeground(ACCENT);
            panel.add(label, BorderLayout.NORTH);
            panel.add(body, BorderLayout.CENTER);
            return panel;
        }

        private static JPanel metaItem(String label, String value, boolean emphasized) {
            return metaItem(label, value, emphasized, SwingConstants.LEFT);
        }

        private static JPanel metaItem(String label, String value, boolean emphasized, int alignment) {
            var panel = new JPanel(new BorderLayout(0, 2));
            panel.setOpaque(false);
            var key = new JLabel(label, alignment);
            key.setFont(new Font("Segoe UI", Font.BOLD, 10));
            key.setForeground(MUTED);
            var val = new JLabel(value.isBlank() ? "—" : value, alignment);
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
            wrap.add(Ui.statusBadge(status));
            panel.add(key, BorderLayout.NORTH);
            panel.add(wrap, BorderLayout.CENTER);
            return panel;
        }

        private static JPanel couponCard(int seq, String direction, JsonObject coupon, JsonObject flight) {
            String cabinType = str(flight, "classType");
            Color tierAccent = Ui.classAccent(cabinType);
            var card = new JPanel(new GridBagLayout());
            card.setBackground(Color.WHITE);
            card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(LINE, 1),
                    BorderFactory.createMatteBorder(0, 4, 0, 0, tierAccent)),
                BorderFactory.createEmptyBorder(9, 14, 9, 16)));

            // Top line: sequence (+ direction) + flight + airline | class badge + status badge
            var top = new JPanel(new BorderLayout(8, 0));
            top.setOpaque(false);
            String code = str(flight, "flightNumber");
            String airline = str(flight, "airline");
            String carrier = FlightDetails.airlineName(airline);
            String prefix = direction.isEmpty() ? "Coupon " + seq : "Coupon " + seq + " (" + direction + ")";
            var flightLabel = new JLabel(prefix + "  ·  " + code + "  ·  " + carrier);
            flightLabel.setFont(new Font("Segoe UI", Font.BOLD, 12));
            flightLabel.setForeground(NAVY);
            var right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
            right.setOpaque(false);
            right.add(Ui.classBadge(cabinType));
            right.add(Ui.statusBadge(str(coupon, "status")));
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
            from.setFont(new Font("Segoe UI", Font.BOLD, 22));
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
                    g2.setColor(tierAccent);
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
            to.setFont(new Font("Segoe UI", Font.BOLD, 22));
            to.setForeground(NAVY);
            gc.gridx = 2; gc.weightx = 0; gc.fill = GridBagConstraints.NONE;
            routeRow.add(to, gc);
            addCardRow(card, routeRow, 1, 6);

            // Times + coupon fare row
            var times = new JPanel(new GridLayout(1, 3, 12, 0));
            times.setOpaque(false);
            times.add(metaItem("DEPARTS", flight.has("departTime") ? Ui.formatFlightTime(str(flight, "departTime")) : "—", false));
            times.add(metaItem("ARRIVES", flight.has("arriveTime") ? Ui.formatFlightTime(str(flight, "arriveTime")) : "—", false));
            times.add(metaItem("FARE", vnd(num(coupon, "unitPrice")), true, SwingConstants.RIGHT));
            addCardRow(card, times, 2, 6);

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
            if (!isDisplayable() || getWidth() <= 0 || getHeight() <= 0) {
                setSize(getPreferredSize());
                addNotify();
                validate();
                layoutTree(this);
            }
            var g2 = (Graphics2D) graphics.create();
            double scaleX = pageFormat.getImageableWidth() / getWidth();
            double scaleY = pageFormat.getImageableHeight() / getHeight();
            double scale = Math.min(1.0, Math.min(scaleX, scaleY));
            g2.translate(pageFormat.getImageableX(), pageFormat.getImageableY());
            g2.scale(scale, scale);
            var manager = RepaintManager.currentManager(this);
            boolean wasBuffered = manager.isDoubleBufferingEnabled();
            manager.setDoubleBufferingEnabled(false);
            try {
                printAll(g2);
            } finally {
                manager.setDoubleBufferingEnabled(wasBuffered);
                g2.dispose();
            }
            return java.awt.print.Printable.PAGE_EXISTS;
        }

        private static void layoutTree(Container container) {
            container.doLayout();
            for (var child : container.getComponents()) {
                if (child instanceof Container sub) layoutTree(sub);
            }
        }
    }

    private static String ticketList(JsonObject row) {
        if (row.has("ticketNumbers") && row.get("ticketNumbers").isJsonArray()) {
            var list = new java.util.ArrayList<String>();
            for (var el : row.getAsJsonArray("ticketNumbers")) {
                if (el.isJsonPrimitive()) list.add(el.getAsString());
            }
            if (!list.isEmpty()) return String.join(", ", list);
        }
        String single = str(row, "ticketNumber");
        return single.isEmpty() ? "—" : single;
    }

    private static String ticketTier(List<JsonObject> coupons) {
        var classes = new java.util.LinkedHashSet<String>();
        for (var coupon : coupons) {
            String cabin = str(child(coupon, "flight"), "classType");
            if (!cabin.isBlank()) classes.add(cabin);
        }
        if (classes.size() == 1) return classes.iterator().next();
        return classes.isEmpty() ? "ECONOMY" : "MIXED";
    }

    private final class Page {
        private static final int LIMIT = 12;
        final String command;
        final String key;
        final String[] columns;
        final Function<JsonObject, Object[]> mapper;
        final int classColumn;
        final int[] statusColumns;
        int[] columnWidths;
        int[] rightColumns = new int[0];
        int[] centerColumns = new int[0];
        Runnable onUpdate = () -> {};
        final JTable table;
        final ArrayDeque<Integer> history = new ArrayDeque<>();
        final JButton previous = Ui.navButton("Previous", this::previous);
        final JButton next = Ui.navButton("Next", this::next);
        List<JsonObject> records = List.of();
        int offset;

        Page(String command, String key, String[] columns, Function<JsonObject, Object[]> mapper,
             int classColumn, int... statusColumns) {
            this.command = command;
            this.key = key;
            this.columns = columns;
            this.mapper = mapper;
            this.classColumn = classColumn;
            this.statusColumns = statusColumns;
            table = Ui.table(columns);
            applyRenderers();
            updateButtons();
        }

        Page widths(int... widths) {
            this.columnWidths = widths;
            applyRenderers();
            return this;
        }

        Page alignRight(int... cols) {
            this.rightColumns = cols;
            applyRenderers();
            return this;
        }

        Page alignCenter(int... cols) {
            this.centerColumns = cols;
            applyRenderers();
            return this;
        }

        Page onUpdate(Runnable callback) {
            this.onUpdate = callback == null ? () -> {} : callback;
            return this;
        }

        private void applyRenderers() {
            if (columnWidths != null) {
                for (int i = 0; i < columnWidths.length && i < table.getColumnModel().getColumnCount(); i++) {
                    table.getColumnModel().getColumn(i).setPreferredWidth(columnWidths[i]);
                }
            }
            for (int col : rightColumns) {
                if (col >= 0 && col < table.getColumnModel().getColumnCount()) {
                    table.getColumnModel().getColumn(col).setCellRenderer(Ui.rightRenderer());
                }
            }
            for (int col : centerColumns) {
                if (col >= 0 && col < table.getColumnModel().getColumnCount()) {
                    table.getColumnModel().getColumn(col).setCellRenderer(Ui.centerRenderer());
                }
            }
            if (classColumn >= 0 && classColumn < table.getColumnModel().getColumnCount()) {
                table.getColumnModel().getColumn(classColumn).setCellRenderer(Ui.classRenderer());
            }
            for (int col : statusColumns) {
                if (col >= 0 && col < table.getColumnModel().getColumnCount()) {
                    table.getColumnModel().getColumn(col).setCellRenderer(Ui.statusRenderer());
                }
            }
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
            applyRenderers();
            updateButtons();
            onUpdate.run();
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
                applyRenderers();
                if (response.has("balance")) {
                    long bal = num(response, "balance");
                    balance.setText("Balance: " + vnd(bal));
                    window.updateBalance(bal);
                }
                updateButtons();
                onUpdate.run();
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
