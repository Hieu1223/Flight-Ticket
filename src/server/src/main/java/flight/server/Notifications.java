package flight.server;

import com.google.gson.JsonObject;

import static flight.server.Wire.*;

final class Notifications {
    private Notifications() {}

    static JsonObject message(String event, String title, String message) {
        return obj("title",title,"message",message);
    }

    static void store(JsonObject state, String userId, JsonObject notification) {
        items(state,"events").add(obj("userId",userId,"payload",forDelivery(notification)));
    }

    static void persist(Database database, EventQueue.Event event) {
        if(event.delivery()!=EventQueue.Delivery.NOTIFICATION || event.keys().isEmpty()) return;
        database.transact(state->{
            for(var userId:event.keys()) store(state,userId,event.payload());
            return null;
        });
    }

    static JsonObject flightChange(String flightId, JsonObject detail) {
        var payload=detail.deepCopy();
        payload.addProperty("event","FLIGHT_CHANGED");
        payload.addProperty("flightId",flightId);
        payload.addProperty("createdAt",now().toString());
        return forDelivery(payload);
    }

    static JsonObject forDelivery(JsonObject notification) {
        var payload=notification.deepCopy();
        String title=str(payload,"title");
        if(title.isBlank()) {
            title=str(payload,"event").equals("FLIGHT_CHANGED")?"Flight update":"Notification";
        }
        String message=str(payload,"message");
        if(message.isBlank()) {
            String status=str(payload,"changeType").equals("FLIGHT_DELAYED")?"DELAYED":str(payload,"status");
            String departure=str(payload,"departTime");
            String reason=str(payload,"reason");
            String flightId=str(payload,"flightId");
            StringBuilder text=new StringBuilder();
            if(!flightId.isEmpty()) text.append(flightId);
            if(!status.isEmpty()) {
                if(!text.isEmpty()) text.append(" · ");
                text.append(status);
            } else if(!flightId.isEmpty()) {
                text.append(" updated");
            }
            if(!departure.isEmpty()) {
                if(!text.isEmpty()) text.append(" · ");
                text.append("Departure ").append(departure);
            }
            if(!reason.isEmpty()) {
                if(!text.isEmpty()) text.append(" · ");
                text.append(reason);
            }
            message=text.toString();
        }
        String createdAt=str(payload,"createdAt");
        if(!createdAt.isEmpty()&&!message.contains(createdAt)) {
            message=message.isEmpty()?createdAt:message+" · "+createdAt;
        }
        return obj("title",title,"message",message);
    }
}
