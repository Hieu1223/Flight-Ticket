package flight.server;

import com.google.gson.GsonBuilder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;

import static flight.server.Wire.*;

final class Monitor {
    private static final Color INK=new Color(20,41,64);
    private static final Color CANVAS=new Color(244,247,251);
    private static final Color MUTED=new Color(65,85,110);
    private static final Font UI=new Font("Segoe UI",Font.PLAIN,14);
    private static final DateTimeFormatter CLOCK=DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());
    private static final com.google.gson.Gson PRETTY=new GsonBuilder().setPrettyPrinting().serializeNulls().disableHtmlEscaping().create();
    private static final int PAGE=150;

    private final Server server;
    private final JFrame frame=new JFrame("Flight Ticket Server");
    private final JTabbedPane root=new JTabbedPane();
    private final JLabel totals=new JLabel(" ");
    private final JLabel serverState=new JLabel("● Running");
    private final JLabel serverMetrics=new JLabel(" ");
    private final Grid connections=new Grid("Connection","Remote address","Status","Session","Opened");
    private final Grid sessions=new Grid("Session","Account","State","Connection","Activity","Replay");
    private final Grid log=new Grid("Time","Direction","Request ID","Seq","Type");
    private final JLabel connectionInfo=new JLabel(" ");
    private final JLabel sessionInfo=new JLabel(" ");
    private final JLabel pageInfo=new JLabel(" ");
    private final JTextArea payload=textArea();
    private final Replay connectionQueue=new Replay();
    private final Replay sessionQueue=new Replay();
    private final ScheduledExecutorService updater=Executors.newSingleThreadScheduledExecutor(action->{
        var thread=new Thread(action,"monitor-refresh");
        thread.setDaemon(true);
        return thread;
    });
    private volatile Selection selection=new Selection("",-1);
    private List<ConnectionRegistry.Snapshot> connectionRows=List.of();
    private List<Session.State> sessionRows=List.of();
    private MessageLog.Page logPage;
    private String shownConnection="";
    private boolean refreshing;
    private boolean follow=true;
    private volatile long refreshRevision;
    private final JButton older=button("Older",this::older);
    private final JButton newer=button("Newer",this::newer);
    private final JButton latest=button("Latest",this::latest);

    Monitor(Server server) {
        this.server=server;
        root.addTab("Connections",connectionsPage());
        root.addTab("Sessions",sessionsPage());
        connections.table.getSelectionModel().addListSelectionListener(event->{
            if(!event.getValueIsAdjusting()&&!refreshing) {
                var id=connections.key();
                selection=new Selection(id,-1);
                follow=true;
                shownConnection="";
                payload.setText("");
                renderConnection();
            }
        });
        sessions.table.getSelectionModel().addListSelectionListener(event->{
            if(!event.getValueIsAdjusting()&&!refreshing) renderSession();
        });
        log.table.getSelectionModel().addListSelectionListener(event->{
            if(!event.getValueIsAdjusting()&&!refreshing) renderPayload();
        });
    }

    void open() {
        var heading=new JPanel(new BorderLayout());
        heading.setBackground(INK);
        heading.setBorder(new EmptyBorder(16,22,16,22));
        var name=new JLabel("Flight Ticket Server");
        name.setFont(UI.deriveFont(Font.BOLD,24));
        name.setForeground(Color.WHITE);
        heading.add(name,BorderLayout.WEST);
        totals.setForeground(new Color(217,228,240));
        totals.setFont(UI);
        heading.add(totals,BorderLayout.EAST);
        var statusBar=new JPanel(new BorderLayout(12,0));
        statusBar.setBackground(Color.WHITE);
        statusBar.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(1,0,0,0,new Color(214,222,232)),
            new EmptyBorder(7,16,7,16)));
        serverState.setFont(UI.deriveFont(Font.BOLD,13));
        serverState.setForeground(new Color(20,118,62));
        serverMetrics.setFont(UI.deriveFont(Font.PLAIN,13));
        serverMetrics.setForeground(MUTED);
        statusBar.add(serverState,BorderLayout.WEST);
        statusBar.add(serverMetrics,BorderLayout.EAST);

        var content=new JPanel(new BorderLayout(0,10));
        content.setBackground(CANVAS);
        content.add(heading,BorderLayout.NORTH);
        content.add(root,BorderLayout.CENTER);
        content.add(statusBar,BorderLayout.SOUTH);
        frame.setContentPane(content);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.setMinimumSize(new Dimension(930,640));
        frame.setSize(1350,790);
        frame.setLocationRelativeTo(null);
        frame.addWindowListener(new WindowAdapter(){
            @Override public void windowClosed(WindowEvent event) {
                updater.shutdownNow();
                new Thread(server::close,"monitor-shutdown").start();
            }
        });
        frame.setVisible(true);
        updater.scheduleWithFixedDelay(this::refresh,0,550,TimeUnit.MILLISECONDS);
    }

    private JPanel connectionsPage() {
        var logPage=pane(null,split(JSplitPane.VERTICAL_SPLIT,scroll(log.table),scroll(payload),.49),
            controls(older,newer,latest,pageInfo));
        var detail=new JTabbedPane();
        detail.addTab("Message log",logPage);
        detail.addTab("Replay queue",connectionQueue.panel);
        return pane(null,split(JSplitPane.HORIZONTAL_SPLIT,scroll(connections.table),pane(connectionInfo,detail,null),.41),null);
    }

    private JPanel sessionsPage() {
        return pane(null,split(JSplitPane.VERTICAL_SPLIT,scroll(sessions.table),
            pane(sessionInfo,sessionQueue.panel,null),.44),
            controls(button("Send debug notification",this::sendDebugNotification)));
    }

    private void sendDebugNotification() {
        var input=JOptionPane.showInputDialog(frame,"Message for all active sessions","Debug notification",
            JOptionPane.PLAIN_MESSAGE);
        if(input==null) return;
        var message=input.strip();
        if(message.isEmpty()||message.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>512) {
            JOptionPane.showMessageDialog(frame,"Enter a message between 1 and 512 UTF-8 bytes.");
            return;
        }
        var result=server.broadcastDebugNotification(message);
        JOptionPane.showMessageDialog(frame,"Queued for "+result.queued()+" of "+result.sessions()+" active sessions.");
    }

    private void refresh() {
        var chosen=selection;
        try {
            var sockets=server.connections.snapshots();
            var sessionState=server.sessions.snapshots();
            var serverStatus=server.status();
            var page=chosen.id().isEmpty()?null:server.log.page(chosen.id(),chosen.offset(),PAGE);
            long revision=++refreshRevision;
            SwingUtilities.invokeLater(()->update(sockets,sessionState,serverStatus,chosen,page,revision));
        } catch(Exception error) {
            SwingUtilities.invokeLater(()->pageInfo.setText("Message log unavailable"));
        }
    }

    private void update(List<ConnectionRegistry.Snapshot> sockets,List<Session.State> current,
                        Server.Status status,Selection selected,MessageLog.Page page,long revision) {
        if(!frame.isDisplayable()||revision!=refreshRevision) return;
        serverState.setText(status.running()?"● Running":"● Stopping");
        serverState.setForeground(status.running()?new Color(20,118,62):new Color(165,38,38));
        long seconds=Math.max(0,java.time.Duration.between(status.started(),now()).toSeconds());
        String uptime=String.format("%02d:%02d:%02d",seconds/3600,(seconds%3600)/60,seconds%60);
        String smtp=status.smtpEnabled()?"SMTP enabled ("+status.pendingEmails()+" pending)":"SMTP disabled";
        serverMetrics.setText("Uptime "+uptime+"   ·   Workers "+status.activeWorkers()+"/"+status.totalWorkers()
            +"   ·   Events "+status.events()+"   ·   "+smtp);
        var connected=sockets.stream().filter(row->row.closed()==null).count();
        var active=current.stream().filter(row->List.of("Guest","Authenticated","Detached").contains(row.state())).count();
        totals.setText(server.address()+"     ·     "+connected+" connections     ·     "+active+" sessions");
        boolean firstConnection=connectionRows.isEmpty()&&!sockets.isEmpty();
        boolean firstSession=sessionRows.isEmpty()&&!current.isEmpty();
        refreshing=true;
        try {
            connectionRows=sockets;
            sessionRows=current;
            connections.rows(sockets.stream().map(row->new Line(row.id(),new Object[]{row.id(),row.peer(),row.state(),row.session(),clock(row.connected())})).toList());
            sessions.rows(current.stream().map(row->new Line(row.id(),new Object[]{row.id(),row.username(),row.state(),
                row.connection(),clock(row.activity()),row.replay().size()})).toList());
            if(selection.equals(selected)&&page!=null) {
                if(!selected.id().equals(shownConnection)||logPage==null||page.total()!=logPage.total()||page.offset()!=logPage.offset()) {
                    if(!selected.id().equals(shownConnection)) log.table.clearSelection();
                    shownConnection=selected.id();
                    logPage=page;
                    log.rows(java.util.stream.IntStream.range(0,page.entries().size()).mapToObj(index->{
                        var item=page.entries().get(index);
                        var message=child(item,"message");
                        var type=message.has("event")?str(message,"event"):message.has("handler")?str(message,"handler"):
                            message.has("error")?str(message,"error"):str(message,"code");
                        if(item.has("replay")) type+=" · replay";
                        return new Line(Integer.toString(page.offset()+index),
                            new Object[]{clock(Instant.parse(str(item,"time"))),str(item,"direction"),str(message,"requestId"),str(message,"seq"),type});
                    }).toList());
                    if(follow && log.table.getSelectedRow()<0 && log.table.getRowCount()>0)
                        log.table.scrollRectToVisible(log.table.getCellRect(log.table.getRowCount()-1,0,true));
                }
                older.setEnabled(page.offset()>0);
                newer.setEnabled(!follow);
                latest.setEnabled(!follow);
                pageInfo.setText(page.total()==0?"0 messages":(page.offset()+1)+"–"+(page.offset()+page.entries().size())+" of "+page.total());
            } else if(selection.id().isEmpty()) {
                log.rows(List.of());
                logPage=null;
                payload.setText("");
                pageInfo.setText(" ");
                older.setEnabled(false); newer.setEnabled(false); latest.setEnabled(false);
            }
        } finally { refreshing=false; }
        if(firstConnection && connections.key().isEmpty()) connections.table.setRowSelectionInterval(0,0);
        if(firstSession && sessions.key().isEmpty()) sessions.table.setRowSelectionInterval(0,0);
        renderConnection();
        renderSession();
        renderPayload();
    }

    private void older() {
        if(logPage==null) return;
        follow=false;
        selection=new Selection(selection.id(),Math.max(0,logPage.offset()-PAGE));
    }

    private void newer() {
        if(logPage==null) return;
        int start=logPage.offset()+PAGE;
        if(start+PAGE>=logPage.total()) latest();
        else selection=new Selection(selection.id(),start);
    }

    private void latest() {
        follow=true;
        selection=new Selection(selection.id(),-1);
    }

    private void renderConnection() {
        var id=connections.key();
        var row=connectionRows.stream().filter(value->id.equals(value.id())).findFirst().orElse(null);
        if(row==null) {
            connectionInfo.setText(" ");
            connectionQueue.show(null,"");
            return;
        }
        var state=sessionRows.stream().filter(value->row.session().equals(value.id())).findFirst().orElse(null);
        String ended=row.reason().isEmpty()?"":"     ·     "+row.reason();
        connectionInfo.setText(row.id()+"   "+row.peer()+"   "+row.state()+"   ·   Received "+row.received()
            +"   ·   Sent "+row.sent()+"   ·   ACK "+row.acknowledged()+"   ·   Last sent "+row.sentThrough()+ended);
        connectionQueue.show(state,row.id());
    }

    private void renderSession() {
        var id=sessions.key();
        var row=sessionRows.stream().filter(value->id.equals(value.id())).findFirst().orElse(null);
        sessionInfo.setText(row==null?" ":row.state()+"   ·   "+row.id()+"   ·   User "+(row.userId().isEmpty()?"—":row.userId())
            +"   ·   Created "+clock(row.created())+"   ·   Last activity "+clock(row.activity())
            +"   ·   Event listener "+(row.subscription().isEmpty()?"—":row.subscription())+"   ·   Event cursor "+row.eventCursor());
        sessionQueue.show(row,"");
    }

    private void renderPayload() {
        int index=log.table.getSelectedRow();
        String next="";
        if(logPage!=null&&index>=0&&index<logPage.entries().size()) {
            var entry=logPage.entries().get(index);
            next=PRETTY.toJson(entry.has("message")?entry.get("message"):entry);
        }
        showText(payload,next);
    }

    private static final class Replay {
        final Grid queue=new Grid("Seq","Type","Request ID","Status","Size");
        final JTextArea payload=textArea();
        final JLabel summary=new JLabel(" ");
        final JPanel panel=pane(summary,split(JSplitPane.VERTICAL_SPLIT,scroll(queue.table),scroll(payload),.52),null);
        List<Session.Outgoing> frames=List.of();

        Replay() {
            queue.table.getSelectionModel().addListSelectionListener(event->{if(!event.getValueIsAdjusting()) payload();});
        }

        void show(Session.State state,String connection) {
            frames=state==null?List.of():state.replay();
            if(state==null) summary.setText(" ");
            else {
                String socket=state.connection().isEmpty()?"—":state.connection();
                String label=connection.isEmpty()||socket.equals(connection)?"Connection "+socket:"Current session connection "+socket;
                summary.setText(label+"   ·   ACK "+state.acknowledged()+"   ·   Attempted "+state.attempted()
                    +"   ·   Next "+state.next()+"   ·   Running "+state.running()+"   ·   Retained "+frames.size());
            }
            queue.rows(frames.stream().map(frame->new Line(Long.toString(frame.sequence()),new Object[]{frame.sequence(),
                frame.event()?"Flight event":"Reply",str(frame.message(),"requestId"),
                state!=null&&frame.sequence()<=state.attempted()?"Awaiting ACK":"Queued",frame.frame().length})).toList());
            payload();
        }

        private void payload() {
            int index=queue.table.getSelectedRow();
            showText(payload,index>=0&&index<frames.size()?PRETTY.toJson(frames.get(index).message()):"");
        }
    }

    private record Selection(String id,int offset) {}
    private record Line(String key,Object[] values) {}

    private static final class Grid extends AbstractTableModel {
        final JTable table;
        final String[] names;
        List<Line> lines=List.of();

        Grid(String... names) {
            this.names=names;
            table=new JTable(this);
            table.setFont(UI);
            table.getTableHeader().setFont(UI.deriveFont(Font.BOLD));
            table.setRowHeight(28);
            table.setFillsViewportHeight(true);
            table.setShowVerticalLines(false);
            table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        }

        @Override public int getRowCount() { return lines.size(); }
        @Override public int getColumnCount() { return names.length; }
        @Override public String getColumnName(int column) { return names[column]; }
        @Override public Object getValueAt(int row,int column) { return lines.get(row).values()[column]; }

        String key() {
            int current=table.getSelectedRow();
            return current<0||current>=lines.size()?"":lines.get(current).key();
        }

        void rows(List<Line> next) {
            if(next.size()==lines.size()) {
                boolean changed=false;
                for(int i=0;i<next.size();i++)
                    if(!next.get(i).key().equals(lines.get(i).key())||!java.util.Arrays.equals(next.get(i).values(),lines.get(i).values())) {
                        changed=true; break;
                    }
                if(!changed) return;
            }
            var selected=key();
            lines=next;
            fireTableDataChanged();
            if(!selected.isEmpty()) for(int i=0;i<lines.size();i++) if(lines.get(i).key().equals(selected)) {
                table.getSelectionModel().setSelectionInterval(i,i);
                break;
            }
        }
    }

    private static String clock(Instant time) { return time==null?"":CLOCK.format(time); }

    private static JScrollPane scroll(Component component) { return new JScrollPane(component); }

    private static JTextArea textArea() {
        var text=new JTextArea();
        text.setEditable(false);
        text.setBackground(new Color(250,252,255));
        text.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));
        text.setTabSize(2);
        return text;
    }

    private static void showText(JTextArea field,String value) {
        if(!Objects.equals(field.getText(),value)) {
            field.setText(value);
            field.setCaretPosition(0);
        }
    }

    private static JButton button(String label,Runnable action) {
        var button=new JButton(label);
        button.addActionListener(event->action.run());
        return button;
    }

    private static JPanel controls(Component... children) {
        var panel=new JPanel(new FlowLayout(FlowLayout.LEADING,8,6));
        panel.setOpaque(false);
        for(var child:children) panel.add(child);
        return panel;
    }

    private static JPanel pane(JLabel label,Component center,Component footer) {
        var panel=new JPanel(new BorderLayout(0,8));
        panel.setBackground(CANVAS);
        panel.setBorder(new EmptyBorder(9,9,9,9));
        if(label!=null) {
            label.setForeground(MUTED);
            label.setFont(UI);
            panel.add(label,BorderLayout.NORTH);
        }
        panel.add(center,BorderLayout.CENTER);
        if(footer!=null) panel.add(footer,BorderLayout.SOUTH);
        return panel;
    }

    private static JSplitPane split(int direction,Component first,Component second,double weight) {
        var split=new JSplitPane(direction,first,second);
        split.setResizeWeight(weight);
        split.setContinuousLayout(true);
        split.setBorder(null);
        SwingUtilities.invokeLater(()->split.setDividerLocation(weight));
        return split;
    }
}
