package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.Map;

import static flight.client.Jsons.*;

final class FlightDetails {
    private static volatile Map<String, String> airlines = Map.of();

    private FlightDetails() {}

    static void setAirlines(Map<String, String> names) {
        airlines = Map.copyOf(names);
    }

    static String airlineName(String code) {
        String name = airlines.get(code);
        return name == null || name.isBlank() ? code : name;
    }

    static void showSearch(Component parent, JsonObject flight, JsonObject selectedOffer,
                           int passengerCount, Runnable onSelect) {
        var owner = SwingUtilities.getWindowAncestor(parent);
        var dialog = new JDialog(owner, "Flight " + str(flight, "flightNumber"), Dialog.ModalityType.APPLICATION_MODAL);

        var body = Ui.stack();
        body.setBorder(new EmptyBorder(12, 16, 12, 16));
        body.add(summaryForm(flight, selectedOffer));

        // Journey legs table
        var legs = rows(flight, "legs");
        if (!legs.isEmpty()) {
            body.add(Box.createVerticalStrut(10));
            body.add(sectionLabel("Journey legs"));
            body.add(legsScroll(legs));
        }

        // All cabin classes & fares
        var classes = rows(flight, "classes");
        if (!classes.isEmpty()) {
            body.add(Box.createVerticalStrut(10));
            body.add(sectionLabel("Cabin classes"));
            body.add(classesScroll(classes, selectedOffer == null ? "" : str(selectedOffer, "classType"), passengerCount));
        }

        var footer = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 8));
        footer.setOpaque(false);
        var closeButton = Ui.navButton("Close", dialog::dispose);
        footer.add(closeButton);
        if (onSelect != null) {
            var selectButton = Ui.primaryButton("Select", () -> {
                dialog.dispose();
                onSelect.run();
            });
            boolean enough = selectedOffer == null || num(selectedOffer, "seatCount") >= passengerCount;
            selectButton.setEnabled(enough);
            if (!enough) selectButton.setToolTipText("Not enough seats for " + passengerCount + " passenger(s)");
            footer.add(selectButton);
            dialog.getRootPane().setDefaultButton(selectButton);
        } else {
            dialog.getRootPane().setDefaultButton(closeButton);
        }

        var scroll = new JScrollPane(body);
        scroll.setBorder(null);
        var root = new JPanel(new BorderLayout());
        root.setBackground(Ui.PAPER);
        root.add(scroll, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        Ui.escapeToClose(dialog, closeButton);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setMinimumSize(new Dimension(620, 420));
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    static void show(Component parent, JsonObject flight) {
        var owner = SwingUtilities.getWindowAncestor(parent);
        var dialog = new JDialog(owner, str(flight, "flightNumber") + " · " + route(flight), Dialog.ModalityType.APPLICATION_MODAL);

        var body = Ui.stack();
        body.setBorder(new EmptyBorder(12, 16, 12, 16));
        body.add(summaryForm(flight, null));

        var legs = rows(flight, "legs");
        if (!legs.isEmpty()) {
            body.add(Box.createVerticalStrut(10));
            body.add(sectionLabel("Journey legs"));
            body.add(legsScroll(legs));
        }

        var classes = rows(flight, "classes");
        if (!classes.isEmpty()) {
            body.add(Box.createVerticalStrut(10));
            body.add(sectionLabel("Live availability"));
            body.add(classesScroll(classes, "", 0));
        }

        if (flight.has("segmentFares") && flight.get("segmentFares").isJsonArray()) {
            var segFares = rows(flight, "segmentFares");
            if (!segFares.isEmpty()) {
                body.add(Box.createVerticalStrut(10));
                body.add(sectionLabel("Segment fares"));
                String[] cols = {"Origin", "Destination", "Class", "Capacity", "Fare"};
                var table = Ui.table(cols);
                Ui.model(table, cols, segFares.stream().map(row -> new Object[]{
                    str(row, "origin"), str(row, "destination"), str(row, "classType"),
                    num(row, "seatCount"), vnd(num(row, "price"))}).toList());
                int[] segWidths = {75, 95, 110, 80, 155};
                for (int i = 0; i < segWidths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(segWidths[i]);
                table.getColumnModel().getColumn(0).setCellRenderer(Ui.centerRenderer());
                table.getColumnModel().getColumn(1).setCellRenderer(Ui.centerRenderer());
                table.getColumnModel().getColumn(2).setCellRenderer(Ui.classRenderer());
                table.getColumnModel().getColumn(3).setCellRenderer(Ui.rightRenderer());
                table.getColumnModel().getColumn(4).setCellRenderer(Ui.rightRenderer());
                var pane = new JScrollPane(table);
                pane.setPreferredSize(new Dimension(560, Math.min(140, 34 + segFares.size() * 30)));
                pane.setAlignmentX(Component.LEFT_ALIGNMENT);
                body.add(pane);
            }
        }

        var footer = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 8));
        footer.setOpaque(false);
        var closeButton = Ui.navButton("Close", dialog::dispose);
        footer.add(closeButton);
        dialog.getRootPane().setDefaultButton(closeButton);

        var scroll = new JScrollPane(body);
        scroll.setBorder(null);
        var root = new JPanel(new BorderLayout());
        root.setBackground(Ui.PAPER);
        root.add(scroll, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);

        dialog.setContentPane(root);
        Ui.escapeToClose(dialog, closeButton);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        dialog.setMinimumSize(new Dimension(640, 460));
        dialog.pack();
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

    private static JLabel sectionLabel(String text) {
        var label = new JLabel(text);
        label.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        label.setForeground(Ui.INK);
        label.setBorder(new EmptyBorder(0, 0, 4, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static JScrollPane legsScroll(java.util.List<JsonObject> legs) {
        String[] cols = {"Leg", "Origin", "Destination", "Departure", "Arrival"};
        var table = Ui.table(cols);
        Ui.model(table, cols, legs.stream().map(leg -> new Object[]{
            num(leg, "position"), str(leg, "origin"), str(leg, "destination"),
            Ui.formatFlightTime(str(leg, "departTime")), Ui.formatFlightTime(str(leg, "arriveTime"))}).toList());
        int[] widths = {48, 72, 92, 155, 155};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        table.getColumnModel().getColumn(0).setCellRenderer(Ui.centerRenderer());
        table.getColumnModel().getColumn(1).setCellRenderer(Ui.centerRenderer());
        table.getColumnModel().getColumn(2).setCellRenderer(Ui.centerRenderer());
        table.getColumnModel().getColumn(3).setCellRenderer(Ui.centerRenderer());
        table.getColumnModel().getColumn(4).setCellRenderer(Ui.centerRenderer());
        var pane = new JScrollPane(table);
        pane.setPreferredSize(new Dimension(560, Math.min(130, 34 + legs.size() * 30)));
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        return pane;
    }

    private static JScrollPane classesScroll(java.util.List<JsonObject> classes, String highlightCabin, int minSeats) {
        String[] cols = {"Class", "Seats", "Fare"};
        var table = Ui.table(cols);
        Ui.model(table, cols, classes.stream().map(row -> new Object[]{
            str(row, "classType"), num(row, "seatCount"), vnd(num(row, "price"))}).toList());
        int[] widths = {140, 90, 180};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        table.getColumnModel().getColumn(0).setCellRenderer(Ui.classRenderer());
        table.getColumnModel().getColumn(1).setCellRenderer(new javax.swing.table.DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object value, boolean isSelected,
                                                                     boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(t, value, isSelected, hasFocus, row, column);
                setHorizontalAlignment(SwingConstants.RIGHT);
                setBorder(new EmptyBorder(0, 8, 0, 8));
                long count = value instanceof Number n ? n.longValue() : 0;
                if (!isSelected && minSeats > 0 && count < minSeats) {
                    setForeground(new Color(185, 28, 28));
                    setFont(Ui.FONT.deriveFont(Font.BOLD));
                } else {
                    setForeground(isSelected ? t.getSelectionForeground() : Ui.INK);
                    setFont(Ui.FONT);
                }
                return this;
            }
        });
        table.getColumnModel().getColumn(2).setCellRenderer(Ui.rightRenderer());
        if (!highlightCabin.isBlank()) {
            for (int i = 0; i < classes.size(); i++) {
                if (highlightCabin.equals(str(classes.get(i), "classType"))) {
                    table.setRowSelectionInterval(i, i);
                    break;
                }
            }
        }
        var pane = new JScrollPane(table);
        pane.setPreferredSize(new Dimension(560, Math.min(125, 34 + classes.size() * 30)));
        pane.setAlignmentX(Component.LEFT_ALIGNMENT);
        return pane;
    }

    private static JPanel summaryForm(JsonObject flight, JsonObject selectedOffer) {
        var fields = new java.util.ArrayList<Object>();
        fields.add("Airline");
        fields.add(new JLabel(airlineName(str(flight, "airline"))));
        fields.add("Flight");
        fields.add(new JLabel(str(flight, "flightNumber")));
        fields.add("Operating date");
        fields.add(new JLabel(str(flight, "operatingDate")));
        fields.add("Route");
        fields.add(new JLabel(route(flight)));
        fields.add("Departure");
        fields.add(new JLabel(Ui.formatFlightTime(str(flight, "departTime"))));
        fields.add("Arrival");
        fields.add(new JLabel(Ui.formatFlightTime(str(flight, "arriveTime"))));
        var statusWrap = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        statusWrap.setOpaque(false);
        statusWrap.add(Ui.statusBadge(str(flight, "status")));
        fields.add("Status");
        fields.add(statusWrap);
        if (selectedOffer != null) {
            var cabin = str(selectedOffer, "classType");
            var info = new JLabel(vnd(num(selectedOffer, "price")) + "  (" + num(selectedOffer, "seatCount") + " seats)");
            info.setFont(Ui.FONT.deriveFont(Font.BOLD));
            var row = new JPanel(new FlowLayout(FlowLayout.LEADING, 8, 0));
            row.setOpaque(false);
            row.add(Ui.classBadge(cabin));
            row.add(info);
            fields.add("Selected class");
            fields.add(row);
        }
        var form = Ui.form(fields.toArray());
        form.setOpaque(true);
        form.setBackground(Color.WHITE);
        form.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(214, 222, 233)),
            new EmptyBorder(8, 12, 8, 12)));
        form.setAlignmentX(Component.LEFT_ALIGNMENT);
        return form;
    }
}
