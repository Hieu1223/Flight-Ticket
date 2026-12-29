package flight.server;

import com.google.gson.*;
import java.time.*;
import java.util.*;

import static flight.server.Wire.*;

final class Catalog {
    private static final Set<String> CABINS=Set.of("ECONOMY","BUSINESS");
    private static final List<String> CABIN_ORDER=List.of("BUSINESS","ECONOMY");
    private static final Set<String> STATUSES=Set.of("SCHEDULED","DELAYED","CANCELLED");

    record Choice(String id,String cabin,String airline,JsonObject flight,JsonObject fare,
                  JsonObject snapshot,long available,String seatKey) {}
    private final Database database;

    Catalog(Database database) { this.database=database; }

    JsonObject airports(JsonObject request) {
        var list=entries(database.read(),"airports").stream()
            .map(row->obj("iataCode",row.get("iataCode"),"city",row.get("city")))
            .sorted(Comparator.comparing(row->str(row,"iataCode")))
            .toList();
        return page(list,request,"airports");
    }

    JsonObject airlines(JsonObject request) {
        var state=database.read();
        var codes=new TreeSet<String>();
        var airlines=state.has("airlines")?child(state,"airlines"):obj();
        airlines.keySet().forEach(codes::add);
        for(var flight:entries(state,"flights")) {
            var code=str(flight,"airline");
            if(!code.isEmpty()) codes.add(code);
        }
        var list=new ArrayList<JsonObject>();
        for(var code:codes) {
            var row=airlines.has(code)?child(airlines,code).deepCopy():obj("code",code);
            if(!row.has("code")) row.addProperty("code",code);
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

    private static JsonObject route(JsonObject flight) {
        return obj("flightId",flight.get("flightId"),"flightNumber",flight.get("flightNumber"),"airline",flight.get("airline"),
            "origin",flight.get("origin"),"destination",flight.get("destination"),
            "departTime",flight.get("departTime"),"arriveTime",flight.get("arriveTime"));
    }

    static void validate(JsonObject state,JsonObject flight) {
        var airline=text(flight,"airline",3);
        var code=text(flight,"flightNumber",12);
        var date=text(flight,"operatingDate",10);
        if(airline.length()<2||!code.startsWith(airline)||!date(date)) throw invalid("flightNumber");
        if(!STATUSES.contains(text(flight,"status",16))) throw invalid("status");
        var from=text(flight,"origin",3);
        var to=text(flight,"destination",3);
        var departure=text(flight,"departTime",25);
        var arrival=text(flight,"arriveTime",25);
        if(!airport(state,from)||!airport(state,to)||from.equals(to)||!time(departure).isBefore(time(arrival))
            ||!departure.startsWith(date))
            throw error(400,"E_INVALID_ITINERARY");
        var fares=rows(array(flight,"fares",CABINS.size()));
        if(fares.isEmpty()) throw invalid("fares");
        var keys=new HashSet<String>();
        var cleanFares=arr();
        for(var fare:fares) {
            var cabin=text(fare,"classType",12);
            if(!CABINS.contains(cabin)||!keys.add(cabin)) throw invalid("fares");
            cleanFares.add(obj("classType",cabin,"seatCount",number(fare,"seatCount",0,1000),
                "price",number(fare,"price",0,1_000_000_000)));
        }
        flight.addProperty("origin",from);
        flight.addProperty("destination",to);
        flight.addProperty("departTime",departure);
        flight.addProperty("arriveTime",arrival);
        flight.add("fares",cleanFares);
    }

    static Choice resolve(JsonObject state,JsonObject pick,boolean sale) {
        String id=text(pick,"flightId",80), cabin=text(pick,"classType",12);
        var flight=flight(state,id);
        var airline=str(flight,"airline");
        if(sale&&(!sellable(flight)||!time(str(flight,"departTime")).isAfter(now()))) throw error(409,"E_SOLD_OUT");
        var fare=rows(flight,"fares").stream().filter(row->cabin.equals(str(row,"classType"))).findFirst()
            .orElseThrow(()->error(409,"E_SOLD_OUT"));
        var seatKey=id+"/"+cabin;
        long available=Math.max(0,num(fare,"seatCount")-num(child(state,"sold"),seatKey));
        var snapshot=route(flight);
        snapshot.addProperty("classType",cabin);
        snapshot.add("unitPrice",fare.get("price"));
        snapshot.addProperty("status","CONFIRMED");
        return new Choice(id,cabin,airline,flight,fare,snapshot,available,seatKey);
    }

    private static boolean sellable(JsonObject flight) {
        return Set.of("SCHEDULED","DELAYED").contains(str(flight,"status"));
    }

    private static JsonObject summary(JsonObject state,JsonObject flight,boolean detail) {
        var result=route(flight);
        var classes=arr();
        var sold=child(state,"sold");
        var id=str(flight,"flightId");
        var fares=rows(flight,"fares");
        for(var cabin:CABIN_ORDER) {
            for(var fare:fares) {
                if(!cabin.equals(str(fare,"classType"))) continue;
                long available=Math.max(0,num(fare,"seatCount")-num(sold,id+"/"+cabin));
                classes.add(obj("classType",cabin,"seatCount",available,"price",fare.get("price")));
                break;
            }
        }
        result.add("classes",classes);
        if(detail) {
            result.add("operatingDate",flight.get("operatingDate"));
            result.add("status",flight.get("status"));
        }
        return result;
    }

    private static List<JsonObject> matches(JsonObject state,JsonObject filter,boolean admin) {
        var from=filter.has("origin")?text(filter,"origin",3):"";
        var to=filter.has("destination")?text(filter,"destination",3):"";
        var date=filter.has("departDate")?text(filter,"departDate",10):"";
        var operatingDate=filter.has("operatingDate")?text(filter,"operatingDate",10):"";
        var airline=filter.has("airline")?text(filter,"airline",3).toUpperCase(Locale.ROOT):"";
        var flightNumber=filter.has("flightNumber")?text(filter,"flightNumber",12).toUpperCase(Locale.ROOT):"";
        var status=filter.has("status")?text(filter,"status",16).toUpperCase(Locale.ROOT):"";
        if(!admin) {
            if(from.isEmpty()||to.isEmpty()||!airport(state,from)||!airport(state,to)||from.equals(to)
                ||!date.isEmpty()&&!date(date)) throw invalid("filter");
        } else {
            if(!from.isEmpty()&&!airport(state,from)||!to.isEmpty()&&!airport(state,to)
                ||!from.isEmpty()&&from.equals(to)||!date.isEmpty()&&!date(date)
                ||!operatingDate.isEmpty()&&!date(operatingDate)
                ||!status.isEmpty()&&!STATUSES.contains(status)) throw invalid("filter");
        }
        var result=new ArrayList<JsonObject>();
        for(var flight:entries(state,"flights")) {
            if(!admin&&!sellable(flight)) continue;
            if(!airline.isEmpty()&&!airline.equals(str(flight,"airline").toUpperCase(Locale.ROOT))) continue;
            if(!flightNumber.isEmpty()&&!str(flight,"flightNumber").toUpperCase(Locale.ROOT).contains(flightNumber)) continue;
            if(!status.isEmpty()&&!status.equals(str(flight,"status").toUpperCase(Locale.ROOT))) continue;
            if(!operatingDate.isEmpty()&&!operatingDate.equals(str(flight,"operatingDate"))) continue;
            var departure=str(flight,"departTime");
            if(!from.isEmpty()&&!from.equals(str(flight,"origin"))) continue;
            if(!to.isEmpty()&&!to.equals(str(flight,"destination"))) continue;
            if(!date.isEmpty()&&!departure.startsWith(date)) continue;
            if(!admin&&!time(departure).isAfter(now())) continue;
            result.add(flight);
        }
        result.sort(Comparator.comparing((JsonObject f)->time(str(f,"departTime"))).thenComparing(f->str(f,"flightId")));
        return result;
    }

    JsonObject search(JsonObject request,Accounts.User user) {
        boolean admin=user!=null&&user.admin();
        var filter=request.has("filter")?object(request,"filter"):admin?obj():invalidFilter();
        var state=database.read();
        var matched=matches(state,filter,admin);
        var previews=matched.stream().map(flight->{
            if(admin) {
                var row=route(flight);
                row.add("status",flight.get("status"));
                return row;
            }
            return summary(state,flight,false);
        }).toList();
        var reply=page(previews,request,"flights");
        if(admin) reply.addProperty("total",matched.size());
        return reply;
    }

    private static JsonObject invalidFilter() { throw invalid("filter"); }

    JsonObject stats(JsonObject request) {
        var state=database.read();
        var flights=matches(state,object(request,"filter"),false);
        var metrics=request.has("metrics")?array(request,"metrics",2):arr("FARE","DURATION");
        var result=arr();
        for(var metric:metrics) switch(metric.getAsString()) {
            case "FARE" -> {
                for(var cabin:CABIN_ORDER) {
                    var values=new ArrayList<Double>();
                    for(var flight:flights)
                        for(var fare:rows(flight,"fares"))
                            if(cabin.equals(str(fare,"classType"))) values.add((double)num(fare,"price"));
                    statistic(result,"FARE",cabin,values);
                }
            }
            case "DURATION" -> {
                var values=new ArrayList<Double>();
                for(var flight:flights) {
                    values.add((double)Duration.between(time(str(flight,"departTime")),
                        time(str(flight,"arriveTime"))).toMinutes());
                }
                statistic(result,"DURATION","",values);
            }
            default -> throw invalid("metrics");
        }
        return obj("stats",result);
    }

    private static void statistic(JsonArray result,String metric,String cabin,List<Double> values) {
        if(values.isEmpty()) return;
        double min=Collections.min(values);
        double avg=values.stream().mapToDouble(Double::doubleValue).average().orElseThrow();
        double max=Collections.max(values);
        var row=obj("metric",metric);
        if(cabin.isEmpty()) {
            row.addProperty("min",Math.round(min*100)/100.0);
            row.addProperty("average",Math.round(avg*100)/100.0);
            row.addProperty("max",Math.round(max*100)/100.0);
        } else {
            row.addProperty("classType",cabin);
            row.addProperty("min",Math.round(min));
            row.addProperty("average",Math.round(avg));
            row.addProperty("max",Math.round(max));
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
            if(admin) view.add("fares",original.get("fares"));
            views.add(view);
        }
        return obj("flights",views);
    }

    JsonObject update(JsonObject request) {
        var id=text(request,"flightId",80);
        return database.transact(state->{
            var original=flight(state,id);
            if(!str(original,"status").equals("SCHEDULED")) throw new Failure(409,"E_VALIDATION","status");
            if(request.has("status")) throw invalid("status");
            if(request.has("fares")) throw invalid("fares");
            if(request.has("segmentFares")) throw invalid("segmentFares");
            if(request.has("legs")) throw invalid("legs");
            var updated=original.deepCopy();
            if(request.has("origin")) updated.addProperty("origin",text(request,"origin",3));
            if(request.has("destination")) updated.addProperty("destination",text(request,"destination",3));
            if(request.has("departTime")) updated.addProperty("departTime",text(request,"departTime",25));
            if(request.has("arriveTime")) updated.addProperty("arriveTime",text(request,"arriveTime",25));
            validate(state,updated);
            boolean delayed=time(str(updated,"departTime")).isAfter(time(str(original,"departTime")));
            if(delayed) updated.addProperty("status","DELAYED");
            boolean statusChanged=!str(original,"status").equals(str(updated,"status"));
            boolean routeChanged=!str(updated,"origin").equals(str(original,"origin"))
                ||!str(updated,"destination").equals(str(original,"destination"));
            boolean timeChanged=!str(updated,"departTime").equals(str(original,"departTime"))
                ||!str(updated,"arriveTime").equals(str(original,"arriveTime"));
            boolean hasSold=child(state,"sold").entrySet().stream()
                .anyMatch(e->e.getKey().startsWith(id+"/")&&e.getValue().getAsLong()>0);
            if(routeChanged&&hasSold) throw error(409,"E_INVALID_ITINERARY");
            if(timeChanged&&hasSold) {
                updateBookings(state,id,updated,statusChanged);
            } else if(statusChanged) {
                notifyFlight(state,id,obj("status",updated.get("status")));
            }
            child(state,"flights").add(id,updated);
            return adminView(updated);
        });
    }

    private static JsonObject adminView(JsonObject flight) {
        var row=route(flight);
        row.add("status",flight.get("status"));
        return obj("flight",row);
    }

    private static void updateBookings(JsonObject state,String id,JsonObject updated,boolean statusChanged) {
        var ticketsStore=child(state,"tickets");
        var departure=str(updated,"departTime");
        var arrival=str(updated,"arriveTime");
        for(var booking:entries(state,"bookings")) {
            if(str(booking,"status").equals("CANCELLED")) continue;
            var booked=rows(booking,"flights");
            var ticketIds=items(booking,"ticketNumbers");
            if(ticketIds.isEmpty()) continue;
            JsonObject change=null;
            for(int i=0;i<booked.size();i++) {
                var flight=booked.get(i);
                if(!id.equals(str(flight,"flightId"))||str(flight,"status").equals("CANCELLED")) continue;
                if(departure.equals(str(flight,"departTime"))&&arrival.equals(str(flight,"arriveTime"))) {
                    if(statusChanged&&change==null) change=Notifications.flightChange(id,obj("status",updated.get("status")));
                    continue;
                }
                var eventStatus=time(departure).isAfter(time(str(flight,"departTime")))?"DELAYED":str(updated,"status");
                flight.addProperty("departTime",departure);
                flight.addProperty("arriveTime",arrival);
                for(var tid:ticketIds) {
                    var ticket=child(ticketsStore,tid.getAsString());
                    if(ticket==null) continue;
                    var coupons=rows(ticket,"coupons");
                    if(i<coupons.size()) {
                        var couponFlight=child(coupons.get(i),"flight");
                        couponFlight.addProperty("departTime",departure);
                        couponFlight.addProperty("arriveTime",arrival);
                    }
                }
                change=Notifications.flightChange(id,obj("status",eventStatus,"departTime",departure));
            }
            if(change!=null) Notifications.store(state,str(booking,"userId"),change);
        }
    }

    static void notifyFlight(JsonObject state,String id,JsonObject detail) {
        for(var booking:entries(state,"bookings")) {
            if(!str(booking,"status").equals("CANCELLED")&&rows(booking,"flights").stream().anyMatch(f->id.equals(str(f,"flightId"))))
                Notifications.store(state,str(booking,"userId"),Notifications.flightChange(id,detail));
        }
    }

}
