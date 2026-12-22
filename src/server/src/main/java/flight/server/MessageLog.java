package flight.server;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static flight.server.Wire.*;

final class MessageLog implements AutoCloseable {
    private record Index(long offset,int bytes) {}
    record Page(int total,int offset,List<JsonObject> entries) {}

    private final FileChannel file;
    private final Map<String,List<Index>> history=new HashMap<>();
    private long position;

    MessageLog(Path path) throws IOException {
        file=FileChannel.open(path,StandardOpenOption.CREATE,StandardOpenOption.READ,StandardOpenOption.WRITE);
        file.position(file.size());
        position=file.position();
    }

    synchronized void record(String connection,String direction,JsonObject message,boolean replayed) {
        if(message.has("password")) {
            message=message.deepCopy();
            message.remove("password");
        }
        var entry=obj("time",Instant.now().truncatedTo(ChronoUnit.MILLIS).toString(),"connectionId",connection,"direction",direction,"message",message);
        if(replayed) entry.addProperty("replay",true);
        var line=JSON.toJson(entry);
        var data=ByteBuffer.wrap((line+"\n").getBytes(StandardCharsets.UTF_8));
        if(connection!=null) {
            history.computeIfAbsent(connection,id->new ArrayList<>()).add(new Index(position,data.remaining()));
        }
        position+=data.remaining();
        try {
            while(data.hasRemaining()) file.write(data);
        } catch(IOException error) {
            fileRecordFailed(connection,error);
        }
        System.out.println(line);
    }

    private void fileRecordFailed(String connection,IOException error) {
        var records=history.get(connection);
        if(records!=null&&!records.isEmpty()) records.remove(records.size()-1);
        try { position=file.position(); } catch(IOException ignored) {}
        System.err.println(error.getMessage());
    }

    Page page(String connection,int offset,int limit) throws IOException {
        List<Index> indexes;
        int total;
        int start;
        synchronized(this) {
            var entries=history.getOrDefault(connection,List.of());
            total=entries.size();
            start=offset<0?Math.max(0,total-limit):Math.min(offset,total);
            indexes=List.copyOf(entries.subList(start,Math.min(start+limit,total)));
        }
        var result=new ArrayList<JsonObject>();
        for(var index:indexes) {
            var data=ByteBuffer.allocate(index.bytes());
            while(data.hasRemaining()) {
                if(file.read(data,index.offset()+data.position())<0) throw new EOFException();
            }
            result.add(JsonParser.parseString(new String(data.array(),StandardCharsets.UTF_8)).getAsJsonObject());
        }
        return new Page(total,start,List.copyOf(result));
    }

    @Override public synchronized void close() throws IOException { file.close(); }
}
