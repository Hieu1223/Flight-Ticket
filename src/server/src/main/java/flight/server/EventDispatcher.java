package flight.server;

import static flight.server.Wire.*;

final class EventDispatcher implements Runnable {
    private final Database database;
    private final SessionRegistry registry;
    private final MessageLog log;

    EventDispatcher(Database database,SessionRegistry registry,MessageLog log) {
        this.database=database;
        this.registry=registry;
        this.log=log;
    }

    @Override public void run() {
        while(!Thread.currentThread().isInterrupted()) {
            try {
                int known=database.eventCount();
                for(var session:registry.active()) {
                    var subscription=session.subscription();
                    if(subscription==null) continue;
                    int index=subscription.cursor();
                    for(var event:database.events(index,256)) if(!session.notify(subscription.generation(),index++,event)) break;
                }
                database.awaitEvents(known);
            } catch(InterruptedException stop) {
                Thread.currentThread().interrupt();
            } catch(RuntimeException error) {
                log.record(null,"ERROR",obj("component","Flight notifications","error",error.toString()),false);
                return;
            }
        }
    }
}
