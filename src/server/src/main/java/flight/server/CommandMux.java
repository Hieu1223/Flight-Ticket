package flight.server;

import com.google.gson.JsonObject;

import static flight.server.Wire.*;

final class CommandMux {
    private final Database database;
    private final Accounts accounts;
    private final Catalog catalog;
    private final Bookings bookings;

    CommandMux(Database database) {
        this.database=database;
        accounts=new Accounts(database);
        catalog=new Catalog(database);
        bookings=new Bookings(database);
    }

    JsonObject dispatch(String command,JsonObject request,Session session,String requestId) {
        if(!session.active()) throw error(401,"E_SESSION_INVALID");
        return switch(command) {
            case "REGISTER","LOGIN" -> {
                authenticate(command,request,session,requestId);
                yield null;
            }
            case "LOGOUT" -> {
                session.logout(requestId);
                yield null;
            }
            case "LIST_AIRPORTS" -> catalog.airports(request);
            case "LIST_AIRLINES" -> catalog.airlines(request);
            case "SEARCH_FLIGHTS" -> catalog.search(request);
            case "GET_FLIGHT_STATS" -> catalog.stats(request);
            case "GET_FLIGHT" -> catalog.details(request,session.user());
            default -> authenticated(command,request,session);
        };
    }

    private static final Object AUTHENTICATION=new Object();

    private void authenticate(String command,JsonObject request,Session session,String requestId) {
        synchronized(AUTHENTICATION) {
            if(session.user()!=null) throw error(403,"E_ALREADY_LOGGED_IN");
            var identity=command.equals("REGISTER")?accounts.register(request):accounts.login(request);
            session.authenticate(identity.user(),requestId,identity.reply());
        }
    }

    private JsonObject authenticated(String command,JsonObject request,Session session) {
        var user=session.user();
        if(user==null) throw error(401,"E_NOT_AUTHENTICATED");
        return switch(command) {
            case "LIST_FLIGHTS" -> {
                if(!user.admin()) throw error(403,"E_FORBIDDEN");
                yield catalog.listFlights(request);
            }
            case "GET_FLIGHT_IMPACT" -> {
                if(!user.admin()) throw error(403,"E_FORBIDDEN");
                yield bookings.flightImpact(request);
            }
            case "RESERVE_BOOKING" -> bookings.reserve(request,user);
            case "GET_BOOKING" -> bookings.get(request,user);
            case "LIST_BOOKINGS" -> bookings.list(request,user);
            case "LIST_TICKETS" -> bookings.tickets(request,user);
            case "CANCEL_TICKET" -> bookings.cancel(request,user);
            case "CHANGE_TICKET" -> bookings.change(request,user);
            case "GET_BALANCE" -> bookings.balance(user);
            case "GET_TRANSACTION_HISTORY" -> bookings.history(request,user);
            case "GET_NOTIFICATION_HISTORY" -> database.notificationHistory(user.id(),request);
            case "CREATE_FLIGHT","UPDATE_FLIGHT","CANCEL_FLIGHT" -> {
                if(!user.admin()) throw error(403,"E_FORBIDDEN");
                yield switch(command) {
                    case "CREATE_FLIGHT" -> catalog.create(request);
                    case "UPDATE_FLIGHT" -> catalog.update(request);
                    default -> bookings.cancelFlight(request);
                };
            }
            default -> throw error(400,"E_UNKNOWN_TYPE");
        };
    }
}
