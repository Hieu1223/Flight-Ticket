package flight.server;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.Consumer;

final class EventQueue {
    enum Delivery { TRANSIENT, NOTIFICATION, STORED_NOTIFICATION }

    record Event(Set<String> keys, JsonObject payload, Delivery delivery) {
        Event {
            keys=Set.copyOf(keys);
            payload=payload.deepCopy();
        }
    }

    interface Listener extends AutoCloseable {
        @Override void close();
    }

    private final Map<String,Set<Consumer<Event>>> keyed=new HashMap<>();
    private final Set<Consumer<Event>> observers=new LinkedHashSet<>();

    synchronized Listener listen(String key,Consumer<Event> listener) {
        keyed.computeIfAbsent(key,ignored->new LinkedHashSet<>()).add(listener);
        return ()->remove(key,listener);
    }

    synchronized Listener observe(Consumer<Event> listener) {
        observers.add(listener);
        return ()->{ synchronized(this) { observers.remove(listener); } };
    }

    private synchronized void remove(String key,Consumer<Event> listener) {
        var listeners=keyed.get(key);
        if(listeners!=null && listeners.remove(listener) && listeners.isEmpty()) keyed.remove(key);
    }

    void publish(Event event) {
        List<Consumer<Event>> before;
        var recipients=new LinkedHashSet<Consumer<Event>>();
        synchronized(this) {
            before=List.copyOf(observers);
            if(event.delivery()!=Delivery.NOTIFICATION) {
                for(var key:event.keys()) recipients.addAll(keyed.getOrDefault(key,Set.of()));
            }
        }
        before.forEach(listener->listener.accept(event));
        recipients.forEach(listener->listener.accept(event));
    }
}
