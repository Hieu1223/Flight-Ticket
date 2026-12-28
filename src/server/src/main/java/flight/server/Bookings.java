package flight.server;

import com.google.gson.*;
import java.util.*;

import static flight.server.Wire.*;

final class Bookings {
    private final Database database;
    Bookings(Database database) {
        this.database=database;
    }

    JsonObject reserve(JsonObject request,Accounts.User user) {
        var draft=object(request,"booking");
        var key=operation(user,"RESERVE_BOOKING",request);
        var input=obj("booking",draft);
        return database.transact(state->{
            var existing=prior(state,key,input);
            if(existing!=null) return existing;
            return remember(state,key,input,purchase(state,draft,user));
        });
    }

    private static String operation(Accounts.User user,String name,JsonObject request) {
        return user.id()+"/"+name+"/"+text(request,"idempotencyKey",100);
    }

    private static JsonObject prior(JsonObject state,String key,JsonElement input) {
        var result=child(child(state,"outcomes"),key);
        if(result==null) return null;
        if(!result.get("input").equals(input)) throw error(409,"E_IDEMPOTENCY_CONFLICT");
        return child(result,"reply").deepCopy();
    }

    private static JsonObject remember(JsonObject state,String key,JsonElement input,JsonObject reply) {
        child(state,"outcomes").add(key,obj("input",input,"reply",reply.deepCopy()));
        return reply;
    }

    private static JsonObject purchase(JsonObject state,JsonObject draft,Accounts.User user) {
        var travelers=rows(array(draft,"passengers",6));
        var contact=object(draft,"contact");
        String email=text(contact,"email",120);
        if(!email(email)) throw invalid("email");
        var choices=new ArrayList<Catalog.Choice>();
        var flights=arr();
        var planned=new HashMap<String,Long>();
        for(var pick:rows(array(draft,"flights",6))) {
            var route=Catalog.resolve(state,pick,true);
            var snapshot=route.snapshot();
            if(!choices.isEmpty()) {
                var previous=choices.get(choices.size()-1).snapshot();
                if(!str(previous,"destination").equals(str(snapshot,"origin"))
                    ||!time(str(snapshot,"departTime")).isAfter(time(str(previous,"arriveTime"))))
                    throw error(400,"E_INVALID_ITINERARY");
            }
            for(var seat:route.seats())
                if(planned.merge(seat,(long)travelers.size(),Long::sum)>route.available()) throw error(409,"E_SOLD_OUT");
            flights.add(snapshot);
            choices.add(route);
        }
        if(choices.isEmpty()||travelers.isEmpty()) throw error(400,"E_INVALID_BOOKING");
        var bookings=child(state,"bookings");
        var ticketsStore=child(state,"tickets");
        String bookingId;
        do { bookingId=token(3).toUpperCase(Locale.ROOT); } while(bookings.has(bookingId));
        String stamp=now().toString();
        var ticketNumbers=arr();
        var issuedTickets=new ArrayList<JsonObject>();
        long bookingTotal=0;
        for(var traveler:travelers) {
            String birth=text(traveler,"birthDate",10);
            if(!date(birth)||birth.compareTo(stamp.substring(0,10))>=0) throw error(400,"E_INVALID_BOOKING");
            var person=obj("fullName",text(traveler,"fullName",100),"birthDate",birth,"idNumber",text(traveler,"idNumber",32));
            var coupons=arr();
            long ticketTotal=0;
            for(int i=0;i<choices.size();i++) {
                var choice=choices.get(i);
                var snapshot=choice.snapshot();
                long farePrice=num(choice.fare(),"price");
                ticketTotal+=farePrice;
                var flightInfo=obj(
                    "flightId",choice.id(),
                    "flightNumber",snapshot.get("flightNumber"),
                    "airline",choice.airline(),
                    "origin",snapshot.get("origin"),
                    "destination",snapshot.get("destination"),
                    "departTime",snapshot.get("departTime"),
                    "arriveTime",snapshot.get("arriveTime"),
                    "classType",choice.cabin());
                coupons.add(obj(
                    "sequence",i+1,
                    "status","OPEN",
                    "unitPrice",farePrice,
                    "seatKeys",arr(choice.seats().toArray()),
                    "flight",flightInfo));
            }
            bookingTotal+=ticketTotal;
            long serial=num(state,"nextTicket");
            state.addProperty("nextTicket",serial+1);
            var number=Long.toString(serial);
            var storedTicket=obj(
                "ticketNumber",number,
                "bookingId",bookingId,
                "userId",user.id(),
                "issuedAt",stamp,
                "contact",obj("email",email),
                "passenger",person,
                "total",ticketTotal,
                "coupons",coupons);
            issuedTickets.add(storedTicket);
            ticketNumbers.add(number);
        }
        var account=Accounts.account(state,user);
        long balance=num(account,"balance");
        if(balance<bookingTotal) throw error(402,"E_INSUFFICIENT_BALANCE");
        var booking=obj(
            "bookingId",bookingId,
            "userId",user.id(),
            "contact",obj("email",email),
            "flights",flights,
            "ticketNumbers",ticketNumbers,
            "status","CONFIRMED",
            "total",bookingTotal,
            "createdAt",stamp);
        var sold=child(state,"sold");
        planned.forEach((key,count)->sold.addProperty(key,num(sold,key)+count));
        account.addProperty("balance",balance-bookingTotal);
        bookings.add(bookingId,booking);
        for(var ticket:issuedTickets) {
            ticketsStore.add(str(ticket,"ticketNumber"),ticket);
            TicketDelivery.enqueue(state,email,booking,ticket);
        }
        transaction(state,user,"BOOKING",bookingTotal,booking.get("bookingId"),ticketNumbers.deepCopy());
        return obj("bookingId",bookingId,"ticketNumbers",ticketNumbers.deepCopy(),"status","CONFIRMED",
            "balance",num(account,"balance"),"transaction",completed(bookingTotal));
    }

    private static String couponStatus(JsonObject coupon) {
        var state=str(coupon,"status");
        if(!state.equals("OPEN")) return state;
        var depart=str(child(coupon,"flight"),"departTime");
        return !depart.isEmpty()&&!time(depart).isAfter(now())?"EXPIRED":"OPEN";
    }

    private static String aggregateTicketStatus(List<JsonObject> coupons) {
        if(coupons.isEmpty()) return "OPEN";
        var statuses=new HashSet<String>();
        for(var coupon:coupons) statuses.add(str(coupon,"status"));
        if(statuses.size()==1) return statuses.iterator().next();
        return "PARTIAL";
    }

    private static JsonObject completed(long amount) { return obj("amount",amount,"status","COMPLETED"); }

    private static void transaction(JsonObject state,Accounts.User user,String kind,long amount,JsonElement booking,JsonArray tickets) {
        items(state,"transactions").add(obj("userId",user.id(),"transactionId","TX-"+token(8),"kind",kind,"amount",amount,
            "status","COMPLETED","bookingId",booking,"ticketNumbers",tickets,"createdAt",now().toString()));
    }

    private static void refreshBooking(JsonObject state,String bookingId) {
        var booking=child(child(state,"bookings"),bookingId);
        if(booking==null) return;
        var flights=rows(booking,"flights");
        var ticketsStore=child(state,"tickets");
        var bookingTickets=new ArrayList<JsonObject>();
        for(var id:items(booking,"ticketNumbers")) {
            var ticket=child(ticketsStore,id.getAsString());
            if(ticket!=null) bookingTickets.add(ticket);
        }
        int totalCoupons=0;
        int cancelledCoupons=0;
        for(var ticket:bookingTickets) {
            for(var coupon:rows(ticket,"coupons")) {
                ++totalCoupons;
                if("CANCELLED".equals(str(coupon,"status"))) ++cancelledCoupons;
            }
        }
        for(int i=0;i<flights.size();i++) {
            final int index=i;
            boolean allCancelled=!bookingTickets.isEmpty()&&bookingTickets.stream()
                .allMatch(ticket->index<rows(ticket,"coupons").size()&&"CANCELLED".equals(str(rows(ticket,"coupons").get(index),"status")));
            if(allCancelled) flights.get(i).addProperty("status","CANCELLED");
        }
        if(totalCoupons>0&&cancelledCoupons==totalCoupons) booking.addProperty("status","CANCELLED");
        else if(cancelledCoupons>0) booking.addProperty("status","PARTIALLY_CANCELLED");
        else booking.addProperty("status","CONFIRMED");
    }

    private static long release(JsonObject state,JsonObject coupon) {
        var sold=child(state,"sold");
        for(var value:items(coupon,"seatKeys")) {
            String key=value.getAsString();
            sold.addProperty(key,num(sold,key)-1);
        }
        coupon.addProperty("status","CANCELLED");
        return num(coupon,"unitPrice");
    }

    private static void credit(JsonObject state,Accounts.User user,JsonObject ticket,long amount) {
        var account=Accounts.account(state,user);
        account.addProperty("balance",num(account,"balance")+amount);
        if(amount>0) transaction(state,user,"REFUND",amount,ticket.get("bookingId"),arr(ticket.get("ticketNumber")));
    }

    private static JsonObject requireTicket(JsonObject state,Accounts.User user,String serial) {
        var ticket=child(child(state,"tickets"),serial);
        if(ticket==null||!user.id().equals(str(ticket,"userId"))) throw error(404,"E_TICKET_NOT_FOUND");
        return ticket;
    }

    private static JsonObject ticketView(JsonObject stored) {
        var ticket=stored.deepCopy();
        ticket.remove("userId");
        var coupons=rows(ticket,"coupons");
        for(var coupon:coupons) {
            coupon.addProperty("status",couponStatus(coupon));
            coupon.remove("seatKeys");
        }
        ticket.addProperty("status",aggregateTicketStatus(coupons));
        return ticket;
    }

    JsonObject getTicket(JsonObject request,Accounts.User user) {
        var serial=text(request,"ticketNumber",13);
        var ticket=requireTicket(database.read(),user,serial);
        return obj("ticket",ticketView(ticket));
    }

    JsonObject change(JsonObject request,Accounts.User user) {
        var serial=text(request,"ticketNumber",13);
        var key=operation(user,"CHANGE_TICKET",request);
        var replacement=object(request,"booking");
        var input=obj("ticketNumber",serial,"booking",replacement);
        return database.transact(state->{
            var existing=prior(state,key,input);
            if(existing!=null) return existing;
            var ticket=requireTicket(state,user,serial);
            var coupons=rows(ticket,"coupons");
            if(coupons.stream().anyMatch(coupon->!couponStatus(coupon).equals("OPEN"))) throw error(409,"E_NOT_CHANGEABLE");
            var traveler=child(ticket,"passenger").deepCopy();
            var draft=obj("flights",array(replacement,"flights",6),"passengers",arr(traveler),"contact",ticket.get("contact").deepCopy());
            long refund=0;
            for(var coupon:coupons) refund+=release(state,coupon);
            refreshBooking(state,str(ticket,"bookingId"));
            credit(state,user,ticket,refund);
            var reply=purchase(state,draft,user);
            reply.add("ticketNumber",items(reply,"ticketNumbers").get(0));
            reply.remove("ticketNumbers");
            reply.add("refundTransaction",refund>0?completed(refund):JsonNull.INSTANCE);
            return remember(state,key,input,reply);
        });
    }

    JsonObject cancel(JsonObject request,Accounts.User user) {
        var serial=text(request,"ticketNumber",13);
        var key=operation(user,"CANCEL_TICKET",request);
        var input=element(serial);
        return database.transact(state->{
            var previous=prior(state,key,input);
            if(previous!=null) return previous;
            var ticket=requireTicket(state,user,serial);
            long amount=0;
            boolean changed=false;
            for(var coupon:rows(ticket,"coupons")) if(couponStatus(coupon).equals("OPEN")) {
                amount+=release(state,coupon);
                changed=true;
            }
            if(!changed) throw error(409,"E_NOT_CANCELLABLE");
            refreshBooking(state,str(ticket,"bookingId"));
            credit(state,user,ticket,amount);
            return remember(state,key,input,obj("ticketNumber",serial,"status","CANCELLED","balance",num(Accounts.account(state,user),"balance"),
                "transaction",amount>0?completed(amount):JsonNull.INSTANCE));
        });
    }

    JsonObject flightImpact(JsonObject request) {
        var id=text(request,"flightId",80);
        var state=database.read();
        var flight=Catalog.flight(state,id);
        var affectedBookings=new HashSet<String>();
        int tickets=0,coupons=0;
        long refund=0;
        for(var ticket:entries(state,"tickets")) {
            boolean ticketHit=false;
            for(var coupon:rows(ticket,"coupons")) {
                if(id.equals(str(child(coupon,"flight"),"flightId"))&&str(coupon,"status").equals("OPEN")) {
                    refund+=num(coupon,"unitPrice");
                    ++coupons;
                    ticketHit=true;
                }
            }
            if(ticketHit) {
                ++tickets;
                affectedBookings.add(str(ticket,"bookingId"));
            }
        }
        return obj("flightId",id,"status",str(flight,"status"),"affectedBookings",affectedBookings.size(),
            "affectedTickets",tickets,"affectedCoupons",coupons,"estimatedRefund",refund);
    }

    JsonObject cancelFlight(JsonObject request) {
        var id=text(request,"flightId",80);
        var reason=text(request,"reason",200);
        return database.transact(state->{
            var flight=Catalog.flight(state,id);
            if(str(flight,"status").equals("CANCELLED")) return obj("flightId",id,"status","CANCELLED","affectedBookings",0);
            Catalog.notifyFlight(state,id,obj("status","CANCELLED","reason",reason));
            flight.addProperty("status","CANCELLED");
            var users=new HashMap<String,Accounts.User>();
            for(var account:entries(state,"users")) {
                var user=Accounts.identity(account).user();
                users.put(user.id(),user);
            }
            var affectedBookings=new HashSet<String>();
            for(var ticket:entries(state,"tickets")) {
                var user=users.get(str(ticket,"userId"));
                if(user==null) continue;
                long refund=0;
                boolean changed=false;
                for(var coupon:rows(ticket,"coupons")) {
                    if(id.equals(str(child(coupon,"flight"),"flightId"))&&str(coupon,"status").equals("OPEN")) {
                        refund+=release(state,coupon);
                        changed=true;
                    }
                }
                if(refund>0) credit(state,user,ticket,refund);
                if(changed) affectedBookings.add(str(ticket,"bookingId"));
            }
            for(var bookingId:affectedBookings) refreshBooking(state,bookingId);
            return obj("flightId",id,"status","CANCELLED","affectedBookings",affectedBookings.size());
        });
    }

    JsonObject get(JsonObject request,Accounts.User user) {
        var state=database.read();
        var booking=child(child(state,"bookings"),text(request,"bookingId",32));
        if(booking==null||!user.id().equals(str(booking,"userId"))) throw error(404,"E_BOOKING_NOT_FOUND");
        var bookingView=booking.deepCopy();
        bookingView.remove("userId");
        bookingView.remove("ticketNumbers");
        var ticketsStore=child(state,"tickets");
        var summaries=arr();
        for(var id:items(booking,"ticketNumbers")) {
            var stored=child(ticketsStore,id.getAsString());
            if(stored==null) continue;
            var view=ticketView(stored);
            summaries.add(obj(
                "ticketNumber",view.get("ticketNumber"),
                "passengerName",str(child(view,"passenger"),"fullName"),
                "status",view.get("status"),
                "total",view.get("total"),
                "issuedAt",view.get("issuedAt")));
        }
        return obj("booking",bookingView,"tickets",summaries);
    }

    JsonObject list(JsonObject request,Accounts.User user) {
        var filter=request.has("status")?text(request,"status",24):"";
        var previews=new ArrayList<JsonObject>();
        for(var booking:entries(database.read(),"bookings")) {
            if(!user.id().equals(str(booking,"userId"))||!filter.isEmpty()&&!filter.equals(str(booking,"status"))) continue;
            var flights=rows(booking,"flights");
            var from=str(flights.get(0),"origin");
            var lastTo=str(flights.get(flights.size()-1),"destination");
            boolean roundTrip=flights.size()>=2&&from.equals(lastTo);
            var to=roundTrip?str(flights.get(0),"destination"):lastTo;
            previews.add(obj("bookingId",booking.get("bookingId"),"type",roundTrip?"RETURN":"ONEWAY",
                "status",booking.get("status"),"passengerCount",items(booking,"ticketNumbers").size(),
                "total",booking.get("total"),"createdAt",booking.get("createdAt"),"origin",from,"destination",to));
        }
        sort(previews,"createdAt","bookingId");
        return page(previews,request,"bookings");
    }

    JsonObject tickets(JsonObject request,Accounts.User user) {
        var summaries=new ArrayList<JsonObject>();
        for(var ticket:entries(database.read(),"tickets")) {
            if(!user.id().equals(str(ticket,"userId"))) continue;
            var view=ticketView(ticket);
            var cabins=new LinkedHashSet<String>();
            for(var coupon:rows(view,"coupons")) {
                String cabin=str(child(coupon,"flight"),"classType");
                if(!cabin.isBlank()) cabins.add(cabin);
            }
            summaries.add(obj(
                "ticketNumber",view.get("ticketNumber"),
                "bookingId",view.get("bookingId"),
                "passengerName",str(child(view,"passenger"),"fullName"),
                "classes",cabins.isEmpty()?"—":String.join(" / ",cabins),
                "status",view.get("status"),
                "total",view.get("total"),
                "issuedAt",view.get("issuedAt")));
        }
        sort(summaries,"issuedAt","ticketNumber");
        return page(summaries,request,"tickets");
    }

    private static void sort(List<JsonObject> rows,String time,String id) {
        rows.sort(Comparator.comparing((JsonObject row)->str(row,time)).thenComparing(row->str(row,id)).reversed());
    }

    JsonObject balance(Accounts.User user) { return obj("balance",num(Accounts.account(database.read(),user),"balance")); }

    JsonObject history(JsonObject request,Accounts.User user) {
        var state=database.read();
        var result=new ArrayList<JsonObject>();
        for(var row:rows(state,"transactions")) if(user.id().equals(str(row,"userId"))) {
            row.remove("userId");
            result.add(row);
        }
        Collections.reverse(result);
        var page=page(result,request,"transactions");
        page.addProperty("balance",num(Accounts.account(state,user),"balance"));
        return page;
    }
}
