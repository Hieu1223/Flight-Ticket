package flight.server;

import com.google.gson.JsonObject;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;

import static flight.server.Wire.*;

final class MonthlySchedule {
    private static final DateTimeFormatter STAMP=DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ssXXX");
    private static final List<Route> ROUTES=List.of(
        new Route("HAN","SGN","VN","VJ",130,1_430_000),
        new Route("HAN","DAD","VN","VJ",85,1_060_000),
        new Route("DAD","SGN","VN","VJ",95,1_140_000),
        new Route("HAN","NRT","VN","NH",280,5_900_000),
        new Route("SGN","NRT","VN","JL",350,6_450_000),
        new Route("HAN","HKG","VN","CX",115,3_150_000),
        new Route("SGN","BKK","VN","TG",95,2_850_000),
        new Route("SGN","SIN","VN","SQ",120,3_180_000),
        new Route("HKG","NRT","CX","NH",245,5_860_000),
        new Route("HKG","SIN","CX","SQ",240,4_920_000),
        new Route("NRT","LAX","NH","JL",615,15_980_000),
        new Route("SIN","LAX","SQ","UA",940,20_640_000));
    private record Route(String first,String second,String early,String late,int minutes,long fare) {}
    private record Service(String origin,String destination,String airline,int number,LocalTime departure,int minutes,long fare) {}
    private record Key(String flightNumber,String operatingDate) {}

    private MonthlySchedule() {}

    static void populateUpcoming(Database database,YearMonth month) {
        database.transact(state->{
            populate(state,month);
            populate(state,month.plusMonths(1));
            return null;
        });
    }

    static int populate(Database database,YearMonth month) {
        return database.transact(state->populate(state,month));
    }

    private static int populate(JsonObject state,YearMonth month) {
        ensureReferenceData(state);
        var flights=child(state,"flights");
        var existing=new HashSet<Key>();
        for(var flight:entries(state,"flights")) existing.add(new Key(str(flight,"flightNumber"),str(flight,"operatingDate")));
        int added=0;
        Instant current=now();
        for(int day=1;day<=month.lengthOfMonth();day++) {
            LocalDate date=month.atDay(day);
            for(int index=0;index<ROUTES.size();index++) {
                var route=ROUTES.get(index);
                int base=8100+index*4;
                for(var service:services(route,base)) {
                    String code=service.airline()+service.number();
                    if(!existing.add(new Key(code,date.toString()))) continue;
                    var flight=flight(service,date,code,current);
                    Catalog.validate(state,flight);
                    flights.add(str(flight,"flightId"),flight);
                    ++added;
                }
            }
        }
        return added;
    }

    private static void ensureReferenceData(JsonObject state) {
        if(!state.has("airports")) state.add("airports",obj());
        var airports=child(state,"airports");
        if(airports.isEmpty()) {
            for(var row:List.of(
                obj("iataCode","BKK","name","Suvarnabhumi Airport","city","Bangkok","country","Thailand"),
                obj("iataCode","DAD","name","Da Nang International Airport","city","Da Nang","country","Vietnam"),
                obj("iataCode","HAN","name","Noi Bai International Airport","city","Hanoi","country","Vietnam"),
                obj("iataCode","HKG","name","Hong Kong International Airport","city","Hong Kong","country","China"),
                obj("iataCode","LAX","name","Los Angeles International Airport","city","Los Angeles","country","United States"),
                obj("iataCode","NRT","name","Narita International Airport","city","Tokyo","country","Japan"),
                obj("iataCode","SGN","name","Tan Son Nhat International Airport","city","Ho Chi Minh City","country","Vietnam"),
                obj("iataCode","SIN","name","Singapore Changi Airport","city","Singapore","country","Singapore")))
                airports.add(str(row,"iataCode"),row);
        }
        if(!state.has("airlines")) state.add("airlines",obj());
        var airlines=child(state,"airlines");
        if(airlines.isEmpty()) {
            for(var row:List.of(
                obj("code","VN","name","Vietnam Airlines"),
                obj("code","VJ","name","Vietjet Air"),
                obj("code","QH","name","Bamboo Airways"),
                obj("code","NH","name","ANA"),
                obj("code","JL","name","Japan Airlines"),
                obj("code","CX","name","Cathay Pacific"),
                obj("code","TG","name","Thai Airways"),
                obj("code","SQ","name","Singapore Airlines"),
                obj("code","UA","name","United Airlines")))
                airlines.add(str(row,"code"),row);
        }
    }

    private static List<Service> services(Route route,int base) {
        return List.of(
            new Service(route.first(),route.second(),route.early(),base,LocalTime.of(8,20),route.minutes(),route.fare()),
            new Service(route.first(),route.second(),route.late(),base+1,LocalTime.of(20,45),route.minutes()+15,route.fare()+240_000),
            new Service(route.second(),route.first(),route.early(),base+2,LocalTime.of(10,10),route.minutes()+20,route.fare()+90_000),
            new Service(route.second(),route.first(),route.late(),base+3,LocalTime.of(21,35),route.minutes()+30,route.fare()+310_000));
    }

    private static JsonObject flight(Service service,LocalDate date,String code,Instant current) {
        var departure=date.atTime(service.departure()).atZone(zone(service.origin()));
        var arrival=departure.plusMinutes(service.minutes()).withZoneSameInstant(zone(service.destination()));
        String status=departure.toInstant().isAfter(current)?"SCHEDULED":
            arrival.toInstant().isAfter(current)?"DEPARTED":"LANDED";
        String from=service.origin(),to=service.destination();
        long fare=service.fare()+((date.getDayOfMonth()+service.number())%7)*70_000L;
        int economy=service.minutes()>600?198:132;
        var fares=arr(obj("origin",from,"destination",to,"classType","ECONOMY","seatCount",economy,"price",fare),
            obj("origin",from,"destination",to,"classType","BUSINESS","seatCount",24,"price",fare*23/10));
        return obj("flightId","FL-"+code+"-"+date,"flightNumber",code,"airline",service.airline(),"operatingDate",date.toString(),
            "status",status,"legs",arr(obj("position",1,"origin",from,"destination",to,"departTime",STAMP.format(departure),
                "arriveTime",STAMP.format(arrival))),"segmentFares",fares,
            "baggageOptions",arr(obj("weightKg",20,"price",420_000),obj("weightKg",30,"price",620_000)),
            "extraServiceOptions",arr(obj("code","MEAL","name","Meal selection","price",160_000)));
    }

    private static ZoneId zone(String airport) {
        return ZoneId.of(switch(airport) {
            case "HAN","SGN","DAD" -> "Asia/Ho_Chi_Minh";
            case "BKK" -> "Asia/Bangkok";
            case "HKG" -> "Asia/Hong_Kong";
            case "NRT" -> "Asia/Tokyo";
            case "SIN" -> "Asia/Singapore";
            case "LAX" -> "America/Los_Angeles";
            default -> throw new IllegalArgumentException(airport);
        });
    }
}
