package flight.server;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.Socket;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

import static flight.server.Wire.*;

final class Session {
    static final int COMMAND_LIMIT=16;
    private static final int EVENT_LIMIT=32;
    private static final Duration IDLE=Duration.ofMinutes(15);

    record Outgoing(long sequence,boolean event,JsonObject message,byte[] frame) {}
    record State(String id,String username,String userId,String connection,String lastConnection,String state,
                 Instant created,Instant activity,long acknowledged,long attempted,long next,int running,
                 String subscription,int eventCursor,List<Outgoing> replay) {}
    record Attachment(Socket socket,ConnectionRegistry.Entry connection) {}

    final String id="s-"+token(16);
    private final Instant created=now();
    private final Deque<Outgoing> replay=new ArrayDeque<>();
    private final Database database;
    private final EventQueue queue;
    private EventQueue.Listener eventListener;
    private Attachment current;
    private String lastConnection="";
    private Accounts.User user;
    private long eventGeneration;
    private long next=1,acknowledged,attempted;
    private int cursor,running;
    private long lastActivity=System.nanoTime();
    private Instant activity=created;
    private String ended="";

    Session(Database database,EventQueue queue) {
        this.database=database;
        this.queue=queue;
    }

    synchronized long attach(Attachment attachment,long ack,boolean resume) {
        if(!ended.isEmpty()||idle()) throw error(401,"E_SESSION_INVALID");
        if(!resume&&ack!=0||ack<acknowledged||ack>attempted) throw error(400,"E_INVALID_RESUME");
        advance(ack);
        if(current!=null) closeAttachment("Replaced by reconnect");
        current=attachment;
        lastConnection=attachment.connection().id;
        attachment.connection().bind(id,ack);
        touch();
        notifyAll();
        return attempted;
    }

    synchronized String detach(Attachment attachment,boolean clean) {
        if(current!=attachment) return ended.isEmpty()?"Replaced by reconnect":ended;
        current=null;
        if(clean) end("Disconnected");
        notifyAll();
        return clean?"Orderly close":"Transport interrupted";
    }

    synchronized boolean acknowledge(Attachment attachment,long ack) {
        if(current!=attachment||!ended.isEmpty()) return false;
        advance(ack);
        attachment.connection().acknowledge(ack);
        touch();
        return true;
    }

    private void advance(long ack) {
        if(ack>attempted) throw error(400,"E_INVALID_RESUME");
        if(ack<=acknowledged) return;
        acknowledged=ack;
        while(!replay.isEmpty()&&replay.peekFirst().sequence()<=ack) replay.removeFirst();
        drainNotifications();
    }

    synchronized boolean admit(Attachment attachment) {
        if(current!=attachment||!ended.isEmpty()||running+replay.stream().filter(frame->!frame.event()).count()>=COMMAND_LIMIT) return false;
        ++running;
        return true;
    }

    synchronized void reply(String request,JsonObject result) {
        if(running>0) --running;
        if(ended.isEmpty()) enqueue(request,result,false);
    }

    private void enqueue(String request,JsonObject result,boolean event) {
        JsonObject message=result.deepCopy();
        envelope(message,request,event);
        byte[] encoded;
        try { encoded=frame(message); }
        catch(Failure error) {
            message=error.reply();
            if(event) message.addProperty("event",str(result,"event"));
            envelope(message,request,event);
            encoded=frame(message);
        }
        replay.addLast(new Outgoing(next++,event,message,encoded));
        notifyAll();
    }

    private void envelope(JsonObject message,String request,boolean event) {
        message.addProperty("handler",event?"NOTIFICATION":"RESPONSE");
        if(event) message.remove("requestId");
        else message.addProperty("requestId",request);
        message.addProperty("sessionId",id);
        message.addProperty("seq",next);
        if(!message.has("code")) message.addProperty("code",200);
    }

    synchronized Outgoing outgoing(Attachment attachment,long after) throws InterruptedException {
        while(current==attachment&&ended.isEmpty()) {
            for(var frame:replay) if(frame.sequence()>after) {
                attempted=Math.max(attempted,frame.sequence());
                touch();
                return frame;
            }
            wait();
        }
        return null;
    }

    synchronized Accounts.User user() {
        if(!ended.isEmpty()) throw error(401,"E_SESSION_INVALID");
        return user;
    }

    synchronized boolean active() { return ended.isEmpty(); }

    synchronized void authenticate(Accounts.User identity,String request,JsonObject result) {
        if(!ended.isEmpty()) throw error(401,"E_SESSION_INVALID");
        if(user!=null) throw error(403,"E_ALREADY_LOGGED_IN");
        user=identity;
        cursor=0;
        reply(request,result);
        hookNotifications(identity.id());
        drainNotifications();
        touch();
    }

    synchronized void logout(String request) {
        if(!ended.isEmpty()) throw error(401,"E_SESSION_INVALID");
        revokeNotificationHook();
        user=null;
        cursor=0;
        reply(request,obj());
    }

    private void hookNotifications(String userId) {
        long generation=++eventGeneration;
        eventListener=queue.listen(userId,event->onEvent(generation,event));
    }

    private void revokeNotificationHook() {
        ++eventGeneration;
        if(eventListener!=null) eventListener.close();
        eventListener=null;
    }

    private synchronized void onEvent(long generation,EventQueue.Event event) {
        if(generation==eventGeneration&&event.delivery()!=EventQueue.Delivery.TRANSIENT) drainNotifications();
    }

    private void drainNotifications() {
        if(eventListener==null||!ended.isEmpty()) return;
        int free=EVENT_LIMIT-(int)replay.stream().filter(Outgoing::event).count();
        if(free<=0) return;
        for(var payload:database.notifications(user.id(),cursor,free)) {
            enqueue(null,Notifications.forDelivery(payload),true);
            cursor++;
        }
    }

    synchronized boolean enqueueNotification(JsonObject notification) {
        if(!ended.isEmpty()||replay.stream().filter(Outgoing::event).count()>=EVENT_LIMIT) return false;
        enqueue(null,notification,true);
        return true;
    }

    synchronized boolean reap() {
        if(ended.isEmpty()&&idle()) end("Expired");
        return !ended.isEmpty();
    }

    synchronized void shutdown() { if(ended.isEmpty()) end("Server stopped"); }

    private boolean idle() { return System.nanoTime()-lastActivity>=IDLE.toNanos(); }

    private void touch() {
        lastActivity=System.nanoTime();
        activity=now();
    }

    private void end(String reason) {
        ended=reason;
        revokeNotificationHook();
        if(current!=null) { closeAttachment(reason); current=null; }
        replay.clear();
        notifyAll();
    }

    private void closeAttachment(String reason) {
        current.connection().close(reason);
        try { current.socket().close(); } catch(IOException ignored) {}
    }

    synchronized State snapshot() {
        return new State(id,user==null?"":user.name(),user==null?"":user.id(),current==null?"":current.connection().id,
            lastConnection,ended.isEmpty()?(current==null?"Detached":user==null?"Guest":"Authenticated"):ended,
            created,activity,acknowledged,attempted,next,running,user==null?"":"Active",cursor,List.copyOf(replay));
    }
}
