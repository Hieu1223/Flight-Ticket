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
