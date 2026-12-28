package flight.server;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import static flight.server.Wire.*;

final class Database implements AutoCloseable {
    private final java.sql.Connection connection;
    private JsonObject state;
    private final Map<String,List<JsonObject>> notifications=new HashMap<>();

    Database(String path) throws SQLException {
        connection=DriverManager.getConnection("jdbc:sqlite:"+path);
        try {
            try(var statement=connection.createStatement()) {
                statement.execute("PRAGMA busy_timeout=5000");
                statement.execute("PRAGMA journal_mode=WAL");
                statement.execute("PRAGMA synchronous=FULL");
                statement.execute("CREATE TABLE IF NOT EXISTS store (id INTEGER PRIMARY KEY CHECK(id=1), body TEXT NOT NULL)");
                try(var results=statement.executeQuery("SELECT body FROM store WHERE id=1")) {
                    if(results.next()) state=JsonParser.parseString(results.getString(1)).getAsJsonObject();
                }
            }
            if(state==null) {
                state=obj("users",obj(),"airports",obj(),"airlines",obj(),"flights",obj(),"bookings",obj(),"tickets",obj(),"transactions",arr(),"events",arr(),
                    "outcomes",obj(),"sold",obj(),"delivery",arr(),"nextTicket",7380000000001L);
                save(state);
            } else {
                boolean migrated=false;
                if(!state.has("airports")) { state.add("airports",obj()); migrated=true; }
                if(!state.has("airlines")) { state.add("airlines",obj()); migrated=true; }
                if(!state.has("tickets")) { state.add("tickets",obj()); migrated=true; }
                if(migrated) save(state);
            }
            indexNotifications(0);
        } catch(SQLException|RuntimeException error) {
            connection.close();
            throw error;
        }
    }

    private void save(JsonObject next) throws SQLException {
        try(var statement=connection.prepareStatement("INSERT INTO store(id,body) VALUES(1,?) ON CONFLICT(id) DO UPDATE SET body=excluded.body")) {
            statement.setString(1,JSON.toJson(next));
            statement.executeUpdate();
        }
    }

    synchronized JsonObject read() { return state.deepCopy(); }

    synchronized <T> T transact(Function<JsonObject,T> work) {
        var next=state.deepCopy();
        var result=work.apply(next);
        if (!next.equals(state)) {
            int oldEvents=items(state,"events").size();
            int oldDeliveries=items(state,"delivery").size();
            try { save(next); }
            catch(SQLException error) { throw new IllegalStateException("Database write failed",error); }
            state=next;
            if (oldEvents!=items(state,"events").size()) {
                indexNotifications(oldEvents);
            }
            if(oldEvents!=items(state,"events").size() || oldDeliveries!=items(state,"delivery").size()) notifyAll();
        }
        return result;
    }

    synchronized int eventCount() { return items(state,"events").size(); }

    record DeliveryBatch(int total, List<JsonObject> pending) {}

    synchronized DeliveryBatch pendingDeliveries() {
        var entries=rows(state,"delivery");
        return new DeliveryBatch(entries.size(),entries.stream()
            .filter(entry->str(entry,"status").equals("PENDING")).map(JsonObject::deepCopy).toList());
    }

    synchronized void awaitDelivery(int previousTotal, long waitMillis) throws InterruptedException {
        if(items(state,"delivery").size()==previousTotal) wait(waitMillis);
    }

    private void indexNotifications(int start) {
        var events=items(state,"events");
        for(int i=start;i<events.size();i++) {
            var row=events.get(i).getAsJsonObject();
            notifications.computeIfAbsent(str(row,"userId"),ignored->new ArrayList<>()).add(child(row,"payload"));
        }
    }

    synchronized List<JsonObject> notifications(String userId,int offset,int limit) {
        var history=notifications.getOrDefault(userId,List.of());
        int start=Math.min(offset,history.size());
        return List.copyOf(history.subList(start,Math.min(start+limit,history.size())));
    }

    synchronized JsonObject notificationHistory(String userId,JsonObject request) {
        var history=notifications.getOrDefault(userId,List.of());
        var result=page(history,request,"notifications",FRAME_LIMIT-512,Notifications::forDelivery);
        int count=items(result,"notifications").size();
        long next=num(result,"offset")+count;
        result.addProperty("total",history.size());
        result.add("nextOffset",element(count>0&&next<history.size()?next:null));
        return result;
    }

    synchronized List<JsonObject> events(int offset,int limit) {
        var source=items(state,"events");
        var page=new ArrayList<JsonObject>();
        for(int i=offset;i<source.size() && page.size()<limit;++i)
            page.add(source.get(i).getAsJsonObject().deepCopy());
        return page;
    }

    synchronized void awaitEvents(int cursor) throws InterruptedException {
        if (eventCount()==cursor) wait(200);
    }

    @Override public synchronized void close() throws SQLException { connection.close(); }
}
