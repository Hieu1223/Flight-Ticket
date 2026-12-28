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
        input.setToolTipText("YYYY-MM-DD or DD/MM/YYYY");
        calendar = Ui.button("Calendar", this::open);
        calendar.setToolTipText("Open calendar picker");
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

    private void open() {
        var dialog = pickerDialog();
        dialog.pack();
        var location = calendar.getLocationOnScreen();
        var bounds = calendar.getGraphicsConfiguration().getBounds();
        int x = Math.max(bounds.x, Math.min(location.x, bounds.x + bounds.width - dialog.getWidth()));
        int y = location.y + calendar.getHeight();
        if (y + dialog.getHeight() > bounds.y + bounds.height) {
            y = Math.max(bounds.y, location.y - dialog.getHeight());
        }
        dialog.setLocation(x, y);
        dialog.setVisible(true);
    }

    JDialog pickerDialog() {
        LocalDate parsed = parseFlexible(getText());
        LocalDate selected = parsed != null ? parsed : (defaultPickerDate != null ? defaultPickerDate : LocalDate.now());
        var owner = SwingUtilities.getWindowAncestor(this);
        var dialog = new JDialog(owner, "Select date", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setResizable(false);
        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);

        var content = new JPanel(new BorderLayout(0, 6));
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        var month = new JComboBox<String>();
        month.setPrototypeDisplayValue("September");
        for (var value : Month.values()) month.addItem(value.getDisplayName(TextStyle.FULL, Locale.getDefault()));
        month.setSelectedIndex(selected.getMonthValue() - 1);

        int maxYear = Math.max(LocalDate.now().getYear() + 5, selected.getYear());
        int minYear = Math.min(1920, selected.getYear());
        var yearModel = new DefaultComboBoxModel<Integer>();
        for (int y = maxYear; y >= minYear; y--) yearModel.addElement(y);
        var year = new JComboBox<Integer>(yearModel);
        year.setEditable(true);
        year.setSelectedItem(selected.getYear());
        year.setPreferredSize(new Dimension(80, year.getPreferredSize().height));

        var lastValidYear = new int[]{selected.getYear()};
        var syncing = new boolean[]{false};
        var grid = new JPanel(new GridLayout(7, 7, 3, 3));

        java.util.function.IntSupplier currentYear = () -> {
            Object raw = year.isEditable() ? year.getEditor().getItem() : year.getSelectedItem();
            if (raw == null || raw.toString().isBlank()) raw = year.getSelectedItem();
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
            if (syncing[0]) return;
            int y = currentYear.getAsInt();
            int monthIdx = Math.max(0, month.getSelectedIndex());
            var period = YearMonth.of(y, monthIdx + 1);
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
                        dialog.dispose();
                    });
                    pick.setFont(Ui.FONT.deriveFont(12f));
                    Ui.compactNimbusButton(pick, new Insets(2, 4, 2, 4));
                    pick.setPreferredSize(new Dimension(36, 28));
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

        var previous = Ui.button("<", () -> {
            syncing[0] = true;
            try { move(month, year, currentYear, -1); }
            finally { syncing[0] = false; }
            redraw.run();
        });
        var next = Ui.button(">", () -> {
            syncing[0] = true;
            try { move(month, year, currentYear, 1); }
            finally { syncing[0] = false; }
            redraw.run();
        });
        Ui.compactNimbusButton(previous, new Insets(2, 6, 2, 6));
        Ui.compactNimbusButton(next, new Insets(2, 6, 2, 6));
        previous.setPreferredSize(new Dimension(30, 28));
        next.setPreferredSize(new Dimension(30, 28));

        month.addActionListener(event -> redraw.run());
        year.addActionListener(event -> redraw.run());
        content.add(Ui.row(previous, month, year, next), BorderLayout.NORTH);
        content.add(grid, BorderLayout.CENTER);
        dialog.setContentPane(content);
        dialog.getRootPane().registerKeyboardAction(event -> dialog.dispose(),
            KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
        redraw.run();
        return dialog;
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
