package flight.client;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.List;

final class Ui {
    static final Color INK = new Color(22, 39, 62);
    static final Color PAPER = new Color(246, 248, 252);
    static final Color BLUE = new Color(22, 88, 148);
    static final Font FONT = new Font("Segoe UI", Font.PLAIN, 14);

    private Ui() {}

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
        var button = new JButton(label);
        button.setFont(FONT.deriveFont(Font.BOLD));
        button.setForeground(Color.WHITE);
        button.setBackground(BLUE);
        button.setOpaque(true);
        button.setMargin(new Insets(7, 22, 7, 22));
        var pref = button.getPreferredSize();
        button.setPreferredSize(new Dimension(Math.max(130, pref.width), Math.max(36, pref.height)));
        button.addActionListener(event -> action.run());
        return button;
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
