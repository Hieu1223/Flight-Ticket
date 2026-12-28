package flight.client;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

final class Ui {
    static final Color INK = new Color(22, 39, 62);
    static final Color PAPER = new Color(246, 248, 252);
    static final Color BLUE = new Color(22, 88, 148);
    static final Font FONT = new Font("Segoe UI", Font.PLAIN, 14);
    private static final DateTimeFormatter SHORT_DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm");

    private Ui() {}

    static Color classBackground(String classType) {
        return switch (classType == null ? "" : classType) {
            case "FIRST" -> new Color(254, 243, 199);
            case "BUSINESS" -> new Color(237, 233, 254);
            case "ECONOMY" -> new Color(224, 242, 254);
            default -> new Color(226, 232, 240);
        };
    }

    static Color classForeground(String classType) {
        return switch (classType == null ? "" : classType) {
            case "FIRST" -> new Color(146, 64, 14);
            case "BUSINESS" -> new Color(91, 33, 182);
            case "ECONOMY" -> new Color(3, 105, 161);
            default -> new Color(51, 65, 85);
        };
    }

    static Color classAccent(String classType) {
        return switch (classType == null ? "" : classType) {
            case "FIRST" -> new Color(146, 64, 14);
            case "BUSINESS" -> new Color(67, 56, 202);
            case "ECONOMY" -> new Color(22, 88, 148);
            default -> INK;
        };
    }

    static JLabel classBadge(String classType) {
        String text = classType == null || classType.isBlank() ? "—" : classType;
        var badge = new JLabel(text);
        badge.setOpaque(true);
        badge.setFont(FONT.deriveFont(Font.BOLD, 11f));
        badge.setBackground(classBackground(classType));
        badge.setForeground(classForeground(classType));
        badge.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        return badge;
    }

    static Color statusBackground(String status) {
        return switch (status == null ? "" : status) {
            case "OPEN", "CONFIRMED", "SCHEDULED", "COMPLETED", "REFUND" -> new Color(220, 245, 229);
            case "CANCELLED", "FAILED" -> new Color(252, 226, 226);
            case "DELAYED", "EXPIRED", "PARTIAL", "PARTIALLY_CANCELLED", "PENDING" -> new Color(254, 240, 209);
            case "BOOKING" -> new Color(224, 242, 254);
            default -> new Color(226, 232, 240);
        };
    }

    static Color statusForeground(String status) {
        return switch (status == null ? "" : status) {
            case "OPEN", "CONFIRMED", "SCHEDULED", "COMPLETED", "REFUND" -> new Color(20, 108, 56);
            case "CANCELLED", "FAILED" -> new Color(160, 35, 35);
            case "DELAYED", "EXPIRED", "PARTIAL", "PARTIALLY_CANCELLED", "PENDING" -> new Color(145, 92, 10);
            case "BOOKING" -> new Color(3, 105, 161);
            default -> new Color(51, 65, 85);
        };
    }

    static JLabel statusBadge(String status) {
        String text = status == null || status.isBlank() ? "—" : status;
        var badge = new JLabel(text);
        badge.setOpaque(true);
        badge.setFont(FONT.deriveFont(Font.BOLD, 11f));
        badge.setBackground(statusBackground(status));
        badge.setForeground(statusForeground(status));
        badge.setBorder(BorderFactory.createEmptyBorder(3, 8, 3, 8));
        return badge;
    }

    static DefaultTableCellRenderer statusRenderer() {
        return new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                String text = value == null ? "" : value.toString();
                setFont(FONT.deriveFont(Font.BOLD, 12.5f));
                setHorizontalAlignment(SwingConstants.CENTER);
                if (!isSelected) {
                    setForeground(statusForeground(text));
                    setBackground(statusBackground(text));
                }
                setBorder(new EmptyBorder(0, 8, 0, 8));
                return this;
            }
        };
    }

    static DefaultTableCellRenderer classRenderer() {
        return new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                String text = value == null ? "" : value.toString();
                setFont(FONT.deriveFont(Font.BOLD, 13f));
                setHorizontalAlignment(SwingConstants.CENTER);
                if (!isSelected) {
                    if (text.contains("/")) {
                        setForeground(INK);
                        setBackground(table.getBackground());
                    } else {
                        setForeground(classForeground(text));
                        setBackground(classBackground(text));
                    }
                }
                setBorder(new EmptyBorder(0, 8, 0, 8));
                return this;
            }
        };
    }

    static String formatLocalTime(String iso) {
        if (iso == null || iso.isBlank()) return "—";
        try {
            return OffsetDateTime.parse(iso).toInstant().atZone(ZoneId.systemDefault()).format(SHORT_DATE_TIME);
        } catch (DateTimeException ignored) {
            try {
                return Instant.parse(iso).atZone(ZoneId.systemDefault()).format(SHORT_DATE_TIME);
            } catch (DateTimeException ignoredAgain) {
                return iso;
            }
        }
    }

    static String formatFlightTime(String iso) {
        if (iso == null || iso.isBlank()) return "—";
        try {
            return OffsetDateTime.parse(iso).format(SHORT_DATE_TIME);
        } catch (DateTimeException ignored) {
            return formatLocalTime(iso);
        }
    }

    static JPanel row(Component... children) {
        var panel = new JPanel(new FlowLayout(FlowLayout.LEADING, 10, 5));
        panel.setOpaque(false);
        for (var child : children) panel.add(child);
        return panel;
    }

    static JPanel stack(Component... children) {
        var panel = new JPanel();
        panel.setOpaque(false);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        for (var child : children) {
            if (child instanceof JComponent item) item.setAlignmentX(Component.LEFT_ALIGNMENT);
            panel.add(child);
        }
        return panel;
    }

    static JPanel field(String label, JComponent value) {
        var caption = new JLabel(label);
        caption.setLabelFor(value);
        var panel = new JPanel(new BorderLayout(0, 4));
        panel.setOpaque(false);
        panel.add(caption, BorderLayout.NORTH);
        panel.add(value, BorderLayout.CENTER);
        return panel;
    }

    static JPanel form(Object... fields) {
        var panel = new JPanel(new GridBagLayout());
        var cell = new GridBagConstraints();
        cell.fill = GridBagConstraints.HORIZONTAL;
        cell.insets = new Insets(5, 6, 5, 6);
        for (int i = 0; i < fields.length; i += 2) {
            cell.gridy = i / 2;
            cell.gridx = 0;
            cell.weightx = 0;
            var label = new JLabel(fields[i].toString());
            label.setLabelFor((JComponent) fields[i + 1]);
            panel.add(label, cell);
            cell.gridx = 1;
            cell.weightx = 1;
            panel.add((JComponent) fields[i + 1], cell);
        }
        return panel;
    }

    static DefaultTableCellRenderer alignedRenderer(int horizontalAlignment) {
        return new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                setFont(FONT);
                setHorizontalAlignment(horizontalAlignment);
                setBorder(new EmptyBorder(0, 8, 0, 8));
                return this;
            }
        };
    }

    static DefaultTableCellRenderer rightRenderer() { return alignedRenderer(SwingConstants.RIGHT); }

    static DefaultTableCellRenderer centerRenderer() { return alignedRenderer(SwingConstants.CENTER); }

    static JPanel card(JComponent body) {
        var panel = new JPanel(new BorderLayout());
        panel.setOpaque(true);
        panel.setBackground(Color.WHITE);
        panel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(206, 215, 226)),
            new EmptyBorder(12, 16, 12, 16)));
        panel.add(body, BorderLayout.CENTER);
        return panel;
    }

    static void escapeToClose(JDialog dialog, JButton closeButton) {
        dialog.getRootPane().registerKeyboardAction(event -> {
            if (closeButton == null || closeButton.isEnabled()) dialog.dispose();
        }, KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    private static JButton solidButton(String label, Color bg, Color hoverBg, Color pressedBg,
                                       int minWidth, int minHeight, Insets pad, Runnable action) {
        var button = new JButton(label) {
            @Override protected void paintComponent(Graphics g) {
                var g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                var model = getModel();
                Color fill;
                if (!isEnabled()) fill = new Color(180, 190, 204);
                else if (model.isPressed() || model.isArmed()) fill = pressedBg;
                else if (model.isRollover()) fill = hoverBg;
                else fill = bg;
                g2.setColor(fill);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        button.setFont(FONT.deriveFont(Font.BOLD));
        button.setForeground(Color.WHITE);
        button.setOpaque(false);
        button.setContentAreaFilled(false);
        button.setBorderPainted(false);
        button.setFocusPainted(false);
        button.setRolloverEnabled(true);
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        button.setBorder(new EmptyBorder(pad.top, pad.left, pad.bottom, pad.right));
        var pref = button.getPreferredSize();
        button.setPreferredSize(new Dimension(Math.max(minWidth, pref.width), Math.max(minHeight, pref.height)));
        button.addActionListener(event -> action.run());
        return button;
    }

    static JButton dangerButton(String label, Runnable action) {
        return solidButton(label, new Color(185, 28, 28), new Color(153, 27, 27), new Color(127, 29, 29),
            130, 36, new Insets(7, 22, 7, 22), action);
    }

    static JButton button(String label, Runnable action) {
        var button = new JButton(label);
        button.setFont(FONT);
        button.addActionListener(event -> action.run());
        return button;
    }

    static JButton navButton(String label, Runnable action) {
        var button = new JButton(label);
        button.setFont(FONT);
        button.setMargin(new Insets(7, 22, 7, 22));
        var pref = button.getPreferredSize();
        button.setPreferredSize(new Dimension(Math.max(130, pref.width), Math.max(36, pref.height)));
        button.addActionListener(event -> action.run());
        return button;
    }

    static JButton primaryButton(String label, Runnable action) {
        return solidButton(label, BLUE, new Color(17, 72, 124), new Color(13, 56, 98),
            130, 36, new Insets(7, 22, 7, 22), action);
    }

    static JButton compactPrimaryButton(String label, Runnable action) {
        return solidButton(label, BLUE, new Color(17, 72, 124), new Color(13, 56, 98),
            108, 30, new Insets(5, 14, 5, 14), action);
    }

    static JButton iconButton(Icon icon, String tooltip, Runnable action) {
        var button = new JButton(icon);
        button.setToolTipText(tooltip);
        button.setMargin(new Insets(4, 4, 4, 4));
        var size = new Dimension(40, 34);
        button.setPreferredSize(size);
        button.setMinimumSize(size);
        button.setMaximumSize(size);
        button.setHorizontalAlignment(SwingConstants.CENTER);
        button.setFocusable(true);
        button.addActionListener(event -> action.run());
        return button;
    }

    static Icon swapIcon(Color color) {
        return new Icon() {
            @Override public int getIconWidth() { return 18; }
            @Override public int getIconHeight() { return 18; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                var g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(c.isEnabled() ? color : Color.GRAY);
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                // Top arrow pointing right
                int yTop = y + 5;
                g2.drawLine(x + 2, yTop, x + 15, yTop);
                g2.drawLine(x + 11, yTop - 3, x + 15, yTop);
                g2.drawLine(x + 11, yTop + 3, x + 15, yTop);
                // Bottom arrow pointing left
                int yBot = y + 13;
                g2.drawLine(x + 3, yBot, x + 16, yBot);
                g2.drawLine(x + 7, yBot - 3, x + 3, yBot);
                g2.drawLine(x + 7, yBot + 3, x + 3, yBot);
                g2.dispose();
            }
        };
    }

    static Icon minusIcon(Color color) {
        return new Icon() {
            @Override public int getIconWidth() { return 14; }
            @Override public int getIconHeight() { return 14; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                var g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(c.isEnabled() ? color : Color.GRAY);
                g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int midY = y + 7;
                g2.drawLine(x + 2, midY, x + 12, midY);
                g2.dispose();
            }
        };
    }

    static Icon plusIcon(Color color) {
        return new Icon() {
            @Override public int getIconWidth() { return 14; }
            @Override public int getIconHeight() { return 14; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                var g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(c.isEnabled() ? color : Color.GRAY);
                g2.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int midX = x + 7;
                int midY = y + 7;
                g2.drawLine(x + 2, midY, x + 12, midY);
                g2.drawLine(midX, y + 2, midX, y + 12);
                g2.dispose();
            }
        };
    }

    static void compactNimbusButton(JButton button, Insets contentMargins) {
        button.setMargin(contentMargins);
        var defaults = new UIDefaults();
        defaults.put("Button.contentMargins", contentMargins);
        button.putClientProperty("Nimbus.Overrides", defaults);
        button.putClientProperty("Nimbus.Overrides.InheritDefaults", true);
    }

    static Icon dotIcon(Color color, int size) {
        return new Icon() {
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                var g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.fillOval(x, y, size, size);
                g2.dispose();
            }
        };
    }

    static final class Stepper extends JPanel {
        private final int min;
        private final int max;
        private final JButton minus = new JButton(minusIcon(INK));
        private final JButton plus = new JButton(plusIcon(INK));
        private final JLabel display = new JLabel("", SwingConstants.CENTER);
        private final Runnable onChange;
        private int current;

        Stepper(int initial, int min, int max, Runnable onChange) {
            super(new FlowLayout(FlowLayout.LEADING, 4, 0));
            this.min = min;
            this.max = max;
            this.onChange = onChange == null ? () -> {} : onChange;
            this.current = Math.max(min, Math.min(max, initial));
            setOpaque(false);

            minus.setToolTipText("Decrease");
            plus.setToolTipText("Increase");
            var btnSize = new Dimension(38, 32);
            for (var btn : List.of(minus, plus)) {
                compactNimbusButton(btn, new Insets(2, 2, 2, 2));
                btn.setPreferredSize(btnSize);
                btn.setMinimumSize(btnSize);
                btn.setFocusPainted(false);
            }
            display.setFont(FONT.deriveFont(Font.BOLD, 15f));
            display.setPreferredSize(new Dimension(42, 32));
            display.setMinimumSize(new Dimension(42, 32));
            display.setOpaque(true);
            display.setBackground(Color.WHITE);
            display.setBorder(BorderFactory.createLineBorder(new Color(206, 215, 226)));

            minus.addActionListener(event -> adjust(-1));
            plus.addActionListener(event -> adjust(1));

            add(minus);
            add(display);
            add(plus);
            sync();
        }

        private void adjust(int delta) {
            int next = Math.max(min, Math.min(max, current + delta));
            if (next == current) return;
            current = next;
            sync();
            onChange.run();
        }

        int value() { return current; }

        void setValue(int value) {
            int clamped = Math.max(min, Math.min(max, value));
            if (clamped == current) return;
            current = clamped;
            sync();
            onChange.run();
        }

        @Override public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            sync();
        }

        private void sync() {
            display.setText(Integer.toString(current));
            display.setForeground(isEnabled() ? INK : Color.GRAY);
            minus.setEnabled(isEnabled() && current > min);
            plus.setEnabled(isEnabled() && current < max);
        }
    }

    static JLabel title(String label) {
        var title = new JLabel(label);
        title.setForeground(INK);
        title.setFont(FONT.deriveFont(Font.BOLD, 26f));
        return title;
    }

    static JTable table(String... columns) {
        var table = new JTable();
        table.setFont(FONT);
        table.getTableHeader().setFont(FONT.deriveFont(Font.BOLD));
        table.setRowHeight(30);
        table.setFillsViewportHeight(true);
        table.setShowVerticalLines(false);
        table.setGridColor(new Color(226, 233, 241));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        model(table, columns, List.of());
        return table;
    }

    static void model(JTable target, String[] columns, List<Object[]> rows) {
        target.setModel(new DefaultTableModel(rows.toArray(Object[][]::new), columns) {
            @Override public boolean isCellEditable(int row, int column) { return false; }
        });
    }

    static JScrollPane tableScroll(JTable table, int height) {
        var pane = new JScrollPane(table);
        pane.setPreferredSize(new Dimension(820, height));
        return pane;
    }

    static JPanel page(Component controls, Component body, Component footer) {
        var panel = new JPanel(new BorderLayout(0, 12));
        panel.setBackground(PAPER);
        panel.setBorder(new EmptyBorder(14, 14, 14, 14));
        if (controls != null) panel.add(controls, BorderLayout.NORTH);
        panel.add(body, BorderLayout.CENTER);
        if (footer != null) panel.add(footer, BorderLayout.SOUTH);
        return panel;
    }

    static boolean confirm(Component parent, String title, Object content, String button) {
        return JOptionPane.showOptionDialog(parent, content, title, JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE, null, new String[]{button, "Cancel"}, null) == 0;
    }

    static void show(Component parent, String title, Object content) {
        JOptionPane.showMessageDialog(parent, content, title, JOptionPane.PLAIN_MESSAGE);
    }

    static void error(Component parent, String message) {
        JOptionPane.showMessageDialog(parent, message, "Flight Ticket", JOptionPane.ERROR_MESSAGE);
    }

    static JTextField text(String value, int width) {
        return new JTextField(value, width);
    }
}
