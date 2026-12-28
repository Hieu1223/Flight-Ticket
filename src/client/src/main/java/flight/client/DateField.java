package flight.client;

import javax.swing.*;
import javax.swing.table.TableCellEditor;
import java.awt.*;
import java.awt.event.ActionListener;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;

final class DateField extends JPanel {
    private static final List<DateTimeFormatter> FLEX_FORMATS = List.of(
        DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu-M-d").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("d/M/uuuu").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("dd-MM-uuuu").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("d-M-uuuu").withResolverStyle(ResolverStyle.STRICT),
        DateTimeFormatter.ofPattern("uuuu/M/d").withResolverStyle(ResolverStyle.STRICT)
    );

    private final JTextField input;
    private final JButton calendar;
    private final LocalDate defaultPickerDate;

    DateField(String value, int width) {
        this(value, width, null);
    }

    DateField(String value, int width, LocalDate defaultPickerDate) {
        super(new BorderLayout(4, 0));
        setOpaque(false);
        this.defaultPickerDate = defaultPickerDate;
        input = Ui.text(value, width);
        calendar = Ui.button("Calendar", this::open);
        add(input, BorderLayout.CENTER);
        add(calendar, BorderLayout.EAST);
    }

    static LocalDate parseFlexible(String raw) {
        if (raw == null) return null;
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) return null;
        for (var formatter : FLEX_FORMATS) {
            try {
                return LocalDate.parse(trimmed, formatter);
            } catch (DateTimeException ignored) {
                // Try next accepted format.
            }
        }
        return null;
    }

    String getText() { return input.getText(); }
    void setText(String value) { input.setText(value); }
    @Override public void setToolTipText(String text) { input.setToolTipText(text); }
    void addActionListener(ActionListener action) { input.addActionListener(action); }
    void setEditable(boolean editable) { input.setEditable(editable); calendar.setEnabled(editable); }

    private void open() { picker().show(calendar, 0, calendar.getHeight()); }

    JPopupMenu picker() {
        LocalDate parsed = parseFlexible(getText());
        LocalDate selected = parsed != null ? parsed : (defaultPickerDate != null ? defaultPickerDate : LocalDate.now());
        var popup = new JPopupMenu();
        popup.setLayout(new BorderLayout(0, 6));
        popup.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        var month = new JComboBox<String>();
        for (var value : Month.values()) month.addItem(value.getDisplayName(TextStyle.FULL, Locale.getDefault()));
        month.setSelectedIndex(selected.getMonthValue() - 1);

        int maxYear = Math.max(LocalDate.now().getYear() + 5, selected.getYear());
        int minYear = Math.min(1920, selected.getYear());
        var yearModel = new DefaultComboBoxModel<Integer>();
        for (int y = maxYear; y >= minYear; y--) yearModel.addElement(y);
        var year = new JComboBox<Integer>(yearModel);
        year.setEditable(true);
        year.setSelectedItem(selected.getYear());
        year.setPreferredSize(new Dimension(76, year.getPreferredSize().height));

        var lastValidYear = new int[]{selected.getYear()};
        var grid = new JPanel(new GridLayout(7, 7, 3, 3));

        java.util.function.IntSupplier currentYear = () -> {
            Object raw = year.getSelectedItem();
            if (raw instanceof Integer i && i >= 1 && i <= 9999) {
                lastValidYear[0] = i;
                return i;
            }
            if (raw != null) {
                try {
                    int parsedYear = Integer.parseInt(raw.toString().strip());
                    if (parsedYear >= 1 && parsedYear <= 9999) {
                        lastValidYear[0] = parsedYear;
                        return parsedYear;
                    }
                } catch (NumberFormatException ignored) {}
            }
            return lastValidYear[0];
        };

        Runnable redraw = () -> {
            int y = currentYear.getAsInt();
            var period = YearMonth.of(y, month.getSelectedIndex() + 1);
            var existing = parseFlexible(getText());
            grid.removeAll();
            for (String label : new String[]{"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"}) {
                var header = new JLabel(label, SwingConstants.CENTER);
                header.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
                grid.add(header);
            }
            int start = period.atDay(1).getDayOfWeek().getValue() - 1;
            for (int i = 0; i < 42; i++) {
                int day = i - start + 1;
                if (day < 1 || day > period.lengthOfMonth()) {
                    grid.add(new JLabel());
                } else {
                    var date = period.atDay(day);
                    var pick = Ui.button(Integer.toString(day), () -> {
                        setText(date.toString());
                        popup.setVisible(false);
                    });
                    pick.setFont(Ui.FONT.deriveFont(12f));
                    Ui.compactNimbusButton(pick, new Insets(2, 4, 2, 4));
                    pick.setPreferredSize(new Dimension(34, 28));
                    if (date.equals(existing)) {
                        pick.setForeground(Ui.BLUE);
                        pick.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
                    }
                    grid.add(pick);
                }
            }
            grid.revalidate();
            grid.repaint();
        };

        var previous = Ui.button("<", () -> move(month, year, currentYear, -1));
        var next = Ui.button(">", () -> move(month, year, currentYear, 1));
        Ui.compactNimbusButton(previous, new Insets(2, 6, 2, 6));
        Ui.compactNimbusButton(next, new Insets(2, 6, 2, 6));
        previous.setPreferredSize(new Dimension(30, 28));
        next.setPreferredSize(new Dimension(30, 28));

        month.addActionListener(event -> redraw.run());
        year.addActionListener(event -> redraw.run());
        popup.add(Ui.row(previous, month, year, next), BorderLayout.NORTH);
        popup.add(grid, BorderLayout.CENTER);
        redraw.run();
        return popup;
    }

    private static void move(JComboBox<String> month, JComboBox<Integer> year, java.util.function.IntSupplier currentYear, int step) {
        var period = YearMonth.of(currentYear.getAsInt(), month.getSelectedIndex() + 1).plusMonths(step);
        if (period.getYear() < 1 || period.getYear() > 9999) return;
        year.setSelectedItem(period.getYear());
        month.setSelectedIndex(period.getMonthValue() - 1);
    }

    static final class TimeEditor extends AbstractCellEditor implements TableCellEditor {
        private final DateField date = new DateField("", 9);
        private final JTextField time = Ui.text("", 13);
        private final JPanel fields = new JPanel(new FlowLayout(FlowLayout.LEADING, 4, 2));

        TimeEditor() {
            fields.setOpaque(false);
            time.setToolTipText("HH:mm:ss+07:00");
            fields.add(date);
            fields.add(time);
        }

        @Override public Object getCellEditorValue() {
            if (date.getText().isBlank() && time.getText().isBlank()) return "";
            return date.getText().strip() + "T" + time.getText().strip();
        }

        @Override public Component getTableCellEditorComponent(JTable table, Object value, boolean selected, int row, int column) {
            String stamp = value == null ? "" : value.toString();
            date.setText(stamp.length() >= 10 ? stamp.substring(0, 10) : "");
            time.setText(stamp.length() > 11 ? stamp.substring(11) : "");
            return fields;
        }
    }
}
