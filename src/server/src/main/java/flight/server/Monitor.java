package flight.server;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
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
import javax.swing.table.DefaultTableCellRenderer;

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
    private final Grid log=new Grid("Time","Flow","Type","Seq","Request ID");
    private final JLabel connectionInfo=new JLabel(" ");
    private final JLabel sessionInfo=new JLabel(" ");
    private final JLabel pageInfo=new JLabel(" ");
    private final JLabel metaSummary=new JLabel("Select a message row to inspect metadata and wire payload.");
    private final JLabel metaRedaction=new JLabel(" ");
    private final JLabel wireBanner=new JLabel("TCP Wire Frame");
    private final JTextArea payload=textArea();
    private final JTextArea pairRequest=textArea();
    private final JTextArea pairResponse=textArea();
    private final JTextArea rawEntry=textArea();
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
        columnWidths(connections.table,new int[]{90,190,115,320,130},new int[]{75,140,90,180,100});
        columnWidths(log.table,new int[]{100,145,155,50,210},new int[]{85,120,105,42,110});
        log.table.getColumnModel().getColumn(1).setCellRenderer(new FlowRenderer());

        var logTablePanel=new JPanel(new BorderLayout(0,6));
        logTablePanel.setOpaque(false);
        logTablePanel.add(scroll(log.table),BorderLayout.CENTER);
        logTablePanel.add(controls(older,newer,latest,pageInfo),BorderLayout.SOUTH);

        // Server-only log metadata card
        var metaCard=new JPanel();
        metaCard.setLayout(new BoxLayout(metaCard,BoxLayout.Y_AXIS));
        metaCard.setBackground(Color.WHITE);
        metaCard.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(214,222,232)),
            new EmptyBorder(8,12,8,12)));
        var metaHeading=new JLabel("Server log metadata (not transmitted over TCP)");
        metaHeading.setFont(UI.deriveFont(Font.BOLD,12));
        metaHeading.setForeground(MUTED);
        metaSummary.setFont(UI.deriveFont(Font.PLAIN,13));
        metaSummary.setForeground(INK);
        metaRedaction.setFont(UI.deriveFont(Font.BOLD,12));
        metaRedaction.setForeground(new Color(180,83,9));
        metaRedaction.setVisible(false);
        metaHeading.setAlignmentX(Component.LEFT_ALIGNMENT);
        metaSummary.setAlignmentX(Component.LEFT_ALIGNMENT);
        metaRedaction.setAlignmentX(Component.LEFT_ALIGNMENT);
        metaCard.add(metaHeading);
        metaCard.add(Box.createVerticalStrut(3));
        metaCard.add(metaSummary);
        metaCard.add(Box.createVerticalStrut(3));
        metaCard.add(metaRedaction);

        // Tab 1: Wire Frame
        wireBanner.setOpaque(true);
        wireBanner.setFont(UI.deriveFont(Font.BOLD,13));
        wireBanner.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(214,222,232)),
            new EmptyBorder(6,10,6,10)));
        wireBanner.setBackground(new Color(241,245,249));
        wireBanner.setForeground(new Color(51,65,85));
        var wireTab=new JPanel(new BorderLayout(0,6));
        wireTab.setOpaque(false);
        wireTab.setBorder(new EmptyBorder(6,0,0,0));
        wireTab.add(wireBanner,BorderLayout.NORTH);
        wireTab.add(scroll(payload),BorderLayout.CENTER);

        // Tab 2: Request <-> Response
        var reqLabel=new JLabel("Client → Server (Request)");
        reqLabel.setFont(UI.deriveFont(Font.BOLD,12));
        reqLabel.setForeground(new Color(29,78,216));
        var reqBox=new JPanel(new BorderLayout(0,4));
        reqBox.setOpaque(false);
        reqBox.add(reqLabel,BorderLayout.NORTH);
        reqBox.add(scroll(pairRequest),BorderLayout.CENTER);

        var resLabel=new JLabel("Server → Client (Response)");
        resLabel.setFont(UI.deriveFont(Font.BOLD,12));
        resLabel.setForeground(new Color(21,128,61));
        var resBox=new JPanel(new BorderLayout(0,4));
        resBox.setOpaque(false);
        resBox.add(resLabel,BorderLayout.NORTH);
        resBox.add(scroll(pairResponse),BorderLayout.CENTER);

        var pairTab=new JPanel(new BorderLayout());
        pairTab.setOpaque(false);
        pairTab.setBorder(new EmptyBorder(6,0,0,0));
        pairTab.add(split(JSplitPane.VERTICAL_SPLIT,reqBox,resBox,.46),BorderLayout.CENTER);

        // Tab 3: Raw Log Entry
        var rawLabel=new JLabel("Full JSONL record stored in flight-server.jsonl (metadata + message)");
        rawLabel.setFont(UI.deriveFont(Font.BOLD,12));
        rawLabel.setForeground(MUTED);
        var rawTab=new JPanel(new BorderLayout(0,4));
        rawTab.setOpaque(false);
        rawTab.setBorder(new EmptyBorder(6,0,0,0));
        rawTab.add(rawLabel,BorderLayout.NORTH);
        rawTab.add(scroll(rawEntry),BorderLayout.CENTER);

        var inspectorTabs=new JTabbedPane();
        inspectorTabs.setFont(UI.deriveFont(Font.PLAIN,13));
        inspectorTabs.addTab("Wire Frame",wireTab);
        inspectorTabs.addTab("Request ↔ Response",pairTab);
        inspectorTabs.addTab("Raw Log Entry",rawTab);

        var payloadPanel=new JPanel(new BorderLayout(0,8));
        payloadPanel.setOpaque(false);
        payloadPanel.add(metaCard,BorderLayout.NORTH);
        payloadPanel.add(inspectorTabs,BorderLayout.CENTER);

        var logPage=pane(null,split(JSplitPane.HORIZONTAL_SPLIT,logTablePanel,payloadPanel,.54),null);
        var detail=new JTabbedPane();
        detail.addTab("Message log",logPage);
        detail.addTab("Replay queue",connectionQueue.panel);

        var connScroll=scroll(connections.table);
        connScroll.setPreferredSize(new Dimension(0,165));
        return pane(null,split(JSplitPane.VERTICAL_SPLIT,connScroll,pane(connectionInfo,detail,null),.24),null);
    }

    private JPanel sessionsPage() {
        columnWidths(sessions.table,new int[]{280,140,120,100,130,80},new int[]{160,90,90,75,90,60});
        return pane(null,split(JSplitPane.VERTICAL_SPLIT,scroll(sessions.table),
            pane(sessionInfo,sessionQueue.panel,null),.36),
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
                            new Object[]{clock(Instant.parse(str(item,"time"))),flowLabel(item,message),type,str(message,"seq"),str(message,"requestId")});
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
                clearInspector();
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

    private static String flowLabel(JsonObject entry,JsonObject message) {
        String direction=str(entry,"direction");
        return switch(direction) {
            case "RECEIVE" -> "Client → Server";
            case "SEND" -> {
                if("NOTIFICATION".equals(str(message,"handler"))) yield "Server → Client (push)";
                yield entry.has("replay")?"Server → Client (replay)":"Server → Client";
            }
            case "OPEN" -> "Server · OPEN";
            case "CLOSE" -> "Server · CLOSE";
            case "ERROR" -> "Server · ERROR";
            default -> direction;
        };
    }

    private void clearInspector() {
        metaSummary.setText("Select a message row to inspect metadata and wire payload.");
        metaRedaction.setVisible(false);
        wireBanner.setText("TCP Wire Frame");
        wireBanner.setBackground(new Color(241,245,249));
        wireBanner.setForeground(new Color(51,65,85));
        wireBanner.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(203,213,225)),
            new EmptyBorder(6,10,6,10)));
        showText(payload,"");
        showText(pairRequest,"");
        showText(pairResponse,"");
        showText(rawEntry,"");
    }

    private void setBanner(String text,Color bg,Color fg,Color border) {
        wireBanner.setText(text);
        wireBanner.setBackground(bg);
        wireBanner.setForeground(fg);
        wireBanner.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(border),
            new EmptyBorder(6,10,6,10)));
    }

    private void renderPayload() {
        int index=log.table.getSelectedRow();
        if(logPage==null||index<0||index>=logPage.entries().size()) {
            clearInspector();
            return;
        }
        var entry=logPage.entries().get(index);
        var message=entry.has("message")?entry.getAsJsonObject("message"):entry;
        String direction=str(entry,"direction");
        String conn=str(entry,"connectionId");
        String loggedTime=str(entry,"time");
        boolean replayed=entry.has("replay")&&entry.get("replay").getAsBoolean();
        String seq=message.has("seq")?" · seq "+str(message,"seq"):"";
        String handler=str(message,"handler");

        metaSummary.setText("Logged: "+loggedTime+"   ·   Conn: "+(conn.isEmpty()?"—":conn)
            +"   ·   Direction: "+direction+(replayed?"   ·   Replay: true":""));
        boolean redacted="RECEIVE".equals(direction)&&("LOGIN".equals(handler)||"REGISTER".equals(handler));
        metaRedaction.setText("Note: 'password' was sent by the client over TCP and redacted from this log.");
        metaRedaction.setVisible(redacted);

        switch(direction) {
            case "RECEIVE" -> setBanner("TCP Wire Frame · Client → Server (Request)",
                new Color(239,246,255),new Color(29,78,216),new Color(147,197,253));
            case "SEND" -> {
                if("NOTIFICATION".equals(handler)) {
                    setBanner("TCP Wire Frame · Server → Client (Push Notification"+seq+")",
                        new Color(245,243,255),new Color(126,34,206),new Color(196,181,253));
                } else {
                    String suffix=replayed?" · replay":"";
                    setBanner("TCP Wire Frame · Server → Client (Response"+seq+suffix+")",
                        new Color(240,253,244),new Color(21,128,61),new Color(134,239,172));
                }
            }
            case "ERROR" -> setBanner("Server Lifecycle Event · Internal only (NOT sent over TCP)",
                new Color(254,242,242),new Color(185,28,28),new Color(252,165,165));
            default -> setBanner("Server Lifecycle Event · Internal only (NOT sent over TCP)",
                new Color(241,245,249),new Color(71,85,105),new Color(203,213,225));
        }

        showText(payload,PRETTY.toJson(message));
        showText(rawEntry,PRETTY.toJson(entry));

        // Paired Request <-> Response lookup in current page
        String reqId=str(message,"requestId");
        if(reqId.isEmpty()) {
            String reason=switch(direction) {
                case "SEND" -> "Push notification — no client requestId.";
                case "OPEN","CLOSE","ERROR" -> "Internal server lifecycle event — no client/server exchange.";
                default -> "No requestId on this entry.";
            };
            showText(pairRequest,reason);
            showText(pairResponse,direction.equals("SEND")?PRETTY.toJson(message):reason);
        } else {
            JsonObject reqMsg=null;
            JsonObject resMsg=null;
            for(var candidate:logPage.entries()) {
                var m=candidate.has("message")?candidate.getAsJsonObject("message"):candidate;
                if(!reqId.equals(str(m,"requestId"))) continue;
                String dir=str(candidate,"direction");
                if("RECEIVE".equals(dir)) reqMsg=m;
                else if("SEND".equals(dir)) resMsg=m;
            }
            showText(pairRequest,reqMsg!=null?PRETTY.toJson(reqMsg):"Request not present on this log page (requestId: "+reqId+").");
            if(resMsg!=null) {
                showText(pairResponse,PRETTY.toJson(resMsg));
            } else if(reqMsg!=null&&"KEEPALIVE".equals(str(reqMsg,"handler"))) {
                showText(pairResponse,"KEEPALIVE sends no server response by protocol design.");
            } else {
                showText(pairResponse,"No response logged on this page yet (requestId: "+reqId+").");
            }
        }
    }

    private static final class FlowRenderer extends DefaultTableCellRenderer {
        @Override public Component getTableCellRendererComponent(JTable table,Object value,boolean selected,boolean focused,int row,int column) {
            var comp=super.getTableCellRendererComponent(table,value,selected,focused,row,column);
            if(!selected) {
                String text=value==null?"":value.toString();
                if(text.startsWith("Client → Server")) comp.setForeground(new Color(29,78,216));
                else if(text.contains("(push)")) comp.setForeground(new Color(126,34,206));
                else if(text.startsWith("Server → Client")) comp.setForeground(new Color(21,128,61));
                else if(text.equals("Server · ERROR")) comp.setForeground(new Color(185,28,28));
                else comp.setForeground(new Color(71,85,105));
            }
            setFont(UI.deriveFont(Font.BOLD,13));
            return comp;
        }
    }

    private static final class Replay {
        final Grid queue=new Grid("Seq","Type","Request ID","Status","Size");
        final JTextArea payload=textArea();
        final JLabel summary=new JLabel(" ");
        final JPanel panel;
        List<Session.Outgoing> frames=List.of();

        Replay() {
            columnWidths(queue.table,new int[]{60,100,240,120,75},new int[]{45,70,110,90,55});
            panel=pane(summary,split(JSplitPane.HORIZONTAL_SPLIT,scroll(queue.table),scroll(payload),.52),null);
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
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setBackground(new Color(250,252,255));
        text.setFont(new Font(Font.MONOSPACED,Font.PLAIN,13));
        text.setBorder(new EmptyBorder(8,10,8,10));
        text.setTabSize(2);
        return text;
    }

    private static void columnWidths(JTable table,int[] preferred,int[] minimum) {
        var columns=table.getColumnModel();
        for(int i=0;i<preferred.length&&i<columns.getColumnCount();i++) {
            columns.getColumn(i).setPreferredWidth(preferred[i]);
            if(i<minimum.length) columns.getColumn(i).setMinWidth(minimum[i]);
        }
    }

    private static void showText(JTextArea field,String value) {
        if(!Objects.equals(field.getText(),value)) {
            field.setText(value);
            field.setCaretPosition(0);
        }
    }

    private static JButton button(String label,Runnable action) {
        var button=new JButton(label);
        button.setFont(UI);
        button.setMargin(new Insets(5,16,5,16));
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
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            private boolean positioned;
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                int span=direction==JSplitPane.HORIZONTAL_SPLIT?split.getWidth():split.getHeight();
                if(!positioned&&span>0) {
                    positioned=true;
                    split.setDividerLocation(weight);
                    split.removeComponentListener(this);
                }
            }
        });
        return split;
    }
}
