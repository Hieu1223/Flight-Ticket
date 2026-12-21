package flight.server;

import java.net.Socket;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

import static flight.server.Wire.*;

final class ConnectionRegistry {
    record Snapshot(String id,String peer,String state,String session,Instant connected,Instant closed,
                    long received,long sent,long acknowledged,long sentThrough,String reason) {}
    static final class Entry {
        final String id;
        final String peer;
        final Instant connected=now();
        private final LongAdder received=new LongAdder();
        private final LongAdder sent=new LongAdder();
        private volatile String session="";
        private volatile long acknowledged;
        private volatile long sentThrough;
        private volatile End closed;

        Entry(String id,Socket socket) {
            this.id=id;
            this.peer=String.valueOf(socket.getRemoteSocketAddress());
        }

        void bind(String session,long ack) {
            this.acknowledged=ack;
            this.session=session;
        }

        void received() { received.increment(); }

        void acknowledge(long number) { acknowledged=Math.max(acknowledged,number); }

        void sent(long sequence) {
            sent.increment();
            sentThrough=Math.max(sentThrough,sequence);
        }

        synchronized void close(String reason) {
            if(closed==null) closed=new End(now(),reason);
        }

        Snapshot snapshot() {
            var end=closed;
            return new Snapshot(id,peer,end!=null?"Closed":session.isEmpty()?"Awaiting CONNECT":"Connected",
                session,connected,end==null?null:end.time(),received.sum(),sent.sum(),acknowledged,sentThrough,end==null?"":end.reason());
        }
    }

    private record End(Instant time,String reason) {}
    private final AtomicLong number=new AtomicLong();
    private final Map<String,Entry> connections=new ConcurrentHashMap<>();

    Entry opened(Socket socket) {
        long id=number.incrementAndGet();
        var result=new Entry("C-"+id,socket);
        connections.put(result.id,result);
        return result;
    }

    List<Snapshot> snapshots() {
        return connections.values().stream().sorted(Comparator.comparingLong(e->-Long.parseLong(e.id.substring(2))))
            .map(Entry::snapshot).toList();
    }
}
