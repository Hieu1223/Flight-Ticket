package flight.server;

import com.google.gson.*;
import java.io.*;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

final class Wire {
    static final int FRAME_LIMIT = 16_384;
    static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).serializeNulls().disableHtmlEscaping().create();
    private static final SecureRandom RANDOM = new SecureRandom();

    static JsonObject obj(Object... fields) {
        var result = new JsonObject();
        for (int i=0; i<fields.length; i+=2) result.add((String) fields[i], element(fields[i+1]));
        return result;
    }

    static JsonArray arr(Object... values) {
        var result = new JsonArray();
        for (var value : values) result.add(element(value));
        return result;
    }

    static JsonElement element(Object value) {
        return value instanceof JsonElement json ? json : JSON.toJsonTree(value);
    }

    static String str(JsonObject value, String key) {
        return value.has(key) && !value.get(key).isJsonNull() ? value.get(key).getAsString() : "";
    }

    static long num(JsonObject value, String key) {
        return value.has(key) ? value.get(key).getAsLong() : 0;
    }

    static JsonObject child(JsonObject value, String key) { return value.getAsJsonObject(key); }
    static JsonArray items(JsonObject value, String key) { return value.getAsJsonArray(key); }
    static List<JsonObject> rows(JsonObject value, String key) { return rows(items(value,key)); }
    static List<JsonObject> rows(JsonArray array) {
        var result = new ArrayList<JsonObject>();
        for (var value : array) result.add(value.getAsJsonObject());
        return result;
    }

    static List<JsonObject> entries(JsonObject value, String key) {
        return child(value,key).entrySet().stream().map(entry -> entry.getValue().getAsJsonObject()).toList();
    }

    static String text(JsonObject value, String key, int max) {
        var field = value.get(key);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isString()) throw invalid(key);
        var result = field.getAsString();
        if (result.isEmpty() || result.getBytes(StandardCharsets.UTF_8).length > max
            || result.chars().anyMatch(c -> c < 32 || c == 127)) throw invalid(key);
        return result;
    }

    static long number(JsonObject value, String key, long min, long max) {
        var field = value.get(key);
        if (field == null || !field.isJsonPrimitive() || !field.getAsJsonPrimitive().isNumber()) throw invalid(key);
        try {
            var digits = field.getAsString();
            if (!digits.matches("-?[0-9]+")) throw invalid(key);
            var result = Long.parseLong(digits);
            if (result < min || result > max) throw invalid(key);
            return result;
        } catch (NumberFormatException error) { throw invalid(key); }
    }

    static JsonObject object(JsonObject value, String key) {
        var field = value.get(key);
        if (field == null || !field.isJsonObject()) throw invalid(key);
        return field.getAsJsonObject();
    }

    static JsonArray array(JsonObject value, String key, int max) {
        var field = value.get(key);
        if (field == null || !field.isJsonArray() || field.getAsJsonArray().size() > max) throw invalid(key);
        return field.getAsJsonArray();
    }

    static String token(int length) {
        var raw = new byte[length];
        RANDOM.nextBytes(raw);
        return HexFormat.of().formatHex(raw);
    }

    static String env(String key,String fallback) {
        var value=System.getenv(key);
        if(value!=null&&!value.isEmpty()) return value;
        var setting=RuntimeConfig.VALUES.get(key);
        if(setting==null||setting.isJsonNull()) return fallback;
        if(!setting.isJsonPrimitive()) throw new IllegalArgumentException("Invalid server setting "+key);
        return setting.getAsString();
    }

    private static final class RuntimeConfig {
        static final Path DIRECTORY=directory();
        static final JsonObject VALUES=load();

        private static Path directory() {
            try {
                var location=Path.of(Wire.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                return Files.isDirectory(location)?location:location.getParent();
            } catch(URISyntaxException error) {
                throw new IllegalStateException("Cannot locate server executable",error);
            }
        }

        private static JsonObject load() {
            var path=DIRECTORY.resolve("server.config.json");
            if(Files.notExists(path)) return new JsonObject();
            try(var input=Files.newBufferedReader(path)) {
                var values=JSON.fromJson(input,JsonObject.class);
                if(values!=null) return values;
            } catch(IOException|JsonParseException ignored) {}
            throw new IllegalArgumentException("Cannot read JSON config: "+path);
        }
    }

    static Path configuredPath(String key,String fallback) {
        return RuntimeConfig.DIRECTORY.resolve(env(key,fallback)).normalize();
    }

    static int option(String key, int fallback, int minimum, int maximum) {
        return (int) number(obj(key, JsonParser.parseString(env(key,Integer.toString(fallback)))),key,minimum,maximum);
    }

    static boolean email(String value) {
        return value.matches("[a-zA-Z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-zA-Z0-9.-]+");
    }

    static boolean date(String value) {
        try { return value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") && LocalDate.parse(value).getYear() > 0; }
        catch (DateTimeException error) { return false; }
    }

    static Instant time(String value) {
        try {
            if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(Z|[+-][0-9]{2}:[0-9]{2})"))
                throw invalid("timestamp");
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeException error) { throw invalid("timestamp"); }
    }

    static Instant now() { return Instant.now().truncatedTo(ChronoUnit.SECONDS); }
    static int bytes(JsonElement json) { return JSON.toJson(json).getBytes(StandardCharsets.UTF_8).length; }

    static byte[] frame(JsonObject message) {
        var encoded = (JSON.toJson(message) + "\n").getBytes(StandardCharsets.UTF_8);
        if (encoded.length > FRAME_LIMIT) throw error(500,"E_RESPONSE_TOO_LARGE");
        return encoded;
    }

    static byte[] read(InputStream input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int i=0; i<FRAME_LIMIT; ++i) {
            int next=input.read();
            if (next<0 && i==0) return null;
            if (next<0) throw new EOFException("Incomplete frame");
            if (next=='\n') return bytes.toByteArray();
            bytes.write(next);
        }
        throw new IOException("Frame exceeds the size limit");
    }

    static String decode(byte[] frame) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(frame)).toString();
    }

    static JsonObject page(List<JsonObject> all,JsonObject request,String key) {
        return page(all,request,key,FRAME_LIMIT-512);
    }

    static JsonObject page(List<JsonObject> all,JsonObject request,String key,int budget) {
        return page(all,request,key,budget,java.util.function.UnaryOperator.identity());
    }

    static JsonObject page(List<JsonObject> all,JsonObject request,String key,int budget,
                           java.util.function.UnaryOperator<JsonObject> format) {
        int offset=request.has("offset")?(int)number(request,"offset",0,10_000_000):0;
        int limit=request.has("limit")?(int)number(request,"limit",1,50):20;
        var result=obj(key,arr(),"offset",offset,"limit",limit);
        var page=items(result,key);
        for (int i=offset; i<all.size() && page.size()<limit; ++i) {
            page.add(format.apply(all.get(i)));
            if (bytes(result)>budget) {
                if (page.size()==1) throw error(500,"E_RESPONSE_TOO_LARGE");
                page.remove(page.size()-1);
                break;
            }
        }
        return result;
    }

    static Failure invalid(String key) { return new Failure(400,"E_VALIDATION",key); }
    static Failure error(int code,String reason) { return new Failure(code,reason,""); }

    static final class Failure extends RuntimeException {
        final int code;
        final String reason;
        final String field;

        Failure(int code,String reason,String field) {
            super(reason);
            this.code=code;
            this.reason=reason;
            this.field=field;
        }

        JsonObject reply() {
            var reply=obj("code",code,"error",reason);
            if (!field.isEmpty()) reply.addProperty("field",field);
            return reply;
        }
    }

    private Wire() {}
}
