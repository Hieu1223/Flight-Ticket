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
        var previous=result.get("input");
        if(previous.isJsonObject()&&previous.getAsJsonObject().has("selectedOffers")) {
            previous=previous.deepCopy();
            previous.getAsJsonObject().remove("selectedOffers");
            previous.getAsJsonObject().remove("payment");
        }
        if(!previous.equals(input)) throw error(409,"E_IDEMPOTENCY_CONFLICT");
        var reply=child(result,"reply").deepCopy();
        if(reply.has("order")) {
            var order=child(reply,"order");
            if(input.isJsonPrimitive()) {
                reply.add("ticketNumber",input);
                reply.addProperty("status","CANCELLED");
            } else {
                reply.add("bookingId",order.get("orderId"));
                reply.add("status",order.get("status"));
                if(input.getAsJsonObject().has("ticketNumber"))
                    reply.add("ticketNumber",rows(order,"orderItems").get(0).get("ticketNumber"));
            }
            reply.remove("order");
        }
        return reply;
    }

    private static JsonObject remember(JsonObject state,String key,JsonElement input,JsonObject reply) {
        child(state,"outcomes").add(key,obj("input",input,"reply",reply.deepCopy()));
        return reply;
    }

    private static JsonObject purchase(JsonObject state,JsonObject draft,Accounts.User user) {
        var travelers=rows(array(draft,"passengers",6));
        var contact=object(draft,"contact");
        String email=text(contact,"email",120),phone=text(contact,"phone",32);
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
        String id;
        do { id=token(3).toUpperCase(Locale.ROOT); } while(bookings.has(id));
        String stamp=now().toString();
        var passengers=arr();
        var tickets=arr();
        var allocations=obj();
        long total=0;
        for(var traveler:travelers) {
            String birth=text(traveler,"birthDate",10);
            if(!date(birth)||birth.compareTo(stamp.substring(0,10))>=0) throw error(400,"E_INVALID_BOOKING");
            var person=obj("fullName",text(traveler,"fullName",100),"birthDate",birth,"idNumber",text(traveler,"idNumber",32));
            var stored=person.deepCopy();
            var coupons=arr();
            var charged=arr();
            for(int i=0;i<choices.size();i++) {
                var choice=choices.get(i);
                var snapshot=choice.snapshot();
                coupons.add(obj("sequence",i+1,"status","OPEN","flight",obj("flightId",choice.id(),
                    "origin",snapshot.get("origin"),"destination",snapshot.get("destination"),"classType",choice.cabin(),"airline",choice.airline())));
                charged.add(obj("keys",choice.seats(),"amount",choice.fare().get("price")));
            }
            if(traveler.has("addOns")) {
                var extras=addOns(traveler,choices,charged);
                if(!extras.isEmpty()) stored.add("addOns",extras);
            }
            passengers.add(stored);
            long serial=num(state,"nextTicket");
            state.addProperty("nextTicket",serial+1);
            for(var allocation:rows(charged)) total+=num(allocation,"amount");
            var number=Long.toString(serial);
            tickets.add(obj("ticketNumber",number,"bookingId",id,"issuedAt",stamp,"passenger",person,"coupons",coupons));
            allocations.add(number,charged);
        }
        var account=Accounts.account(state,user);
        long balance=num(account,"balance");
        if(balance<total) throw error(402,"E_INSUFFICIENT_BALANCE");
        var booking=obj("bookingId",id,"userId",user.id(),"passengers",passengers,"contact",obj("email",email,"phone",phone),
            "flights",flights,"status","CONFIRMED","total",total,"createdAt",stamp);
        var row=obj("booking",booking,"tickets",tickets,"allocations",allocations);
        var sold=child(state,"sold");
        planned.forEach((key,count)->sold.addProperty(key,num(sold,key)+count));
        account.addProperty("balance",balance-total);
        bookings.add(id,row);
        transaction(state,user,"BOOKING",total,booking.get("bookingId"),null);
        for(var ticket:rows(tickets)) TicketDelivery.enqueue(state,email,booking,ticket);
        return obj("bookingId",id,"status","CONFIRMED","balance",num(account,"balance"),"transaction",completed(total));
    }

    private record Extras(JsonArray entries,long price) {}

    private static JsonArray addOns(JsonObject traveler,List<Catalog.Choice> choices,JsonArray charges) {
        var result=arr();
        var used=new HashSet<Integer>();
        for(var request:rows(array(traveler,"addOns",6))) {
            var id=text(request,"flightId",80);
            long from=number(request,"startLeg",1,12),to=number(request,"endLeg",from,12);
            int index=0;
            while(index<choices.size()) {
                var choice=choices.get(index);
                if(choice.id().equals(id)&&choice.first()==from&&choice.last()==to) break;
                ++index;
            }
            if(index==choices.size()||!used.add(index)) throw error(400,"E_INVALID_BOOKING");
            var flight=choices.get(index).flight();
            var bags=extras(request,"baggage",rows(flight,"baggageOptions"),"weightKg");
            var services=extras(request,"extraServices",rows(flight,"extraServiceOptions"),"code");
            var allocation=charges.get(index).getAsJsonObject();
            allocation.addProperty("amount",num(allocation,"amount")+bags.price()+services.price());
            result.add(obj("flightId",id,"startLeg",from,"endLeg",to,"baggage",bags.entries(),"extraServices",services.entries()));
        }
        return result;
    }

    private static Extras extras(JsonObject request,String field,List<JsonObject> options,String identifier) {
        var result=arr();
        var used=new HashSet<JsonElement>();
        long total=0;
        if(request.has(field)) for(var value:rows(array(request,field,12))) {
            var key=element(identifier.equals("code")?text(value,identifier,32):number(value,identifier,1,100));
            var option=options.stream().filter(row->key.equals(row.get(identifier))).findFirst()
                .orElseThrow(()->error(400,"E_INVALID_BOOKING"));
            if(!used.add(key)) throw error(400,"E_INVALID_BOOKING");
            long quantity=number(value,"quantity",1,6),price=num(option,"price");
            total+=quantity*price;
            result.add(obj(identifier,key,"quantity",quantity,"unitPrice",price));
        }
        return new Extras(result,total);
    }

    private static String status(JsonObject row,JsonObject coupon) {
        var state=str(coupon,"status");
        var flight=rows(child(row,"booking"),"flights").get((int)num(coupon,"sequence")-1);
        return state.equals("OPEN")&&!time(str(flight,"departTime")).isAfter(now())?"EXPIRED":state;
    }

    private static JsonObject completed(long amount) { return obj("amount",amount,"status","COMPLETED"); }

    private static void transaction(JsonObject state,Accounts.User user,String kind,long amount,JsonElement booking,JsonElement ticket) {
        items(state,"transactions").add(obj("userId",user.id(),"transactionId","TX-"+token(8),"kind",kind,"amount",amount,
            "status","COMPLETED","bookingId",booking,"ticketNumber",ticket,"createdAt",now().toString()));
    }

    private static void refresh(JsonObject row) {
        var booking=child(row,"booking");
        var flights=rows(booking,"flights");
        var tickets=rows(row,"tickets");
        for(int i=0;i<flights.size();i++) {
            final int index=i;
            if(tickets.stream().allMatch(ticket->str(rows(ticket,"coupons").get(index),"status").equals("CANCELLED")))
                flights.get(i).addProperty("status","CANCELLED");
        }
        if(flights.stream().allMatch(flight->str(flight,"status").equals("CANCELLED"))) booking.addProperty("status","CANCELLED");
    }

    private static long release(JsonObject state,JsonObject row,JsonObject ticket,JsonObject coupon) {
        var number=str(ticket,"ticketNumber");
        var allocation=items(child(row,"allocations"),number).get((int)num(coupon,"sequence")-1).getAsJsonObject();
        var sold=child(state,"sold");
        for(var value:items(allocation,"keys")) {
            String key=value.getAsString();
            sold.addProperty(key,num(sold,key)-1);
        }
        coupon.addProperty("status","CANCELLED");
        return num(allocation,"amount");
    }

    private static void credit(JsonObject state,Accounts.User user,JsonObject row,JsonObject ticket,long amount) {
        var account=Accounts.account(state,user);
        account.addProperty("balance",num(account,"balance")+amount);
        if(amount>0) transaction(state,user,"REFUND",amount,child(row,"booking").get("bookingId"),ticket.get("ticketNumber"));
    }

    private record Ticket(JsonObject row,JsonObject ticket) {}

    private static Ticket ticket(JsonObject state,Accounts.User user,String serial) {
        for(var row:entries(state,"bookings")) {
            if(!user.id().equals(str(child(row,"booking"),"userId"))) continue;
            for(var ticket:rows(row,"tickets")) if(serial.equals(str(ticket,"ticketNumber"))) return new Ticket(row,ticket);
        }
        throw error(404,"E_TICKET_NOT_FOUND");
    }

    JsonObject change(JsonObject request,Accounts.User user) {
        var serial=text(request,"ticketNumber",13);
        var key=operation(user,"CHANGE_TICKET",request);
        var replacement=object(request,"booking");
        var input=obj("ticketNumber",serial,"booking",replacement);
        return database.transact(state->{
            var existing=prior(state,key,input);
            if(existing!=null) return existing;
            var ref=ticket(state,user,serial);
            var coupons=rows(ref.ticket(),"coupons");
            if(coupons.stream().anyMatch(coupon->!status(ref.row(),coupon).equals("OPEN"))) throw error(409,"E_NOT_CHANGEABLE");
            var traveler=child(ref.ticket(),"passenger").deepCopy();
            if(replacement.has("addOns")) traveler.add("addOns",array(replacement,"addOns",6));
            var draft=obj("flights",array(replacement,"flights",6),"passengers",arr(traveler),"contact",child(ref.row(),"booking").get("contact"));
            long refund=0;
            for(var coupon:coupons) refund+=release(state,ref.row(),ref.ticket(),coupon);
            refresh(ref.row());
            credit(state,user,ref.row(),ref.ticket(),refund);
            var reply=purchase(state,draft,user);
            var updated=child(child(state,"bookings"),str(reply,"bookingId"));
            reply.add("ticketNumber",rows(updated,"tickets").get(0).get("ticketNumber"));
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
            var ref=ticket(state,user,serial);
            long amount=0;
            boolean changed=false;
            for(var coupon:rows(ref.ticket(),"coupons")) if(status(ref.row(),coupon).equals("OPEN")) {
                amount+=release(state,ref.row(),ref.ticket(),coupon);
                changed=true;
            }
            if(!changed) throw error(409,"E_NOT_CANCELLABLE");
            refresh(ref.row());
            credit(state,user,ref.row(),ref.ticket(),amount);
            return remember(state,key,input,obj("ticketNumber",serial,"status","CANCELLED","balance",num(Accounts.account(state,user),"balance"),
                "transaction",amount>0?completed(amount):JsonNull.INSTANCE));
        });
    }

    JsonObject flightImpact(JsonObject request) {
        var id=text(request,"flightId",80);
        var state=database.read();
        var flight=Catalog.flight(state,id);
        int bookings=0,tickets=0,coupons=0;
        long refund=0;
        for(var row:entries(state,"bookings")) {
            boolean bookingHit=false;
            for(var ticket:rows(row,"tickets")) {
                boolean ticketHit=false;
                for(var coupon:rows(ticket,"coupons")) {
                    if(id.equals(str(child(coupon,"flight"),"flightId"))&&status(row,coupon).equals("OPEN")) {
                        var allocation=items(child(row,"allocations"),str(ticket,"ticketNumber"))
                            .get((int)num(coupon,"sequence")-1).getAsJsonObject();
                        refund+=num(allocation,"amount");
                        ++coupons;
                        ticketHit=true;
                        bookingHit=true;
                    }
                }
                if(ticketHit) ++tickets;
            }
            if(bookingHit) ++bookings;
        }
        return obj("flightId",id,"status",str(flight,"status"),"affectedBookings",bookings,
            "affectedTickets",tickets,"affectedCoupons",coupons,"estimatedRefund",refund);
    }

    JsonObject cancelFlight(JsonObject request) {
        var id=text(request,"flightId",80);
        var reason=text(request,"reason",200);
        return database.transact(state->{
            var flight=Catalog.flight(state,id);
            if(str(flight,"status").equals("CANCELLED")) return obj("flightId",id,"status","CANCELLED","affectedBookings",0);
            if(str(flight,"status").equals("LANDED")) throw error(409,"E_NOT_CANCELLABLE");
            Catalog.notifyFlight(state,id,obj("status","CANCELLED","reason",reason));
            flight.addProperty("status","CANCELLED");
            var users=new HashMap<String,Accounts.User>();
            for(var account:entries(state,"users")) {
                var user=Accounts.identity(account).user();
                users.put(user.id(),user);
            }
            int count=0;
            for(var row:entries(state,"bookings")) {
                var user=users.get(str(child(row,"booking"),"userId"));
                if(user==null) continue;
                boolean changed=false;
                for(var ticket:rows(row,"tickets")) {
                    long refund=0;
                    for(var coupon:rows(ticket,"coupons"))
                        if(id.equals(str(child(coupon,"flight"),"flightId"))&&status(row,coupon).equals("OPEN")) {
                            refund+=release(state,row,ticket,coupon);
                            changed=true;
                        }
                    if(refund>0) credit(state,user,row,ticket,refund);
                }
                if(changed) { refresh(row); ++count; }
            }
            return obj("flightId",id,"status","CANCELLED","affectedBookings",count);
        });
    }

    private static JsonObject ticketView(JsonObject row,JsonObject source,boolean published) {
        var ticket=source.deepCopy();
        for(var coupon:rows(ticket,"coupons")) {
            coupon.addProperty("status",status(row,coupon));
            if(published) {
                var flight=rows(child(row,"booking"),"flights").get((int)num(coupon,"sequence")-1);
                child(coupon,"flight").add("flightNumber",flight.get("flightNumber"));
                child(coupon,"flight").remove("flightId");
            }
        }
        return ticket;
    }

    JsonObject get(JsonObject request,Accounts.User user) {
        var row=child(child(database.read(),"bookings"),text(request,"bookingId",32));
        if(row==null||!user.id().equals(str(child(row,"booking"),"userId"))) throw error(404,"E_BOOKING_NOT_FOUND");
        var ticketRows=rows(row,"tickets").stream().map(ticket->ticketView(row,ticket,false)).toList();
        var reply=obj("booking",row.get("booking"));
        int budget=FRAME_LIMIT-512-bytes(reply);
        if(budget<=0) throw error(500,"E_RESPONSE_TOO_LARGE");
        page(ticketRows,request,"tickets",budget).entrySet().forEach(e->reply.add(e.getKey(),e.getValue()));
        return reply;
    }

    JsonObject list(JsonObject request,Accounts.User user) {
        var filter=request.has("status")?text(request,"status",20):"";
        var previews=new ArrayList<JsonObject>();
        for(var row:entries(database.read(),"bookings")) {
            var booking=child(row,"booking");
            if(!user.id().equals(str(booking,"userId"))||!filter.isEmpty()&&!filter.equals(str(booking,"status"))) continue;
            var flights=rows(booking,"flights");
            var from=str(flights.get(0),"origin");
            var to=str(flights.get(flights.size()-1),"destination");
            previews.add(obj("bookingId",booking.get("bookingId"),"type",from.equals(to)?"RETURN":"ONEWAY",
                "status",booking.get("status"),"passengerCount",items(booking,"passengers").size(),
                "createdAt",booking.get("createdAt"),"origin",from,"destination",to));
        }
        sort(previews,"createdAt","bookingId");
        return page(previews,request,"bookings");
    }

    JsonObject tickets(JsonObject request,Accounts.User user) {
        var tickets=new ArrayList<JsonObject>();
        for(var row:entries(database.read(),"bookings")) if(user.id().equals(str(child(row,"booking"),"userId")))
            for(var ticket:rows(row,"tickets")) tickets.add(ticketView(row,ticket,true));
        sort(tickets,"issuedAt","ticketNumber");
        return page(tickets,request,"tickets");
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
