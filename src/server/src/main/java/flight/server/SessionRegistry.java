package flight.server;

import com.google.gson.JsonObject;
import java.util.*;

import static flight.server.Wire.*;

final class SessionRegistry {
    record Bound(Session session,long replayThrough) {}
    private final Map<String,Session> active=new LinkedHashMap<>();
    private final List<Session> retired=new ArrayList<>();
    private final Database database;
    private final EventQueue queue;

    SessionRegistry(Database database,EventQueue queue) {
        this.database=database;
        this.queue=queue;
    }

    synchronized Bound connect(JsonObject request,Session.Attachment attachment) {
        long ack=number(request,"lastProcessedSeq",0,Long.MAX_VALUE);
        if(request.has("sessionId")) {
            var session=active.get(text(request,"sessionId",80));
            if(session==null) throw error(401,"E_SESSION_INVALID");
            return new Bound(session,session.attach(attachment,ack,true));
        }
        if(active.size()>=512) throw error(503,"E_BUSY");
        var session=new Session(database,queue);
        long replayThrough=session.attach(attachment,ack,false);
        active.put(session.id,session);
        return new Bound(session,replayThrough);
    }

    synchronized List<Session> active() {
        reap();
        return List.copyOf(active.values());
    }

    synchronized void reap() {
        var iterator=active.values().iterator();
        while(iterator.hasNext()) {
            var session=iterator.next();
            if(session.reap()) { retired.add(session); iterator.remove(); }
        }
    }

    synchronized List<Session.State> snapshots() {
        var result=new ArrayList<Session.State>();
        active.values().forEach(session->result.add(session.snapshot()));
        retired.forEach(session->result.add(session.snapshot()));
        result.sort(Comparator.comparing(Session.State::created).reversed());
        return result;
    }

    synchronized void shutdown() { active.values().forEach(Session::shutdown); }
}
