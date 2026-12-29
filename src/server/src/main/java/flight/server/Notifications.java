package flight.server;

import com.google.gson.JsonObject;

import static flight.server.Wire.*;

final class Notifications {
    private Notifications() {}

    static JsonObject message(String event, String title, String message) {
        return obj("event",event,"title",title,"message",message,"createdAt",now().toString());
    }

    static void store(JsonObject state, String userId, JsonObject notification) {
        items(state,"events").add(obj("userId",userId,"payload",notification));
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
        boolean isFlightChange=str(payload,"event").equals("FLIGHT_CHANGED")
            ||(!payload.has("event")&&"Flight update".equals(str(payload,"title")));
        if(!isFlightChange) return payload;
        String title=payload.has("title")?str(payload,"title"):"Flight update";
        String message;
        if(payload.has("message")) {
            message=str(payload,"message");
        } else {
            String status=str(payload,"status");
            String departure=str(payload,"departTime");
            String reason=str(payload,"reason");
            message=str(payload,"flightId")+(status.isEmpty()?" updated":" · "+status);
            if(!departure.isEmpty()) message+=" · Departure "+departure;
            if(!reason.isEmpty()) message+=" · "+reason;
        }
        String createdAt=payload.has("createdAt")?str(payload,"createdAt"):now().toString();
        return obj("event","FLIGHT_CHANGED","title",title,"message",message,"createdAt",createdAt);
    }
}
