package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static flight.client.Jsons.*;

final class FlightDetails {
    private static volatile Map<String, String> airlines = Map.of();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DATE_WITH_OFFSET = DateTimeFormatter.ofPattern("dd/MM/uuuu XXX");
    private static final DateTimeFormatter FLIGHT_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm XXX");
    private static final Color CARD_BORDER = new Color(214, 222, 233);
    private static final Color MUTED = new Color(82, 99, 122);

    private FlightDetails() {}

    static void setAirlines(Map<String, String> names) {
        airlines = Map.copyOf(names);
    }

    static String airlineName(String code) {
        String name = airlines.get(code);
        return name == null || name.isBlank() ? code : name;
    }

    static void showSearch(Component parent, JsonObject flight, String origin, String destination,
                           String selectedCabin, int passengerCount, Consumer<JsonObject> onSelectCabin) {
        var owner = SwingUtilities.getWindowAncestor(parent);
        var dialog = new JDialog(owner, "Flight " + str(flight, "flightNumber"), Dialog.ModalityType.APPLICATION_MODAL);

        var body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setBackground(Ui.PAPER);
        body.setBorder(new EmptyBorder(14, 16, 14, 16));

        body.add(routeCard(flight, origin, destination));
        body.add(Box.createVerticalStrut(12));

        var classes = rows(flight, "classes");
        var chosenHolder = new JsonObject[1];
        var selectButton = onSelectCabin == null ? null : Ui.primaryButton("Select flight", () -> {
            if (chosenHolder[0] != null) {
                dialog.dispose();
                onSelectCabin.accept(chosenHolder[0]);
            }
        });
        body.add(cabinCard(classes, selectedCabin, passengerCount, onSelectCabin != null, chosen -> {
            chosenHolder[0] = chosen;
            if (selectButton != null) {
                selectButton.setEnabled(chosen != null && num(chosen, "seatCount") >= passengerCount);
            }
        }));
        body.add(Box.createVerticalStrut(12));

        var footer = new JPanel(new FlowLayout(FlowLayout.TRAILING, 10, 10));
        footer.setBackground(Color.WHITE);
        footer.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, CARD_BORDER));
        var closeButton = Ui.navButton("Close", dialog::dispose);
        if (selectButton != null) {
            footer.add(closeButton);
            footer.add(selectButton);
            dialog.getRootPane().setDefaultButton(selectButton);
        } else {
            footer.add(closeButton);
            dialog.getRootPane().setDefaultButton(closeButton);
        }

        var scroll = new JScrollPane(body);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);

        var root = new JPanel(new BorderLayout());
        root.add(headerBanner(flight), BorderLayout.NORTH);
        root.add(scroll, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setMinimumSize(new Dimension(620, 440));
        dialog.setPreferredSize(new Dimension(660, Math.min(640, 260 + body.getPreferredSize().height)));
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    static void show(Component parent, JsonObject flight) {
        var summary = Ui.form(
            "Flight ID", new JLabel(str(flight, "flightId")),
            "Flight number", new JLabel(str(flight, "flightNumber")),
            "Airline", new JLabel(str(flight, "airline")),
            "Operating date", new JLabel(str(flight, "operatingDate")),
            "Status", new JLabel(str(flight, "status")),
            "Route", new JLabel(route(flight)),
            "Departure", new JLabel(str(flight, "departTime")),
            "Arrival", new JLabel(str(flight, "arriveTime")));

        String[] legCols = {"Position", "Origin", "Destination", "Departure", "Arrival"};
        var legTable = Ui.table(legCols);
        Ui.model(legTable, legCols, rows(flight, "legs").stream().map(leg -> new Object[]{
            num(leg, "position"), str(leg, "origin"), str(leg, "destination"),
            str(leg, "departTime"), str(leg, "arriveTime")}).toList());

        String[] classCols = {"Class", "Available seats", "Price VND"};
        var classTable = Ui.table(classCols);
        Ui.model(classTable, classCols, rows(flight, "classes").stream().map(row -> new Object[]{
            str(row, "classType"), num(row, "seatCount"), vnd(num(row, "price"))}).toList());

        var sections = new JPanel(new GridBagLayout());
        sections.setBackground(Ui.PAPER);
        sections.setBorder(new EmptyBorder(12, 14, 12, 14));
        int r = 0;
        addDetailRow(sections, summary, r++, 0, 10);
        addDetailRow(sections, sectionHeading("Legs"), r++, 0, 4);
        addDetailRow(sections, Ui.tableScroll(legTable, 120), r++, 0, 12);
        addDetailRow(sections, sectionHeading("Classes"), r++, 0, 4);
        addDetailRow(sections, Ui.tableScroll(classTable, 95), r++, 0, 12);

        var segmentFares = rows(flight, "segmentFares");
        if (!segmentFares.isEmpty()) {
            String[] fareCols = {"Origin", "Destination", "Class", "Seat count", "Price VND"};
            var fareTable = Ui.table(fareCols);
            Ui.model(fareTable, fareCols, segmentFares.stream().map(row -> new Object[]{
                str(row, "origin"), str(row, "destination"), str(row, "classType"),
                num(row, "seatCount"), vnd(num(row, "price"))}).toList());
            addDetailRow(sections, sectionHeading("Segment fares"), r++, 0, 4);
            addDetailRow(sections, Ui.tableScroll(fareTable, 130), r, 0, 0);
        }

        var scroll = new JScrollPane(sections);
        scroll.setBorder(null);
        scroll.setPreferredSize(new Dimension(780, 560));
        Ui.show(parent, "Flight " + str(flight, "flightNumber") + " · " + str(flight, "flightId"), scroll);
    }

    private static JLabel sectionHeading(String text) {
        var label = new JLabel(text);
        label.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        label.setForeground(Ui.INK);
        return label;
    }

    private static void addDetailRow(JPanel parent, JComponent component, int row, int topGap, int bottomGap) {
        var gc = new GridBagConstraints();
        gc.gridx = 0;
        gc.gridy = row;
        gc.weightx = 1.0;
        gc.fill = GridBagConstraints.HORIZONTAL;
        gc.anchor = GridBagConstraints.NORTHWEST;
        gc.insets = new Insets(topGap, 0, bottomGap, 0);
        parent.add(component, gc);
    }

    private static JPanel headerBanner(JsonObject flight) {
        var banner = new JPanel(new BorderLayout(12, 0));
        banner.setBackground(Ui.INK);
        banner.setBorder(new EmptyBorder(16, 20, 16, 20));

        var title = new JLabel(airlineName(str(flight, "airline")) + " · " + str(flight, "flightNumber"));
        title.setFont(Ui.FONT.deriveFont(Font.BOLD, 20f));
        title.setForeground(Color.WHITE);

        var subtitle = new JLabel("Operating date: " + str(flight, "operatingDate") + "  ·  " + route(flight));
        subtitle.setFont(Ui.FONT.deriveFont(13f));
        subtitle.setForeground(new Color(203, 213, 225));

        var left = Ui.stack(title, Box.createVerticalStrut(3), subtitle);
        banner.add(left, BorderLayout.WEST);

        String statusText = str(flight, "status");
        if (!statusText.isBlank()) {
            var badge = new JLabel(statusText, SwingConstants.CENTER);
            badge.setOpaque(true);
            badge.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
            badge.setBorder(new EmptyBorder(5, 12, 5, 12));
            switch (statusText) {
                case "SCHEDULED" -> {
                    badge.setBackground(new Color(220, 252, 231));
                    badge.setForeground(new Color(21, 128, 61));
                }
                case "CANCELLED" -> {
                    badge.setBackground(new Color(254, 226, 226));
                    badge.setForeground(new Color(185, 28, 28));
                }
                case "BOARDING", "DELAYED" -> {
                    badge.setBackground(new Color(254, 243, 199));
                    badge.setForeground(new Color(180, 83, 9));
                }
                default -> {
                    badge.setBackground(new Color(226, 232, 240));
                    badge.setForeground(new Color(51, 65, 85));
                }
            }
            var wrap = new JPanel(new GridBagLayout());
            wrap.setOpaque(false);
            wrap.add(badge);
            banner.add(wrap, BorderLayout.EAST);
        }
        return banner;
    }

    private static JPanel routeCard(JsonObject flight, String originLabel, String destinationLabel) {
        var departure = OffsetDateTime.parse(str(flight, "departTime"));
        var arrival = OffsetDateTime.parse(str(flight, "arriveTime"));
        long minutes = Duration.between(departure, arrival).toMinutes();
        var legs = rows(flight, "legs");
        int stops = Math.max(0, legs.size() - 1);

        var grid = new JPanel(new GridBagLayout());
        grid.setOpaque(false);
        var c = new GridBagConstraints();
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridy = 0;

        // Departure block
        c.gridx = 0;
        c.weightx = 1;
        var depCode = new JLabel(str(flight, "origin"));
        depCode.setFont(Ui.FONT.deriveFont(Font.BOLD, 24f));
        depCode.setForeground(Ui.INK);
        var depTime = new JLabel(CLOCK.format(departure));
        depTime.setFont(Ui.FONT.deriveFont(Font.BOLD, 16f));
        var depDate = new JLabel(DATE_WITH_OFFSET.format(departure));
        depDate.setFont(Ui.FONT.deriveFont(12f));
        depDate.setForeground(MUTED);
        var depName = new JLabel(originLabel);
        depName.setFont(Ui.FONT.deriveFont(12f));
        depName.setForeground(MUTED);
        grid.add(Ui.stack(depCode, depTime, depDate, depName), c);

        // Duration pill center
        c.gridx = 1;
        c.weightx = 0.6;
        c.insets = new Insets(0, 16, 0, 16);
        var center = new JPanel();
        center.setLayout(new BoxLayout(center, BoxLayout.Y_AXIS));
        center.setOpaque(false);
        var durText = new JLabel(minutes / 60 + "h " + minutes % 60 + "m", SwingConstants.CENTER);
        durText.setFont(Ui.FONT.deriveFont(Font.BOLD, 14f));
        durText.setForeground(Ui.INK);
        durText.setAlignmentX(Component.CENTER_ALIGNMENT);
        var stopPill = new JLabel(stops == 0 ? "Nonstop" : stops + (stops == 1 ? " stop" : " stops"), SwingConstants.CENTER);
        stopPill.setOpaque(true);
        stopPill.setBackground(new Color(230, 242, 255));
        stopPill.setForeground(Ui.BLUE);
        stopPill.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
        stopPill.setBorder(new EmptyBorder(3, 10, 3, 10));
        stopPill.setAlignmentX(Component.CENTER_ALIGNMENT);
        var arrow = new JLabel("──────────────▶", SwingConstants.CENTER);
        arrow.setForeground(new Color(148, 163, 184));
        arrow.setAlignmentX(Component.CENTER_ALIGNMENT);
        center.add(durText);
        center.add(Box.createVerticalStrut(2));
        center.add(arrow);
        center.add(Box.createVerticalStrut(4));
        center.add(stopPill);
        grid.add(center, c);

        // Arrival block
        c.gridx = 2;
        c.weightx = 1;
        c.insets = new Insets(0, 0, 0, 0);
        var arrCode = new JLabel(str(flight, "destination"), SwingConstants.RIGHT);
        arrCode.setFont(Ui.FONT.deriveFont(Font.BOLD, 24f));
        arrCode.setForeground(Ui.INK);
        arrCode.setAlignmentX(Component.RIGHT_ALIGNMENT);
        var arrTime = new JLabel(CLOCK.format(arrival), SwingConstants.RIGHT);
        arrTime.setFont(Ui.FONT.deriveFont(Font.BOLD, 16f));
        arrTime.setAlignmentX(Component.RIGHT_ALIGNMENT);
        var arrDate = new JLabel(DATE_WITH_OFFSET.format(arrival), SwingConstants.RIGHT);
        arrDate.setFont(Ui.FONT.deriveFont(12f));
        arrDate.setForeground(MUTED);
        arrDate.setAlignmentX(Component.RIGHT_ALIGNMENT);
        var arrName = new JLabel(destinationLabel, SwingConstants.RIGHT);
        arrName.setFont(Ui.FONT.deriveFont(12f));
        arrName.setForeground(MUTED);
        arrName.setAlignmentX(Component.RIGHT_ALIGNMENT);
        var rightBox = new JPanel();
        rightBox.setLayout(new BoxLayout(rightBox, BoxLayout.Y_AXIS));
        rightBox.setOpaque(false);
        rightBox.add(arrCode);
        rightBox.add(arrTime);
        rightBox.add(arrDate);
        rightBox.add(arrName);
        grid.add(rightBox, c);

        var content = new JPanel(new BorderLayout(0, 10));
        content.setOpaque(false);
        content.add(grid, BorderLayout.CENTER);

        if (legs.size() > 1) {
            String[] legCols = {"Leg", "Origin", "Destination", "Departure", "Arrival"};
            var legTable = Ui.table(legCols);
            Ui.model(legTable, legCols, legs.stream().map(leg -> new Object[]{
                num(leg, "position"),
                str(leg, "origin"),
                str(leg, "destination"),
                FLIGHT_TIME.format(OffsetDateTime.parse(str(leg, "departTime"))),
                FLIGHT_TIME.format(OffsetDateTime.parse(str(leg, "arriveTime")))
            }).toList());
            var legScroll = new JScrollPane(legTable);
            legScroll.setPreferredSize(new Dimension(560, Math.min(130, 34 + legs.size() * 30)));
            content.add(legScroll, BorderLayout.SOUTH);
        }

        return sectionCard("Route & Schedule", content);
    }

    private static JPanel cabinCard(List<JsonObject> classes, String selectedCabin, int passengerCount,
                                    boolean interactive, Consumer<JsonObject> onChanged) {
        var list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setOpaque(false);

        if (classes.isEmpty()) {
            list.add(new JLabel("No seat classes available."));
            onChanged.accept(null);
            return sectionCard("Cabin & Seat Class", list);
        }

        JsonObject initial = null;
        if (!selectedCabin.isBlank()) {
            for (var offer : classes) {
                if (selectedCabin.equals(str(offer, "classType"))) {
                    initial = offer;
                    break;
                }
            }
        }
        if (initial == null) {
            for (var offer : classes) {
                if (num(offer, "seatCount") >= passengerCount) {
                    initial = offer;
                    break;
                }
            }
        }
        if (initial == null) initial = classes.get(0);

        var group = new ButtonGroup();
        for (int i = 0; i < classes.size(); i++) {
            var offer = classes.get(i);
            String cabinName = str(offer, "classType");
            long seats = num(offer, "seatCount");
            long price = num(offer, "price");
            boolean enough = seats >= passengerCount;
            boolean picked = offer == initial;

            var rowPanel = new JPanel(new BorderLayout(12, 0));
            rowPanel.setOpaque(true);
            rowPanel.setBackground(picked ? new Color(230, 242, 255) : Color.WHITE);
            rowPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(picked ? Ui.BLUE : CARD_BORDER, picked ? 2 : 1),
                new EmptyBorder(10, 12, 10, 12)));

            var leftText = new JLabel(cabinName + (enough ? "" : " (insufficient seats)"));
            leftText.setFont(Ui.FONT.deriveFont(Font.BOLD, 14f));
            leftText.setForeground(enough ? Ui.INK : Color.GRAY);

            var right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 14, 0));
            right.setOpaque(false);
            var seatLabel = new JLabel(seats + (seats == 1 ? " seat left" : " seats left"));
            seatLabel.setFont(Ui.FONT.deriveFont(13f));
            seatLabel.setForeground(enough ? MUTED : new Color(185, 28, 28));
            var priceLabel = new JLabel(vnd(price));
            priceLabel.setFont(Ui.FONT.deriveFont(Font.BOLD, 15f));
            priceLabel.setForeground(enough ? Ui.BLUE : Color.GRAY);
            right.add(seatLabel);
            right.add(priceLabel);

            if (interactive) {
                var radio = new JRadioButton(cabinName, picked);
                radio.setFont(Ui.FONT.deriveFont(Font.BOLD, 14f));
                radio.setForeground(enough ? Ui.INK : Color.GRAY);
                radio.setOpaque(false);
                if (!enough) radio.setText(cabinName + " (insufficient seats)");
                group.add(radio);
                radio.addActionListener(event -> {
                    highlightRows(list, rowPanel);
                    onChanged.accept(offer);
                });
                rowPanel.addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                        radio.doClick();
                    }
                });
                rowPanel.add(radio, BorderLayout.WEST);
            } else {
                rowPanel.add(leftText, BorderLayout.WEST);
            }
            rowPanel.add(right, BorderLayout.EAST);
            rowPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
            rowPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, rowPanel.getPreferredSize().height + 6));
            list.add(rowPanel);
            if (i < classes.size() - 1) list.add(Box.createVerticalStrut(8));
        }

        onChanged.accept(initial);
        return sectionCard("Cabin & Seat Class", list);
    }

    private static void highlightRows(JPanel container, JPanel active) {
        for (var comp : container.getComponents()) {
            if (comp instanceof JPanel row) {
                boolean selected = row == active;
                row.setBackground(selected ? new Color(230, 242, 255) : Color.WHITE);
                row.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(selected ? Ui.BLUE : CARD_BORDER, selected ? 2 : 1),
                    new EmptyBorder(10, 12, 10, 12)));
            }
        }
        container.revalidate();
        container.repaint();
    }

    private static JPanel sectionCard(String heading, Component content) {
        var card = new JPanel(new BorderLayout(0, 8));
        card.setBackground(Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(CARD_BORDER),
            new EmptyBorder(12, 14, 12, 14)));
        var label = new JLabel(heading);
        label.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        label.setForeground(MUTED);
        card.add(label, BorderLayout.NORTH);
        card.add(content, BorderLayout.CENTER);
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        return card;
    }
}
