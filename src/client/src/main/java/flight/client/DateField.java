package flight.client;

import javax.swing.*;
import javax.swing.table.TableCellEditor;
import java.awt.*;
import java.awt.event.ActionListener;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.Locale;

final class DateField extends JPanel {
    private final JTextField input;
    private final JButton calendar;

    DateField(String value,int width) {
        super(new BorderLayout(4,0));
        setOpaque(false);
        input=Ui.text(value,width);
        calendar=Ui.button("Calendar",this::open);
        add(input,BorderLayout.CENTER);
        add(calendar,BorderLayout.EAST);
    }

    String getText() { return input.getText(); }
    void setText(String value) { input.setText(value); }
    void addActionListener(ActionListener action) { input.addActionListener(action); }
    void setEditable(boolean editable) { input.setEditable(editable); calendar.setEnabled(editable); }

    private void open() { picker().show(calendar,0,calendar.getHeight()); }

    JPopupMenu picker() {
        LocalDate selected;
        try { selected=LocalDate.parse(getText().strip()); }
        catch(DateTimeException ignored) { selected=LocalDate.now(); }
        var popup=new JPopupMenu();
        popup.setLayout(new BorderLayout(0,6));
        popup.setBorder(BorderFactory.createEmptyBorder(8,8,8,8));
        var month=new JComboBox<String>();
        for(var value:Month.values()) month.addItem(value.getDisplayName(TextStyle.FULL,Locale.getDefault()));
        month.setSelectedIndex(selected.getMonthValue()-1);
        var year=new JSpinner(new SpinnerNumberModel(selected.getYear(),1,9999,1));
        ((JSpinner.DefaultEditor)year.getEditor()).getTextField().setColumns(5);
        var grid=new JPanel(new GridLayout(7,7,3,3));
        Runnable redraw=()->{
            var period=YearMonth.of((int)year.getValue(),month.getSelectedIndex()+1);
            grid.removeAll();
            for(String label:new String[]{"Mon","Tue","Wed","Thu","Fri","Sat","Sun"})
                grid.add(new JLabel(label,SwingConstants.CENTER));
            int start=period.atDay(1).getDayOfWeek().getValue()-1;
            for(int i=0;i<42;i++) {
                int day=i-start+1;
                if(day<1||day>period.lengthOfMonth()) grid.add(new JLabel());
                else {
                    var date=period.atDay(day);
                    var pick=Ui.button(Integer.toString(day),()->{
                        setText(date.toString());
                        popup.setVisible(false);
                    });
                    pick.setMargin(new Insets(2,4,2,4));
                    if(date.toString().equals(getText().strip())) pick.setForeground(Ui.BLUE);
                    grid.add(pick);
                }
            }
            grid.revalidate();
            grid.repaint();
        };
        var previous=Ui.button("‹",()->move(month,year,-1));
        var next=Ui.button("›",()->move(month,year,1));
        month.addActionListener(event->redraw.run());
        year.addChangeListener(event->redraw.run());
        popup.add(Ui.row(previous,month,year,next),BorderLayout.NORTH);
        popup.add(grid,BorderLayout.CENTER);
        redraw.run();
        return popup;
    }

    private static void move(JComboBox<String> month,JSpinner year,int step) {
        var period=YearMonth.of((int)year.getValue(),month.getSelectedIndex()+1).plusMonths(step);
        if(period.getYear()<1||period.getYear()>9999) return;
        year.setValue(period.getYear());
        month.setSelectedIndex(period.getMonthValue()-1);
    }

    static final class TimeEditor extends AbstractCellEditor implements TableCellEditor {
        private final DateField date=new DateField("",9);
        private final JTextField time=Ui.text("",13);
        private final JPanel fields=new JPanel(new FlowLayout(FlowLayout.LEADING,4,2));

        TimeEditor() {
            fields.setOpaque(false);
            time.setToolTipText("HH:mm:ss+07:00");
            fields.add(date);
            fields.add(time);
        }

        @Override public Object getCellEditorValue() {
            if(date.getText().isBlank()&&time.getText().isBlank()) return "";
            return date.getText().strip()+"T"+time.getText().strip();
        }

        @Override public Component getTableCellEditorComponent(JTable table,Object value,boolean selected,int row,int column) {
            String stamp=value==null?"":value.toString();
            date.setText(stamp.length()>=10?stamp.substring(0,10):"");
            time.setText(stamp.length()>11?stamp.substring(11):"");
            return fields;
        }
    }
}
