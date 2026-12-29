package flight.server;

import com.google.gson.JsonObject;
import java.util.*;
import java.util.function.Consumer;

final class EventQueue {
    record Event(Set<String> keys, JsonObject payload) {
        Event {
            keys=Set.copyOf(keys);
            payload=payload.deepCopy();
        }
    }

    interface Listener extends AutoCloseable {
        @Override void close();
    }

    private final Map<String,Set<Consumer<Event>>> keyed=new HashMap<>();

    synchronized Listener listen(String key,Consumer<Event> listener) {
        keyed.computeIfAbsent(key,ignored->new LinkedHashSet<>()).add(listener);
        return ()->remove(key,listener);
    }

    private synchronized void remove(String key,Consumer<Event> listener) {
        var listeners=keyed.get(key);
        if(listeners!=null && listeners.remove(listener) && listeners.isEmpty()) keyed.remove(key);
    }

    void publish(Event event) {
        var recipients=new LinkedHashSet<Consumer<Event>>();
        synchronized(this) {
            for(var key:event.keys()) recipients.addAll(keyed.getOrDefault(key,Set.of()));
        }
        recipients.forEach(listener->listener.accept(event));
    }
}
