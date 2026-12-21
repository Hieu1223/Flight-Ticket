package flight.server;

import com.google.gson.*;
import java.io.*;
import java.net.*;
import java.nio.charset.CharacterCodingException;
import java.util.HexFormat;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Executor;

import static flight.server.Wire.*;

final class Connection implements Runnable {
    private final Socket socket;
    private final SessionRegistry sessions;
    private final ConnectionRegistry.Entry info;
    private final CommandMux mux;
    private final MessageLog log;
    private final Executor workers;

    Connection(Socket socket,SessionRegistry sessions,ConnectionRegistry.Entry info,CommandMux mux,MessageLog log,Executor workers) {
        this.socket=socket;
        this.sessions=sessions;
        this.info=info;
        this.mux=mux;
        this.log=log;
        this.workers=workers;
    }

    @Override public void run() {
        Session.Attachment attachment=new Session.Attachment(socket,info);
        Session session=null;
        String reason="Handshake rejected";
        boolean clean=false;
        Thread writer=null;
        log.record(info.id,"OPEN",obj("peer",info.peer),false);
        try {
            socket.setSoTimeout(15_000);
            socket.setTcpNoDelay(true);
            socket.setKeepAlive(true);
            var input=new BufferedInputStream(socket.getInputStream());
            var output=socket.getOutputStream();
            JsonObject hello=receive(input);
            if(hello==null) { reason="Orderly close"; return; }
            if(hello==INVALID) return;
            var id=text(hello,"requestId",80);
            SessionRegistry.Bound bound;
            try {
                if(!text(hello,"type",40).equals("CONNECT")) throw error(401,"E_SESSION_INVALID");
                bound=sessions.connect(hello,attachment);
            } catch(Failure failure) {
                var response=failure.reply();
                response.addProperty("requestId",id);
                response.add("sessionId",JsonNull.INSTANCE);
                send(output,response,frame(response),false);
                return;
            }
            session=bound.session();
            var reply=obj("requestId",id,"sessionId",session.id,"code",200,"maxOutstandingCommands",Session.COMMAND_LIMIT);
            send(output,reply,frame(reply),false);
            socket.setSoTimeout(0);
            var established=session;
            long ack=num(hello,"lastProcessedSeq");
            writer=new Thread(()->write(established,attachment,output,ack,bound.replayThrough()),"writer-"+info.id);
            writer.start();
            reason="Transport interrupted";
            for(;;) {
                var request=receive(input);
                if(request==null) {
                    clean=true;
                    reason="Orderly close";
                    break;
                }
                if(request==INVALID) continue;
                if(!dispatch(request,established,attachment)) break;
            }
        } catch(IOException failure) {
            reason=failure.getMessage()==null?"Transport interrupted":failure.getMessage();
            log.record(info.id,"ERROR",obj("error",reason),false);
        } catch(Failure failure) {
            reason=failure.reason;
            log.record(info.id,"ERROR",failure.reply(),false);
        } finally {
            if(session!=null) {
                var detached=session.detach(attachment,clean);
                if(clean || !detached.equals("Transport interrupted")) reason=detached;
            }
            info.close(reason);
            close();
            if(writer!=null) {
                writer.interrupt();
                try { writer.join(); } catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
            log.record(info.id,"CLOSE",obj("reason",info.snapshot().reason()),false);
        }
    }

    private static final JsonObject INVALID=new JsonObject();

    private JsonObject receive(InputStream input) throws IOException {
        byte[] raw=read(input);
        if(raw==null) return null;
        info.received();
        String decoded;
        try { decoded=decode(raw); }
        catch(CharacterCodingException malformed) {
            log.record(info.id,"RECEIVE",obj("error","INVALID_JSON","rawHex",HexFormat.of().formatHex(raw)),false);
            return INVALID;
        }
        try {
            var parsed=JSON.fromJson(decoded,JsonElement.class);
            if(parsed!=null&&parsed.isJsonObject()) {
                var message=parsed.getAsJsonObject();
                log.record(info.id,"RECEIVE",message,false);
                return message;
            }
        } catch(JsonParseException ignored) {}
        log.record(info.id,"RECEIVE",obj("error","INVALID_JSON","raw",decoded),false);
        return INVALID;
    }

    private boolean dispatch(JsonObject request,Session session,Session.Attachment attachment) {
        String key="";
        String command="";
        boolean admitted=false;
        try {
            key=text(request,"requestId",80);
            command=text(request,"type",40);
            if(!session.id.equals(text(request,"sessionId",80))) throw error(401,"E_SESSION_INVALID");
            long ack=number(request,"lastProcessedSeq",0,Long.MAX_VALUE);
            if(!session.acknowledge(attachment,ack)) return false;
            if(command.equals("KEEPALIVE")) return true;
            admitted=session.admit(attachment);
            if(!admitted) return false;
            switch(command) {
                case "CONNECT" -> throw invalid("type");
                case "NOTIFICATION_SUB" -> session.subscribe(key);
                default -> submit(session,key,command,request);
            }
        } catch(Failure failure) {
            if(!key.isEmpty()) {
                if(!admitted&&!session.admit(attachment)) return false;
                session.reply(key,failed(command,failure));
            }
        }
        return true;
    }

    private void submit(Session session,String id,String command,JsonObject request) {
        try {
            workers.execute(()->{
                JsonObject response;
                try { response=mux.dispatch(command,request,session); }
                catch(Failure failure) { response=failed(command,failure); }
                catch(IllegalStateException|IllegalArgumentException malformed) {
                    if(malformed.getCause()==null) response=failed(command,error(400,"E_VALIDATION"));
                    else {
                        log.record(info.id,"ERROR",obj("requestId",id,"error",malformed.toString()),false);
                        response=failed(command,error(500,"E_INTERNAL"));
                    }
                } catch(RuntimeException failure) {
                    log.record(info.id,"ERROR",obj("requestId",id,"error",failure.toString()),false);
                    response=failed(command,error(500,"E_INTERNAL"));
                }
                session.reply(id,response);
            });
        } catch(RejectedExecutionException busy) {
            session.reply(id,failed(command,error(503,"E_BUSY")));
        }
    }

    private static JsonObject failed(String command,Failure error) {
        var response=error.reply();
        if(command.equals("RESERVE_BOOKING")) response.addProperty("status","FAILED");
        return response;
    }

    private void write(Session session,Session.Attachment attachment,OutputStream output,long after,long replayThrough) {
        try {
            for(;;) {
                var outgoing=session.outgoing(attachment,after);
                if(outgoing==null) return;
                send(output,outgoing.message(),outgoing.frame(),outgoing.sequence()<=replayThrough);
                after=outgoing.sequence();
            }
        } catch(IOException failure) {
            var reason=session.detach(attachment,false);
            info.close(reason);
            close();
        } catch(InterruptedException stop) { Thread.currentThread().interrupt(); }
    }

    private void send(OutputStream output,JsonObject message,byte[] frame,boolean replay) throws IOException {
        output.write(frame);
        info.sent(num(message,"seq"));
        log.record(info.id,"SEND",message,replay);
    }

    void close() { try { socket.close(); } catch(IOException ignored) {} }
}
