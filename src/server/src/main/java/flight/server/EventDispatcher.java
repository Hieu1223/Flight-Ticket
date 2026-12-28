package flight.server;

import java.util.Set;

import static flight.server.Wire.*;

final class EventDispatcher implements Runnable {
    private final Database database;
    private final EventQueue queue;
    private final MessageLog log;
    private int cursor;

    EventDispatcher(Database database,EventQueue queue,MessageLog log) {
        this.database=database;
        this.queue=queue;
        this.log=log;
        cursor=database.eventCount();
    }

    @Override public void run() {
        while(!Thread.currentThread().isInterrupted()) {
            try {
                var page=database.events(cursor,256);
                for(var row:page) {
                    queue.publish(new EventQueue.Event(Set.of(str(row,"userId")),child(row,"payload"),
                        EventQueue.Delivery.STORED_NOTIFICATION));
                    cursor++;
                }
                if(page.isEmpty()) database.awaitEvents(cursor);
            } catch(InterruptedException stop) {
                Thread.currentThread().interrupt();
            } catch(RuntimeException error) {
                log.record(null,"ERROR",obj("component","Flight notifications","error",error.toString()),false);
                return;
            }
        }
    }
}
