package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.Component;
import java.util.ArrayList;

import static flight.client.Jsons.*;

final class FlightDetails {
    private FlightDetails() {}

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
