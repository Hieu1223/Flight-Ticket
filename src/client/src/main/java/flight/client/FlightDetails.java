package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.Component;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Map;

import static flight.client.Jsons.*;

final class FlightDetails {
    private static final Map<String, String> AIRLINES = Map.of(
        "VN", "Vietnam Airlines", "VJ", "Vietjet Air", "QH", "Bamboo Airways",
        "NH", "ANA", "JL", "Japan Airlines", "CX", "Cathay Pacific",
        "TG", "Thai Airways", "SQ", "Singapore Airlines", "UA", "United Airlines");
    private static final DateTimeFormatter FLIGHT_TIME = DateTimeFormatter.ofPattern("dd/MM/uuuu HH:mm XXX");

    private FlightDetails() {}

    static String airlineName(String code) { return AIRLINES.getOrDefault(code, code); }

    static void showSearch(Component parent, JsonObject flight, String origin, String destination, String fare, Runnable select) {
        var departure = OffsetDateTime.parse(str(flight, "departTime"));
        var arrival = OffsetDateTime.parse(str(flight, "arriveTime"));
        long minutes = Duration.between(departure, arrival).toMinutes();
        int stops = Math.max(0, rows(flight, "legs").size() - 1);
        var panel = Ui.stack(Ui.form(
            "Airline", new JLabel(airlineName(str(flight, "airline"))),
            "Route", new JLabel(origin + " → " + destination),
            "Departs", new JLabel(FLIGHT_TIME.format(departure)),
            "Arrives", new JLabel(FLIGHT_TIME.format(arrival)),
            "Duration", new JLabel(minutes / 60 + "h " + minutes % 60 + "m · "
                + (stops == 0 ? "Nonstop" : stops + (stops == 1 ? " stop" : " stops")))));
        if (!fare.isBlank()) panel.add(Ui.form("Fare", new JLabel(fare)));
        var baggage = rows(flight, "baggageOptions");
        if (!baggage.isEmpty()) panel.add(Ui.form("Checked baggage options", new JLabel(String.join(", ", baggage.stream()
            .map(option -> num(option, "weightKg") + " kg · " + vnd(num(option, "price"))).toList()))));
        String note = str(flight, "airlineNote");
        if (!note.isBlank()) {
            var text = new JTextArea(note, 2, 36);
            text.setEditable(false);
            text.setLineWrap(true);
            text.setWrapStyleWord(true);
            panel.add(new JScrollPane(text));
        }
        Object[] options = select == null ? new Object[]{"Close"} : new Object[]{"Select", "Close"};
        int choice = JOptionPane.showOptionDialog(parent, panel, "Flight " + str(flight, "flightNumber"),
            JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
        if (select != null && choice == 0) select.run();
    }

    static void show(Component parent, JsonObject flight) {
        String[] journey = {"Leg", "Origin", "Destination", "Departure", "Arrival"};
        String[] fares = {"Class", "Available seats", "Fare"};
        String[] addOns = {"Add-on", "Price"};
        var journeyTable = Ui.table(journey);
        var fareTable = Ui.table(fares);
        var addOnTable = Ui.table(addOns);
        Ui.model(journeyTable, journey, rows(flight, "legs").stream().map(leg -> new Object[]{
            num(leg, "position"), str(leg, "origin"), str(leg, "destination"), str(leg, "departTime"), str(leg, "arriveTime")}).toList());
        Ui.model(fareTable, fares, rows(flight, "classes").stream().map(row -> new Object[]{
            str(row, "classType"), num(row, "seatCount"), vnd(num(row, "price"))}).toList());
        var options = new ArrayList<Object[]>();
        for (var row : rows(flight, "baggageOptions")) options.add(new Object[]{num(row, "weightKg") + " kg", vnd(num(row, "price"))});
        for (var row : rows(flight, "extraServiceOptions")) options.add(new Object[]{str(row, "name"), vnd(num(row, "price"))});
        Ui.model(addOnTable, addOns, options);
        var panel = Ui.stack(Ui.row(new JLabel(str(flight, "airline")), new JLabel(str(flight, "status"))),
            Ui.tableScroll(journeyTable, 140), Ui.tableScroll(fareTable, 120));
        if (!options.isEmpty()) panel.add(Ui.tableScroll(addOnTable, 110));
        var note = str(flight, "airlineNote");
        if (!note.isEmpty()) {
            var text = new JTextArea(note, 2, 50);
            text.setEditable(false);
            text.setLineWrap(true);
            text.setWrapStyleWord(true);
            panel.add(new JScrollPane(text));
        }
        Ui.show(parent, str(flight, "flightNumber") + " · " + route(flight), panel);
    }
}
