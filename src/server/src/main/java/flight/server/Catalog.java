package flight.server;

import com.google.gson.*;
import java.time.*;
import java.util.*;

import static flight.server.Wire.*;

final class Catalog {
    private static final Map<String,String> CABINS=Map.of("ECONOMY","Economy","BUSINESS","Business","FIRST","First");
    private static final Set<String> STATUSES=Set.of("SCHEDULED","BOARDING","DEPARTED","LANDED","CANCELLED");

    record Choice(String id,String cabin,String airline,int first,int last,JsonObject flight,JsonObject fare,
                  JsonObject snapshot,long available,List<String> seats) {}
    private final Database database;

    Catalog(Database database) { this.database=database; }

    JsonObject airports(JsonObject request) {
        var list=new ArrayList<>(entries(database.read(),"airports"));
        list.sort(Comparator.comparing(row->str(row,"iataCode")));
        return page(list,request,"airports");
    }

    JsonObject airlines(JsonObject request) {
        var state=database.read();
        var codes=new TreeSet<String>();
        var airlines=state.has("airlines")?child(state,"airlines"):obj();
        var notes=state.has("airlineNotes")?child(state,"airlineNotes"):obj();
        airlines.keySet().forEach(codes::add);
        notes.keySet().forEach(codes::add);
        for(var flight:entries(state,"flights")) {
            var code=str(flight,"airline");
            if(!code.isEmpty()) codes.add(code);
        }
        var list=new ArrayList<JsonObject>();
        for(var code:codes) {
            var row=airlines.has(code)?child(airlines,code).deepCopy():obj("code",code);
            if(!row.has("code")) row.addProperty("code",code);
            row.add("note",notes.has(code)?notes.get(code):JsonNull.INSTANCE);
            list.add(row);
        }
        return page(list,request,"airlines");
    }

    private static boolean airport(JsonObject state,String code) {
        return state.has("airports")&&child(state,"airports").has(code);
    }

    static JsonObject flight(JsonObject state,String id) {
        var result=child(child(state,"flights"),id);
        if(result==null) throw error(404,"E_FLIGHT_NOT_FOUND");
        return result;
    }

    private static JsonObject route(JsonObject flight,JsonObject first,JsonObject last) {
        return obj("flightId",flight.get("flightId"),"flightNumber",flight.get("flightNumber"),"airline",flight.get("airline"),
            "origin",first.get("origin"),"destination",last.get("destination"),"departTime",first.get("departTime"),"arriveTime",last.get("arriveTime"));
    }

    static void validate(JsonObject state,JsonObject flight) {
        var airline=text(flight,"airline",3);
        var code=text(flight,"flightNumber",12);
        var date=text(flight,"operatingDate",10);
        if(airline.length()<2||!code.startsWith(airline)||!date(date)) throw invalid("flightNumber");
        if(!STATUSES.contains(text(flight,"status",16))) throw invalid("status");
        var legs=rows(array(flight,"legs",12));
        if(legs.isEmpty()) throw invalid("legs");
        var cleanLegs=arr();
        for(int i=0;i<legs.size();i++) {
            var leg=legs.get(i);
            var from=text(leg,"origin",3);
            var to=text(leg,"destination",3);
            var departure=text(leg,"departTime",25);
            var arrival=text(leg,"arriveTime",25);
            if(!airport(state,from)||!airport(state,to)||from.equals(to)||number(leg,"position",1,12)!=i+1||!time(departure).isBefore(time(arrival))
                ||i==0&&!departure.startsWith(date)
                ||i>0&&(!str(legs.get(i-1),"destination").equals(from)||time(str(legs.get(i-1),"arriveTime")).isAfter(time(departure))))
                throw error(400,"E_INVALID_ITINERARY");
            cleanLegs.add(obj("position",i+1,"origin",from,"destination",to,"departTime",departure,"arriveTime",arrival));
        }
        var fares=rows(array(flight,"segmentFares",72));
        if(fares.isEmpty()) throw invalid("segmentFares");
        var keys=new HashSet<List<String>>();
        var cleanFares=arr();
        for(var fare:fares) {
            var from=text(fare,"origin",3);
            var to=text(fare,"destination",3);
            var cabin=text(fare,"classType",12);
            boolean segment=false;
            for(int i=0;i<legs.size();i++) for(int j=i;j<legs.size();j++)
                if(from.equals(str(legs.get(i),"origin"))&&to.equals(str(legs.get(j),"destination"))) segment=true;
            if(!segment||!CABINS.containsKey(cabin)||!keys.add(List.of(from,to,cabin))) throw invalid("segmentFares");
            cleanFares.add(obj("origin",from,"destination",to,"classType",cabin,"seatCount",number(fare,"seatCount",0,1000),
                "price",number(fare,"price",0,1_000_000_000)));
        }
        var bags=arr();
        var weights=new HashSet<Long>();
        for(var bag:rows(array(flight,"baggageOptions",16))) {
            long weight=number(bag,"weightKg",1,100);
            if(!weights.add(weight)) throw invalid("baggageOptions");
            bags.add(obj("weightKg",weight,"price",number(bag,"price",0,1_000_000_000)));
        }
        var extras=arr();
        var codes=new HashSet<String>();
        for(var option:rows(array(flight,"extraServiceOptions",16))) {
            var extraCode=text(option,"code",32);
            if(!codes.add(extraCode)) throw invalid("extraServiceOptions");
            extras.add(obj("code",extraCode,"name",text(option,"name",100),"price",number(option,"price",0,1_000_000_000)));
        }
        flight.add("legs",cleanLegs);
        flight.add("segmentFares",cleanFares);
        flight.add("baggageOptions",bags);
        flight.add("extraServiceOptions",extras);
    }

    static Choice resolve(JsonObject state,JsonObject pick,boolean sale) {
        String id=text(pick,"flightId",80), cabin=text(pick,"classType",12);
        var flight=flight(state,id);
        var legs=rows(flight,"legs");
        int first=(int)number(pick,"startLeg",1,legs.size()),last=(int)number(pick,"endLeg",first,legs.size());
        var start=legs.get(first-1);
        var end=legs.get(last-1);
        var airline=str(flight,"airline");
        if(pick.has("airline")&&!airline.equals(str(pick,"airline"))) throw error(400,"E_INVALID_ITINERARY");
        if(sale&&(!sellable(flight)||!time(str(start,"departTime")).isAfter(now()))) throw error(409,"E_SOLD_OUT");
        var fare=rows(flight,"segmentFares").stream().filter(row->str(start,"origin").equals(str(row,"origin"))
            &&str(end,"destination").equals(str(row,"destination"))&&cabin.equals(str(row,"classType"))).findFirst()
            .orElseThrow(()->error(409,"E_SOLD_OUT"));
        long capacity=num(fare,"seatCount"), available=capacity;
        var seats=new ArrayList<String>();
        for(int i=first;i<=last;i++) {
            var key=id+"/"+cabin+"/"+i;
            available=Math.min(available,capacity-num(child(state,"sold"),key));
            seats.add(key);
        }
        var snapshot=route(flight,start,end);
        snapshot.addProperty("classType",cabin);
        snapshot.add("unitPrice",fare.get("price"));
        snapshot.addProperty("status","CONFIRMED");
        return new Choice(id,cabin,airline,first,last,flight,fare,snapshot,Math.max(0,available),seats);
    }

    private static boolean sellable(JsonObject flight) {
        return Set.of("SCHEDULED","BOARDING").contains(str(flight,"status"));
    }

    private static JsonObject summary(JsonObject state,JsonObject flight,boolean detail) {
        var legs=rows(flight,"legs");
        var result=route(flight,legs.get(0),legs.get(legs.size()-1));
        var classes=arr();
        for(var cabin:List.of("BUSINESS","ECONOMY","FIRST")) {
            try {
                var choice=resolve(state,obj("flightId",flight.get("flightId"),"startLeg",1,"endLeg",legs.size(),"classType",cabin),false);
                classes.add(obj("classType",cabin,"seatCount",choice.available(),"price",choice.fare().get("price")));
            } catch(Failure error) { if(!error.reason.equals("E_SOLD_OUT")) throw error; }
        }
        result.add("classes",classes);
        if(detail) {
            for(var field:List.of("operatingDate","status","legs","baggageOptions","extraServiceOptions")) result.add(field,flight.get(field));
            var notes=child(state,"airlineNotes");
            var airline=str(flight,"airline");
            result.add("airlineNote",notes!=null&&notes.has(airline)?notes.get(airline):flight.get("airlineNote"));
        }
        return result;
    }

    private static List<JsonObject> matches(JsonObject state,JsonObject filter) {
        var from=text(filter,"origin",3);
        var to=text(filter,"destination",3);
        var date=filter.has("departDate")?text(filter,"departDate",10):"";
        var airline=filter.has("airline")?text(filter,"airline",3):"";
        if(!airport(state,from)||!airport(state,to)||from.equals(to)||!date.isEmpty()&&!date(date)) throw invalid("filter");
        var result=new ArrayList<JsonObject>();
        for(var flight:entries(state,"flights")) {
            if(!sellable(flight)||!airline.isEmpty()&&!airline.equals(str(flight,"airline"))) continue;
            var legs=rows(flight,"legs");
            var first=legs.get(0);
            var departure=str(first,"departTime");
            if(from.equals(str(first,"origin"))&&to.equals(str(legs.get(legs.size()-1),"destination"))
                    &&departure.startsWith(date)&&time(departure).isAfter(now())) result.add(flight);
        }
        result.sort(Comparator.comparing((JsonObject f)->time(str(rows(f,"legs").get(0),"departTime"))).thenComparing(f->str(f,"flightId")));
        return result;
    }

    JsonObject listFlights(JsonObject request) {
        String date=request.has("operatingDate")?text(request,"operatingDate",10):"";
        String flightNumber=request.has("flightNumber")?text(request,"flightNumber",12).toUpperCase(Locale.ROOT):"";
        String airline=request.has("airline")?text(request,"airline",3).toUpperCase(Locale.ROOT):"";
        if(!date.isEmpty()&&!date(date)) throw invalid("operatingDate");
        var flights=entries(database.read(),"flights").stream()
            .filter(flight->date.isEmpty()||date.equals(str(flight,"operatingDate")))
            .filter(flight->airline.isEmpty()||airline.equals(str(flight,"airline").toUpperCase(Locale.ROOT)))
            .filter(flight->flightNumber.isEmpty()||str(flight,"flightNumber").toUpperCase(Locale.ROOT).contains(flightNumber))
            .map(flight->{
                var legs=rows(flight,"legs");
                var row=route(flight,legs.getFirst(),legs.getLast());
                row.add("status",flight.get("status"));
                row.add("operatingDate",flight.get("operatingDate"));
                return row;
            })
            .sorted(Comparator.comparing((JsonObject row)->time(str(row,"departTime")))
                .thenComparing(row->str(row,"flightId")))
            .toList();
        var reply=page(flights,request,"flights");
        reply.addProperty("total",flights.size());
        return reply;
    }

    JsonObject search(JsonObject request) {
        var filter=object(request,"filter");
        var state=database.read();
        var previews=matches(state,filter).stream().map(flight->summary(state,flight,false)).toList();
        return page(previews,request,"flights");
    }

    JsonObject stats(JsonObject request) {
        var state=database.read();
        var flights=matches(state,object(request,"filter"));
        var mode=text(request,"sampling",10);
        if(!Set.of("MIN","MAX","AVERAGE").contains(mode)) throw invalid("sampling");
        var metrics=request.has("metrics")?array(request,"metrics",3):arr("FARE","DURATION","STOPS");
        var result=arr();
        for(var metric:metrics) switch(metric.getAsString()) {
            case "FARE" -> {
                for(var cabin:List.of("BUSINESS","ECONOMY","FIRST")) {
                    var values=new ArrayList<Double>();
                    for(var flight:flights)
                        for(var fare:rows(summary(state,flight,false),"classes"))
                            if(cabin.equals(str(fare,"classType"))) values.add((double)num(fare,"price"));
                    statistic(result,mode,"FARE",cabin,values);
                }
            }
            case "DURATION","STOPS" -> {
                var values=new ArrayList<Double>();
                for(var flight:flights) {
                    var legs=rows(flight,"legs");
                    values.add(metric.getAsString().equals("STOPS")?(double)legs.size()-1:
                        (double)Duration.between(time(str(legs.get(0),"departTime")),
                            time(str(legs.get(legs.size()-1),"arriveTime"))).toMinutes());
                }
                statistic(result,mode,metric.getAsString(),"",values);
            }
            default -> throw invalid("metrics");
        }
        return obj("sampling",mode,"stats",result);
    }

    private static void statistic(JsonArray result,String mode,String metric,String cabin,List<Double> values) {
        if(values.isEmpty()) return;
        double value=switch(mode) {
            case "MAX" -> Collections.max(values);
            case "MIN" -> Collections.min(values);
            default -> values.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
        };
        var row=obj("metric",metric);
        if(cabin.isEmpty()) row.addProperty("value",Math.round(value*100)/100.0);
        else {
            row.addProperty("value",Math.round(value));
            row.addProperty("classType",cabin);
        }
        result.add(row);
    }

    JsonObject details(JsonObject request,Accounts.User user) {
        var ids=array(request,"flightIds",12);
        if(ids.isEmpty()) throw invalid("flightIds");
        var state=database.read();
        boolean admin=user!=null&&user.admin();
        var views=arr();
        for(var id:ids) {
            if(!id.isJsonPrimitive()||!id.getAsJsonPrimitive().isString()) throw invalid("flightIds");
            var original=flight(state,id.getAsString());
            var view=summary(state,original,true);
            if(admin) view.add("segmentFares",original.get("segmentFares"));
            views.add(view);
        }
        return obj("flights",views);
    }

    JsonObject create(JsonObject request) {
        var result=obj("flightId","FL-"+token(6),"flightNumber",text(request,"flightNumber",12),"airline",text(request,"airline",3),
            "operatingDate",text(request,"operatingDate",10),"status","SCHEDULED","legs",array(request,"legs",12),
            "segmentFares",array(request,"segmentFares",72),"baggageOptions",request.has("baggageOptions")?request.get("baggageOptions"):arr(),
            "extraServiceOptions",request.has("extraServiceOptions")?request.get("extraServiceOptions"):arr());
        if(request.has("airlineNote")) result.addProperty("airlineNote",text(request,"airlineNote",512));
        return database.transact(state->{
            validate(state,result);
            if(entries(state,"flights").stream().anyMatch(flight->str(flight,"flightNumber").equals(str(result,"flightNumber"))
                    &&str(flight,"operatingDate").equals(str(result,"operatingDate"))))
                throw new Failure(409,"E_VALIDATION","flightNumber");
            saveFlight(state,result);
            return adminView(state,result);
        });
    }

    JsonObject update(JsonObject request) {
        var id=text(request,"flightId",80);
        return database.transact(state->{
            var original=flight(state,id);
            if(str(original,"status").equals("CANCELLED")) throw new Failure(409,"E_VALIDATION","status");
            var updated=original.deepCopy();
            for(var field:List.of("status","legs","segmentFares","baggageOptions","extraServiceOptions","airlineNote"))
                if(request.has(field)) updated.add(field,request.get(field));
            if(str(updated,"status").equals("CANCELLED")) throw invalid("status");
            if(updated.has("airlineNote")&&!updated.get("airlineNote").isJsonNull()) text(updated,"airlineNote",512);
            validate(state,updated);
            boolean statusChanged=!str(original,"status").equals(str(updated,"status"));
            var sold=child(state,"sold");
            if(!items(updated,"legs").equals(items(original,"legs"))
                &&sold.entrySet().stream().anyMatch(e->e.getKey().startsWith(id+"/")&&e.getValue().getAsLong()>0)) {
                var oldLegs=rows(original,"legs");
                var newLegs=rows(updated,"legs");
                if(oldLegs.size()!=newLegs.size()) throw error(409,"E_INVALID_ITINERARY");
                for(int i=0;i<newLegs.size();i++)
                    for(String field:List.of("origin","destination"))
                        if(!newLegs.get(i).get(field).equals(oldLegs.get(i).get(field))) throw error(409,"E_INVALID_ITINERARY");
                updateBookings(state,id,updated,newLegs,statusChanged);
            } else if(statusChanged) {
                notifyFlight(state,id,obj("status",updated.get("status")));
            }
            if(!request.has("airlineNote")) {
                child(state,"flights").add(id,updated);
            } else saveFlight(state,updated);
            return adminView(state,updated);
        });
    }

    private static void saveFlight(JsonObject state,JsonObject flight) {
        if(flight.has("airlineNote")) {
            if(!state.has("airlineNotes")) state.add("airlineNotes",obj());
            child(state,"airlineNotes").add(str(flight,"airline"),flight.get("airlineNote"));
        }
        child(state,"flights").add(str(flight,"flightId"),flight);
    }

    private static JsonObject adminView(JsonObject state,JsonObject flight) {
        var view=summary(state,flight,true);
        view.remove("airlineNote");
        return obj("flight",view);
    }

    private static int originalPosition(JsonElement key) {
        var value=key.getAsString();
        return Integer.parseInt(value.substring(value.lastIndexOf('/')+1))-1;
    }

    private static void updateBookings(JsonObject state,String id,JsonObject updated,List<JsonObject> legs,boolean statusChanged) {
        for(var row:entries(state,"bookings")) {
            var booking=child(row,"booking");
            if(str(booking,"status").equals("CANCELLED")) continue;
            var booked=rows(booking,"flights");
            JsonObject change=null;
            for(int i=0;i<booked.size();i++) {
                var flight=booked.get(i);
                if(!id.equals(str(flight,"flightId"))||str(flight,"status").equals("CANCELLED")) continue;
                var ticket=rows(row,"tickets").get(0);
                var allocation=items(child(row,"allocations"),str(ticket,"ticketNumber")).get(i).getAsJsonObject();
                var keys=items(allocation,"keys");
                var departure=str(legs.get(originalPosition(keys.get(0))),"departTime");
                var arrival=str(legs.get(originalPosition(keys.get(keys.size()-1))),"arriveTime");
                if(departure.equals(str(flight,"departTime"))&&arrival.equals(str(flight,"arriveTime"))) {
                    if(statusChanged&&change==null) change=Notifications.flightChange(id,obj("status",updated.get("status")));
                    continue;
                }
                var eventStatus=time(departure).isAfter(time(str(flight,"departTime")))?"DELAYED":str(updated,"status");
                flight.addProperty("departTime",departure);
                flight.addProperty("arriveTime",arrival);
                change=Notifications.flightChange(id,obj("status",eventStatus,"departTime",departure));
            }
            if(change!=null) Notifications.store(state,str(booking,"userId"),change);
        }
    }

    static void notifyFlight(JsonObject state,String id,JsonObject detail) {
        for(var row:entries(state,"bookings")) {
            var booking=child(row,"booking");
            if(!str(booking,"status").equals("CANCELLED")&&rows(booking,"flights").stream().anyMatch(f->id.equals(str(f,"flightId"))))
                Notifications.store(state,str(booking,"userId"),Notifications.flightChange(id,detail));
        }
    }

}
