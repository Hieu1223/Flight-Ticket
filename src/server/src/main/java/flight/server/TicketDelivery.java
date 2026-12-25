package flight.server;

import com.google.gson.JsonObject;
import jakarta.mail.*;
import jakarta.mail.internet.*;

import java.net.URI;
import java.time.Instant;
import java.util.*;

import static flight.server.Wire.*;

final class TicketDelivery implements Runnable {
    private final Database database;
    private final MessageLog log;
    private final URI relay;
    private final String sender=env("FLIGHT_SMTP_FROM","");
    private final String user=env("FLIGHT_SMTP_USER","");
    private final String password=env("FLIGHT_SMTP_PASSWORD","");
    private final String caFile=env("FLIGHT_SMTP_CA_FILE","").isEmpty()
        ? "" : configuredPath("FLIGHT_SMTP_CA_FILE","").toString();
    private final boolean local=env("FLIGHT_SMTP_LOCAL_RELAY","0").equals("1");

    TicketDelivery(Database database,MessageLog log) {
        this.database=database;
        this.log=log;
        var url=env("FLIGHT_SMTP_URL","");
        relay=url.isEmpty()?null:URI.create(url);
        if(relay!=null) {
            if(!Set.of("smtp","smtps").contains(relay.getScheme())||relay.getHost()==null||!email(sender))
                throw new IllegalArgumentException("Invalid SMTP configuration");
            if(local&&(!relay.getScheme().equals("smtp")||!relay.getHost().equals("127.0.0.1")
                ||relay.getPort()<1||!user.isEmpty()||!password.isEmpty())) throw new IllegalArgumentException("Invalid local SMTP relay");
        }
    }

    static void enqueue(JsonObject state,String email,JsonObject booking,JsonObject ticket) {
        items(state,"delivery").add(obj("email",email,"bookingId",booking.get("bookingId"),
            "ticketNumber",ticket.get("ticketNumber"),"flights",booking.get("flights").deepCopy(),"status","PENDING"));
    }

    @Override public void run() {
        if(relay==null) return;
        var retries=new HashMap<String,Instant>();
        while(!Thread.currentThread().isInterrupted()) {
            try {
                var batch=database.pendingDeliveries();
                for(var entry:batch.pending()) {
                    if(Thread.currentThread().isInterrupted()) return;
                    var id=str(entry,"ticketNumber");
                    if(retries.getOrDefault(id,Instant.EPOCH).isAfter(now())) continue;
                    try {
                        send(entry);
                        database.transact(state->{
                            for(var current:rows(state,"delivery")) if(id.equals(str(current,"ticketNumber"))) {
                                current.addProperty("status","SENT");
                                break;
                            }
                            return null;
                        });
                        retries.remove(id);
                    } catch(Exception error) {
                        retries.put(id,now().plusSeconds(60));
                        log.record(null,"ERROR",obj("component","Ticket email","ticketNumber",id,"error",error.toString()),false);
                    }
                }
                database.awaitDelivery(batch.total(),retries.isEmpty()?60_000:2_000);
            } catch(InterruptedException stop) { Thread.currentThread().interrupt(); }
        }
    }

    private void send(com.google.gson.JsonObject entry) throws Exception {
        var protocol=relay.getScheme();
        var prefix="mail."+protocol+".";
        var properties=new Properties();
        properties.put("mail.transport.protocol",protocol);
        properties.put(prefix+"connectiontimeout","8000");
        properties.put(prefix+"timeout","15000");
        properties.put(prefix+"writetimeout","15000");
        if(!local) {
            properties.put(prefix+"ssl.checkserveridentity","true");
            if(protocol.equals("smtp")) {
                properties.put(prefix+"starttls.enable","true");
                properties.put(prefix+"starttls.required","true");
            }
            if(!caFile.isEmpty()) properties.put(prefix+"ssl.socketFactory",trust(caFile));
        }
        if(!user.isEmpty()) properties.put(prefix+"auth","true");
        var session=jakarta.mail.Session.getInstance(properties);
        var id=str(entry,"ticketNumber");
        var message=new MimeMessage(session) {
            @Override protected void updateMessageID() throws MessagingException {
                setHeader("Message-ID","<"+id+".flight-ticket@"+sender.substring(sender.indexOf('@')+1)+">");
            }
        };
        message.setFrom(new InternetAddress(sender,true));
        message.setRecipients(Message.RecipientType.TO,InternetAddress.parse(str(entry,"email"),true));
        message.setSentDate(new Date());
        message.setSubject("Booking confirmed: "+str(entry,"bookingId")+" · Ticket "+id,"UTF-8");
        message.setText(confirmation(entry),"UTF-8");
        try(Transport transport=session.getTransport(protocol)) {
            transport.connect(relay.getHost(),relay.getPort(),user.isEmpty()?null:user,password.isEmpty()?null:password);
            message.saveChanges();
            transport.sendMessage(message,message.getAllRecipients());
        }
    }

    private static String confirmation(JsonObject entry) {
        var text=new StringBuilder("Your flight booking is confirmed.\n\nBooking reference: ")
            .append(str(entry,"bookingId")).append("\nTicket number: ").append(str(entry,"ticketNumber")).append('\n');
        if(entry.has("flights")) {
            text.append("\nItinerary\n");
            for(var flight:rows(entry,"flights")) {
                text.append(str(flight,"flightNumber")).append("  ").append(str(flight,"origin"))
                    .append(" → ").append(str(flight,"destination")).append("  ").append(str(flight,"classType"))
                    .append("\n  Departs: ").append(str(flight,"departTime"))
                    .append("\n  Arrives: ").append(str(flight,"arriveTime")).append('\n');
            }
        }
        return text.toString();
    }

    private static javax.net.ssl.SSLSocketFactory trust(String path) throws Exception {
        var store=java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
        store.load(null,null);
        try(var file=java.nio.file.Files.newInputStream(java.nio.file.Path.of(path))) {
            var certificates=java.security.cert.CertificateFactory.getInstance("X.509").generateCertificates(file);
            int index=0;
            for(var certificate:certificates) store.setCertificateEntry(Integer.toString(index++),certificate);
        }
        var managers=javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
        managers.init(store);
        var context=javax.net.ssl.SSLContext.getInstance("TLS");
        context.init(null,managers.getTrustManagers(),null);
        return context.getSocketFactory();
    }
}
