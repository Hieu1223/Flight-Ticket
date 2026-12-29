package flight.server;

import java.io.IOException;
import java.net.*;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.YearMonth;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static flight.server.Wire.*;

final class Server implements AutoCloseable {
    private final Database database;
    final MessageLog log;
    final SessionRegistry sessions;
    final EventQueue events=new EventQueue();
    final ConnectionRegistry connections=new ConnectionRegistry();
    private final ThreadPoolExecutor workers;
    private final ExecutorService readers=Executors.newCachedThreadPool();
    private final Set<Connection> open=ConcurrentHashMap.newKeySet();
    private final Semaphore capacity=new Semaphore(512);
    private final ServerSocket listener;
    private final CommandMux mux;
    private final Thread dispatcher;
    private final Thread mail;
    private final ScheduledExecutorService sessionReaper=Executors.newSingleThreadScheduledExecutor();
    private final AtomicBoolean closed=new AtomicBoolean();
    private final java.time.Instant started=now();
    private final boolean smtpEnabled=!env("FLIGHT_SMTP_URL","").isEmpty();

    Server() throws Exception {
        this(env("FLIGHT_BIND","127.0.0.1"),
            option("FLIGHT_PORT",4700,1,65535),
            option("FLIGHT_WORKERS",8,1,64),
            configuredPath("FLIGHT_DB","flight-ticket.db"),
            configuredPath("FLIGHT_LOG","flight-server.jsonl"),
            true);
    }

    Server(String bind,int port,int count,Path dbPath,Path logPath,boolean seedSchedule) throws Exception {
        listener=new ServerSocket();
        Database openedDatabase=null;
        MessageLog openedLog=null;
        try {
            listener.bind(new InetSocketAddress(bind,port));
            openedDatabase=new Database(dbPath.toString());
            if(seedSchedule) MonthlySchedule.populateUpcoming(openedDatabase,YearMonth.now());
            openedLog=new MessageLog(logPath);
            database=openedDatabase;
            sessions=new SessionRegistry(database,events);
            log=openedLog;
            mux=new CommandMux(database);
            dispatcher=new Thread(new EventDispatcher(database,events,log),"notifications");
            mail=new Thread(new TicketDelivery(database,log),"ticket-email");
            workers=new ThreadPoolExecutor(count,count,0,TimeUnit.SECONDS,new SynchronousQueue<>());
        } catch(Exception failure) {
            listener.close();
            if(openedLog!=null) openedLog.close();
            if(openedDatabase!=null) openedDatabase.close();
            throw failure;
        }
    }

    int port() { return listener.getLocalPort(); }
    Database database() { return database; }

    String address() { return listener.getInetAddress().getHostAddress()+":"+listener.getLocalPort(); }

    record Status(boolean running,java.time.Instant started,int activeWorkers,int totalWorkers,
                  int pendingEmails,boolean smtpEnabled,int events) {}

    Status status() {
        int pending=database.pendingDeliveries().pending().size();
        return new Status(!closed.get(),started,workers.getActiveCount(),workers.getMaximumPoolSize(),
            pending,smtpEnabled,database.eventCount());
    }

    record DebugBroadcast(int queued,int sessions) {}

    DebugBroadcast broadcastDebugNotification(String message) {
        var notification=Notifications.message("DEBUG_NOTIFICATION","Debug notification",message);
        var recipients=sessions.active();
        int queued=0;
        for(var session:recipients) if(session.enqueueNotification(notification)) ++queued;
        return new DebugBroadcast(queued,recipients.size());
    }

    void serve() throws IOException {
        workers.prestartAllCoreThreads();
        dispatcher.start();
        mail.start();
        sessionReaper.scheduleWithFixedDelay(sessions::reap,1,1,TimeUnit.SECONDS);
        System.out.println("Flight Ticket Server\n"+address());
        while(!closed.get()) {
            Socket socket;
            try { socket=listener.accept(); }
            catch(SocketException failure) {
                if(closed.get()) return;
                throw failure;
            }
            if(!capacity.tryAcquire()) { socket.close(); continue; }
            var info=connections.opened(socket);
            var connection=new Connection(socket,sessions,info,mux,log,workers);
            open.add(connection);
            try {
                readers.execute(()->{
                    try { connection.run(); }
                    finally { open.remove(connection); capacity.release(); }
                });
            } catch(RejectedExecutionException stop) {
                open.remove(connection);
                capacity.release();
                connection.close();
                return;
            }
        }
    }

    @Override public void close() {
        if(!closed.compareAndSet(false,true)) return;
        try { listener.close(); } catch(IOException ignored) {}
        sessions.shutdown();
        sessionReaper.shutdownNow();
        open.forEach(Connection::close);
        dispatcher.interrupt();
        mail.interrupt();
        readers.shutdownNow();
        workers.shutdown();
        try {
            readers.awaitTermination(5,TimeUnit.SECONDS);
            workers.awaitTermination(5,TimeUnit.SECONDS);
            dispatcher.join(2000);
            mail.join(2000);
        } catch(InterruptedException stop) { Thread.currentThread().interrupt(); }
        try { database.close(); } catch(SQLException error) { System.err.println(error.getMessage()); }
        try { log.close(); } catch(IOException error) { System.err.println(error.getMessage()); }
    }
}
