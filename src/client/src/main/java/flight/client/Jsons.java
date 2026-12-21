package flight.client;

import com.google.gson.*;
import java.util.*;

final class Jsons {
    private static final Gson GSON = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private Jsons() {}

    static JsonObject obj(Object... pairs) {
        JsonObject result = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2)
            result.add((String) pairs[i], value(pairs[i + 1]));
        return result;
    }

    static JsonArray arr(Object... members) {
        JsonArray result = new JsonArray();
        for (Object member : members) result.add(value(member));
        return result;
    }

    private static JsonElement value(Object value) {
        return value instanceof JsonElement node ? node : GSON.toJsonTree(value);
    }

    static JsonObject child(JsonObject value, String key) {
        return value.getAsJsonObject(key);
    }

    static List<JsonObject> rows(JsonObject value, String key) {
        List<JsonObject> result = new ArrayList<>();
        if (value.has(key) && value.get(key).isJsonArray())
            for (var row : value.getAsJsonArray(key)) result.add(row.getAsJsonObject());
        return result;
    }

    static String str(JsonObject value, String key) {
        var member = value.get(key);
        return member == null || member.isJsonNull() ? "" : member.getAsString();
    }

    static long num(JsonObject value, String key) {
        var member = value.get(key);
        return member == null || member.isJsonNull() ? 0 : member.getAsLong();
    }

    static String vnd(long amount) {
        return String.format(Locale.US, "%,d VND", amount);
    }

    static String route(JsonObject value) {
        return str(value, "origin") + " → " + str(value, "destination");
    }

    static String upper(String value) {
        return value.strip().toUpperCase(Locale.ROOT);
    }

    static String encode(JsonObject value) {
        return GSON.toJson(value);
    }
}
