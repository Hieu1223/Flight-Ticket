package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import java.awt.*;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static flight.client.Jsons.*;

final class FlightSearch {
    private static final String[] COLUMNS = {"Airline", "Flight", "Time"};
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final int PAGE_SIZE = 8;

    final JPanel page;
    private final FlightWindow window;
    private final JComboBox<Airport> origin = new JComboBox<>();
    private final JComboBox<Airport> destination = new JComboBox<>();
    private final DateField outboundDate = new DateField(LocalDate.now().plusDays(1).toString(), 10);
    private final DateField returnDate = new DateField(LocalDate.now().plusDays(3).toString(), 10);
    private final JLabel outboundDateLabel = new JLabel("Date");
    private final JPanel returnDateField;
    private final Ui.Stepper passengers = new Ui.Stepper(1, 1, 6, this::onPassengersChanged);
    private final JRadioButton oneWay = new JRadioButton("One-way", true);
    private final JRadioButton returnTrip = new JRadioButton("Return");
    private final JTable flights = Ui.table(COLUMNS);
    private final JComboBox<Fare> cabin = new JComboBox<>();
    private final JLabel tripTitle = Ui.title("Your selection");
    private final JLabel tripTotal = new JLabel("");
    private final JLabel resultsTitle = new JLabel("Results · double-click a flight for details");
    private final JButton select = Ui.navButton("Select", this::selectCurrentFare);
    private final JButton continueBooking = Ui.primaryButton("Continue", this::checkout);
    private final JButton previous = Ui.navButton("Previous", this::previousPage);
    private final JButton compare = Ui.navButton("Compare", this::compareFlights);
    private final JButton next = Ui.navButton("Next", this::nextPage);
    private final JToggleButton outboundSlot = new JToggleButton("Outbound", true);
    private final JToggleButton returnSlot = new JToggleButton("Return");
    private final JPanel outboundCard = new JPanel(new BorderLayout(0, 8));
    private final JPanel returnCard = new JPanel(new BorderLayout(0, 8));
    private final ArrayDeque<Integer> offsets = new ArrayDeque<>();
    private List<JsonObject> results = List.of();
    private JsonObject filter;
    private Fare outbound;
    private Fare returning;
    private JsonObject exchange;
    private int offset;
    private int pageFlights;
    private long searchVersion;
    private boolean syncingCabin;

    FlightSearch(FlightWindow window) {
        this.window = window;
        origin.setPrototypeDisplayValue(new Airport("SGN", "Ho Chi Minh City"));
        destination.setPrototypeDisplayValue(new Airport("SGN", "Ho Chi Minh City"));
        var trip = new ButtonGroup();
        trip.add(oneWay);
        trip.add(returnTrip);
        oneWay.addActionListener(event -> changeTripType());
        returnTrip.addActionListener(event -> changeTripType());
        flights.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        flights.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) showCabins();
        });
        flights.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) {
                    int row = flights.rowAtPoint(event.getPoint());
                    if (row >= 0) {
                        flights.setRowSelectionInterval(row, row);
                        showCabins();
                        showFlight();
                    }
                }
            }
        });
        cabin.setPreferredSize(new Dimension(340, 32));
        cabin.addActionListener(event -> onCabinChanged());
        outboundDate.addActionListener(event -> search());
        returnDate.addActionListener(event -> {
            if (isReturn() && outbound != null) {
                returnSlot.setSelected(true);
                renderSelection();
                searchReturnLeg();
            } else {
                search();
            }
        });
        var slots = new ButtonGroup();
        slots.add(outboundSlot);
        slots.add(returnSlot);
        outboundSlot.addActionListener(event -> onSlotChanged());
        returnSlot.addActionListener(event -> onSlotChanged());

        var routeBox = new JPanel(new GridBagLayout());
        routeBox.setOpaque(true);
        routeBox.setBackground(Color.WHITE);
        routeBox.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(206, 215, 226)),
            BorderFactory.createEmptyBorder(8, 10, 10, 10)));
        var rc = new GridBagConstraints();
        rc.fill = GridBagConstraints.HORIZONTAL;
        rc.gridy = 0;
        rc.gridx = 0;
        rc.weightx = 1;
        routeBox.add(Ui.field("From", origin), rc);
        rc.gridx = 1;
        rc.weightx = 0;
        rc.insets = new Insets(18, 8, 0, 8);
        rc.anchor = GridBagConstraints.SOUTH;
        routeBox.add(Ui.iconButton(Ui.swapIcon(Ui.BLUE), "Swap airports", this::swapAirports), rc);
        rc.gridx = 2;
        rc.weightx = 1;
        rc.insets = new Insets(0, 0, 0, 0);
        rc.anchor = GridBagConstraints.CENTER;
        routeBox.add(Ui.field("To", destination), rc);

        var outboundDateField = new JPanel(new BorderLayout(0, 4));
        outboundDateField.setOpaque(false);
        outboundDateLabel.setLabelFor(outboundDate);
        outboundDateField.add(outboundDateLabel, BorderLayout.NORTH);
        outboundDateField.add(outboundDate, BorderLayout.CENTER);

        returnDateField = Ui.field("Return date", returnDate);
        returnDateField.setVisible(false);

        var datesAndPax = new JPanel(new GridBagLayout());
        datesAndPax.setOpaque(false);
        var dc = new GridBagConstraints();
        dc.fill = GridBagConstraints.HORIZONTAL;
        dc.gridy = 0;
        dc.gridx = 0;
        dc.weightx = 1;
        datesAndPax.add(outboundDateField, dc);
        dc.gridx = 1;
        dc.weightx = 1;
        dc.insets = new Insets(0, 12, 0, 0);
        datesAndPax.add(returnDateField, dc);
        dc.gridx = 2;
        dc.weightx = 0;
        dc.insets = new Insets(0, 16, 0, 0);
        datesAndPax.add(Ui.field("Passengers", passengers), dc);

        var controls = Ui.stack(
            Ui.title("Search flights"),
            Ui.row(new JLabel("Trip"), oneWay, returnTrip),
            routeBox,
            Box.createVerticalStrut(8),
            datesAndPax,
            Box.createVerticalStrut(8),
            Ui.row(Ui.primaryButton("Search", this::search)));

        var table = new JPanel(new BorderLayout(0, 5));
        table.setOpaque(false);
        table.add(resultsTitle, BorderLayout.NORTH);
        var flightScroll = new JScrollPane(flights);
        flightScroll.setPreferredSize(new Dimension(465, 255));
        table.add(flightScroll, BorderLayout.CENTER);
        table.add(Ui.stack(Ui.row(Ui.field("Cabin and fare", cabin)), Ui.row(select, compare), Ui.row(previous, next)),
            BorderLayout.SOUTH);

        var selection = Ui.stack(outboundCard, Box.createVerticalStrut(10), returnCard);
        var selectionArea = new JPanel(new BorderLayout());
        selectionArea.setOpaque(false);
        selectionArea.add(selection, BorderLayout.NORTH);
        tripTotal.setFont(Ui.FONT.deriveFont(Font.BOLD, 15f));
        tripTotal.setForeground(Ui.INK);
        var rightFooter = new JPanel(new BorderLayout(10, 0));
        rightFooter.setOpaque(false);
        rightFooter.add(tripTotal, BorderLayout.WEST);
        rightFooter.add(continueBooking, BorderLayout.EAST);
        var left = Ui.page(controls, table, null);
        var right = Ui.page(tripTitle, selectionArea, rightFooter);
        left.setMinimumSize(new Dimension(460, 0));
        right.setMinimumSize(new Dimension(320, 0));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setContinuousLayout(true);
        split.setResizeWeight(.56);
        split.setDividerLocation(560);
        split.setBorder(null);
        page = new JPanel(new BorderLayout());
        page.add(split);
        renderSelection();
        updateButtons();
    }

    void loadAirports() {
        if (origin.getItemCount() > 0) return;
        window.submit(() -> {
            var airports = new ArrayList<Airport>();
            for (int offset = 0;;) {
                var page = rows(window.call("LIST_AIRPORTS", obj("offset", offset, "limit", 50)), "airports");
                if (page.isEmpty()) break;
                for (var row : page) airports.add(new Airport(str(row, "iataCode"), str(row, "city")));
                offset += page.size();
            }
            var names = new java.util.HashMap<String, String>();
            for (int offset = 0;;) {
                var page = rows(window.call("LIST_AIRLINES", obj("offset", offset, "limit", 50)), "airlines");
                if (page.isEmpty()) break;
                for (var row : page) {
                    String code = str(row, "code");
                    String name = str(row, "name");
                    if (!code.isEmpty() && !name.isEmpty()) names.put(code, name);
                }
                offset += page.size();
            }
            FlightDetails.setAirlines(names);
            return airports;
        }, airports -> {
            for (var airport : airports) {
                origin.addItem(airport);
                destination.addItem(airport);
            }
            if (airports.size() > 0) origin.setSelectedIndex(0);
            if (airports.size() > 1) destination.setSelectedIndex(1);
        });
    }

    private boolean isReturn() { return returnTrip.isSelected(); }

    private int passengerCount() { return passengers.value(); }

    private void onPassengersChanged() {
        updateButtons();
        renderSelection();
    }

    private void swapAirports() {
        var from = origin.getSelectedItem();
        origin.setSelectedItem(destination.getSelectedItem());
        destination.setSelectedItem(from);

    }

    private void changeTripType() {
        outboundDateLabel.setText(isReturn() ? "Outbound date" : "Date");
        returnDateField.setVisible(isReturn());
        if (!isReturn()) {
            outboundSlot.setSelected(true);
        } else if (outbound != null && returning == null) {
            returnSlot.setSelected(true);
        }
        renderSelection();
        page.revalidate();
        page.repaint();
    }

    private void onSlotChanged() {
        renderSelection();
        if (window.isBusy()) return;
        if (isReturn() && returnSlot.isSelected() && outbound != null) {
            String expOrigin = str(outbound.preview(), "destination");
            String expDest = str(outbound.preview(), "origin");
            if (filter == null || !expOrigin.equals(str(filter, "origin")) || !expDest.equals(str(filter, "destination"))) {
                searchReturnLeg();
            }
        } else if (outboundSlot.isSelected()) {
            var from = (Airport) origin.getSelectedItem();
            var to = (Airport) destination.getSelectedItem();
            if (from != null && to != null && filter != null
                && to.code().equals(str(filter, "origin")) && from.code().equals(str(filter, "destination"))) {
                searchOutboundLeg(from, to);
            }
        }
    }

    void exchange(JsonObject ticket) {
        clearTrip();
        exchange = ticket;
        passengers.setValue(1);
        passengers.setEnabled(false);
        returnTrip.setEnabled(false);
        tripTitle.setText("Change ticket " + str(ticket, "ticketNumber"));
        loadAirports();
    }

    void clearTrip() {
        exchange = null;
        outbound = null;
        returning = null;
        oneWay.setSelected(true);
        outboundDateLabel.setText("Date");
        returnDateField.setVisible(false);
        passengers.setValue(1);
        passengers.setEnabled(true);
        returnTrip.setEnabled(true);
        outboundSlot.setSelected(true);
        tripTitle.setText("Your selection");
        invalidateResults();
        resultsTitle.setText("Results · double-click a flight for details");
        renderSelection();
    }

    private void search() {
        if (window.isBusy()) return;
        if (origin.getItemCount() == 0) {
            loadAirports();
            return;
        }
        var from = (Airport) origin.getSelectedItem();
        var to = (Airport) destination.getSelectedItem();
        if (from == null || to == null || from.equals(to)) {
            window.status("Choose two different airports");
            return;
        }
        var outDate = DateField.parseFlexible(outboundDate.getText());
        if (outDate == null) {
            window.status("Enter a valid outbound date (YYYY-MM-DD or DD/MM/YYYY)");
            return;
        }
        outboundDate.setText(outDate.toString());
        if (isReturn()) {
            var retDate = DateField.parseFlexible(returnDate.getText());
            if (retDate == null) {
                window.status("Enter a valid return date (YYYY-MM-DD or DD/MM/YYYY)");
                return;
            }
            if (retDate.isBefore(outDate)) {
                window.status("Return date must be on or after outbound date");
                return;
            }
            returnDate.setText(retDate.toString());
            if (returnSlot.isSelected() && outbound != null
                && str(outbound.preview(), "origin").equals(from.code())
                && str(outbound.preview(), "destination").equals(to.code())) {
                searchReturnLeg();
                return;
            }
        }
        outboundSlot.setSelected(true);
        renderSelection();
        searchOutboundLeg(from, to);
    }

    private void searchOutboundLeg(Airport from, Airport to) {
        var outDate = DateField.parseFlexible(outboundDate.getText());
        if (outDate == null) return;
        outboundDate.setText(outDate.toString());
        invalidateResults();
        load(obj("origin", from.code(), "destination", to.code(), "departDate", outDate.toString()), 0, () -> {});
    }

    private void searchReturnLeg() {
        if (outbound == null) return;
        String retOrigin = str(outbound.preview(), "destination");
        String retDest = str(outbound.preview(), "origin");
        var outArrival = OffsetDateTime.parse(str(outbound.preview(), "arriveTime")).toLocalDate();
        var retDate = DateField.parseFlexible(returnDate.getText());
        if (retDate == null || retDate.isBefore(outArrival)) {
            retDate = outArrival.plusDays(1);
            returnDate.setText(retDate.toString());
        } else {
            returnDate.setText(retDate.toString());
        }
        invalidateResults();
        load(obj("origin", retOrigin, "destination", retDest, "departDate", retDate.toString()), 0, () -> {});
    }

    private void previousPage() {
        if (filter != null && !offsets.isEmpty()) load(filter, offsets.peek(), offsets::pop);
    }

    private void nextPage() {
        if (filter == null || pageFlights == 0) return;
        int preceding = offset;
        load(filter, offset + pageFlights, () -> offsets.push(preceding));
    }

    private void load(JsonObject criteria, int start, Runnable navigation) {
        if (window.isBusy()) return;
        var request = obj("filter", criteria, "offset", start, "limit", PAGE_SIZE);
        long version = searchVersion;
        window.submit(() -> window.call("SEARCH_FLIGHTS", request), reply -> {
            if (version != searchVersion) return;
            var page = rows(reply, "flights");
            results = page;
            filter = criteria;
            offset = start;
            pageFlights = page.size();
            navigation.run();
            flights.clearSelection();
            Ui.model(flights, COLUMNS, results.stream().map(flight -> new Object[]{
                FlightDetails.airlineName(str(flight, "airline")), str(flight, "flightNumber"), clock(flight, "departTime")
            }).toList());
            String routeText = str(criteria, "origin") + " → " + str(criteria, "destination") + " (" + str(criteria, "departDate") + ")";
            if (isReturn()) {
                String stepPrefix = returnSlot.isSelected() ? "Step 2: Return · " : "Step 1: Outbound · ";
                resultsTitle.setText(stepPrefix + routeText + " · double-click for details");
            } else {
                resultsTitle.setText("Results · " + routeText + " · double-click for details");
            }
            if (!results.isEmpty()) {
                int initialRow = 0;
                if (isReturn() && returnSlot.isSelected() && outbound != null) {
                    for (int i = 0; i < results.size(); i++) {
                        if (connects(outbound.preview(), results.get(i))) {
                            initialRow = i;
                            break;
                        }
                    }
                }
                flights.setRowSelectionInterval(initialRow, initialRow);
            } else {
                window.status("No flights found on this page");
            }
            showCabins();
        });
    }

    private void invalidateResults() {
        ++searchVersion;
        results = List.of();
        filter = null;
        pageFlights = 0;
        offsets.clear();
        flights.clearSelection();
        Ui.model(flights, COLUMNS, List.of());
        showCabins();
    }

    private void showCabins() {
        int selected = flights.getSelectedRow();
        var items = new DefaultComboBoxModel<Fare>();
        syncingCabin = true;
        try {
            if (flights.getSelectedRowCount() == 1 && selected >= 0 && flights.convertRowIndexToModel(selected) < results.size()) {
                var flight = results.get(flights.convertRowIndexToModel(selected));
                String flightId = str(flight, "flightId");
                for (var offer : rows(flight, "classes")) items.addElement(new Fare(flight, offer));

                Fare matchSlot = null;
                var activeSlot = isReturn() && returnSlot.isSelected() ? returning : outbound;
                if (activeSlot != null && activeSlot.id().equals(flightId)) {
                    matchSlot = findFare(items, activeSlot.cabin());
                } else if (outbound != null && outbound.id().equals(flightId)) {
                    matchSlot = findFare(items, outbound.cabin());
                } else if (returning != null && returning.id().equals(flightId)) {
                    matchSlot = findFare(items, returning.cabin());
                }

                if (matchSlot != null) {
                    items.setSelectedItem(matchSlot);
                } else {
                    Fare preferred = null;
                    for (int i = 0; i < items.getSize(); i++) {
                        var candidate = items.getElementAt(i);
                        if ("ECONOMY".equals(candidate.cabin()) && candidate.available() >= passengerCount()) {
                            preferred = candidate;
                            break;
                        }
                    }
                    if (preferred == null) {
                        for (int i = 0; i < items.getSize(); i++) {
                            var candidate = items.getElementAt(i);
                            if (candidate.available() >= passengerCount()) {
                                preferred = candidate;
                                break;
                            }
                        }
                    }
                    if (preferred == null && items.getSize() > 0) preferred = items.getElementAt(0);
                    if (preferred != null) items.setSelectedItem(preferred);
                }
            }
            cabin.setModel(items);
            cabin.revalidate();
            cabin.repaint();
        } finally {
            syncingCabin = false;
        }
        updateButtons();
    }

    private static Fare findFare(DefaultComboBoxModel<Fare> model, String cabinType) {
        for (int i = 0; i < model.getSize(); i++) {
            var item = model.getElementAt(i);
            if (item.cabin().equals(cabinType)) return item;
        }
        return null;
    }

    private void onCabinChanged() {
        if (syncingCabin) return;
        var chosen = (Fare) cabin.getSelectedItem();
        if (chosen != null) {
            boolean updated = false;
            boolean returnLeg = isReturn() && returnSlot.isSelected();
            var active = returnLeg ? returning : outbound;
            if (active != null && active.id().equals(chosen.id()) && !active.cabin().equals(chosen.cabin())) {
                if (returnLeg) returning = chosen;
                else outbound = chosen;
                updated = true;
                reportCabinChange(returnLeg, chosen);
            } else if (outbound != null && outbound.id().equals(chosen.id()) && !outbound.cabin().equals(chosen.cabin())) {
                outbound = chosen;
                updated = true;
                reportCabinChange(false, chosen);
            } else if (returning != null && returning.id().equals(chosen.id()) && !returning.cabin().equals(chosen.cabin())) {
                returning = chosen;
                updated = true;
                reportCabinChange(true, chosen);
            }
            if (updated) {
                renderSelection();
                return;
            }
        }
        updateButtons();
    }

    private void reportCabinChange(boolean returnLeg, Fare chosen) {
        if (chosen.available() < passengerCount()) {
            window.status("Not enough seats in " + chosen.cabin() + " for " + passengerCount() + " passenger(s)");
        } else {
            window.status((returnLeg ? "Return" : "Outbound") + " seat class changed to " + chosen.cabin());
        }
    }

    private void updateButtons() {
        var fare = (Fare) cabin.getSelectedItem();
        select.setEnabled(fare != null && fare.available() >= passengerCount());
        compare.setEnabled(flights.getSelectedRowCount() == 2);
        cabin.setEnabled(cabin.getItemCount() > 0);
        continueBooking.setEnabled(outbound != null && outbound.available() >= passengerCount()
            && (!isReturn() || compatibleReturn() && returning.available() >= passengerCount()));
        previous.setEnabled(!offsets.isEmpty());
        next.setEnabled(pageFlights == PAGE_SIZE);
    }

    private boolean compatibleReturn() {
        return outbound != null && returning != null && connects(outbound.preview(), returning.preview());
    }

    private void selectFare(Fare fare) {
        if (fare == null) return;
        if (fare.available() < passengerCount()) {
            window.status("Not enough seats for the selected passengers");
            return;
        }
        boolean returnLeg = isReturn() && returnSlot.isSelected();
        if (returnLeg) {
            if (outbound != null && !connects(outbound.preview(), fare.preview())) {
                var outArr = OffsetDateTime.parse(str(outbound.preview(), "arriveTime"));
                window.status("Return flight must be " + str(outbound.preview(), "destination")
                    + " → " + str(outbound.preview(), "origin")
                    + " departing after " + CLOCK.format(outArr) + " (" + DAY.format(outArr) + ")");
                return;
            }
            returning = fare;
            renderSelection();
            window.status("Return trip selected — click Continue to book");
            return;
        }
        outbound = fare;
        if (isReturn()) {
            if (returning != null && !compatibleReturn()) returning = null;
            returnSlot.setSelected(true);
            var outArrDate = OffsetDateTime.parse(str(outbound.preview(), "arriveTime")).toLocalDate();
            var retDate = DateField.parseFlexible(returnDate.getText());
            if (retDate == null || retDate.isBefore(outArrDate)) {
                returnDate.setText(outArrDate.plusDays(1).toString());
            }
            renderSelection();
            window.status("Outbound selected — choose your return flight");
            searchReturnLeg();
        } else {
            renderSelection();
            window.status("Outbound selected — click Continue to book");
        }
    }

    private void selectCurrentFare() { selectFare((Fare) cabin.getSelectedItem()); }

    private void renderSelection() {
        fillCard(outboundCard, outboundSlot, outbound, false);
        fillCard(returnCard, returnSlot, returning, true);
        returnCard.setVisible(isReturn());
        long total = 0;
        if (outbound != null) total += outbound.unitFare();
        if (isReturn() && returning != null) total += returning.unitFare();
        total *= passengerCount();
        tripTotal.setText(total > 0 ? "Total (" + passengerCount() + " pax): " + vnd(total) : "");
        updateButtons();
        page.revalidate();
        page.repaint();
    }

    private void fillCard(JPanel card, JToggleButton slot, Fare fare, boolean returnLeg) {
        card.removeAll();
        boolean active = slot.isSelected();
        slot.setText((returnLeg ? "Return" : "Outbound") + (active ? " · Selecting" : ""));
        slot.setFont(Ui.FONT.deriveFont(active ? Font.BOLD : Font.PLAIN));
        card.setOpaque(true);
        card.setBackground(active ? new Color(230, 242, 255) : Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(active ? Ui.BLUE : new Color(206, 215, 226), 2),
            BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        var header = new JPanel(new BorderLayout(10, 0));
        header.setOpaque(false);
        header.add(slot, BorderLayout.WEST);
        card.add(header, BorderLayout.NORTH);
        if (fare == null) {
            card.add(new JLabel("No flight selected"), BorderLayout.CENTER);
        } else {
            var flight = fare.preview();
            var departure = OffsetDateTime.parse(str(flight, "departTime"));
            var arrival = OffsetDateTime.parse(str(flight, "arriveTime"));
            var date = new JLabel(DAY.format(departure), SwingConstants.RIGHT);
            date.setForeground(Ui.INK);
            header.add(date, BorderLayout.EAST);
            var airline = new JLabel(FlightDetails.airlineName(str(flight, "airline"))
                + " · " + str(flight, "flightNumber"));
            airline.setFont(Ui.FONT.deriveFont(Font.BOLD));
            String arrivalDay = arrival.toLocalDate().equals(departure.toLocalDate()) ? "" : " (" + DAY.format(arrival) + ")";
            var route = new JLabel(str(flight, "origin") + " " + CLOCK.format(departure)
                + " → " + str(flight, "destination") + " " + CLOCK.format(arrival) + arrivalDay);
            var cardModel = new DefaultComboBoxModel<Fare>();
            for (var offer : rows(flight, "classes")) cardModel.addElement(new Fare(flight, offer));
            var matched = findFare(cardModel, fare.cabin());
            if (matched != null) cardModel.setSelectedItem(matched);
            var cardCabin = new JComboBox<Fare>(cardModel);
            cardCabin.setFont(Ui.FONT);
            cardCabin.addActionListener(event -> {
                var nextFare = (Fare) cardCabin.getSelectedItem();
                if (nextFare == null) return;
                if (returnLeg) returning = nextFare;
                else outbound = nextFare;
                syncLeftCabin(nextFare);
                updateButtons();
                reportCabinChange(returnLeg, nextFare);
            });
            var cardBody = Ui.stack(airline, Box.createVerticalStrut(3), route, Box.createVerticalStrut(5),
                Ui.field("Seat class", cardCabin));
            if (returnLeg && outbound != null && !compatibleReturn()) {
                var warn = new JLabel("Incompatible with outbound flight");
                warn.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
                warn.setForeground(new Color(185, 28, 28));
                cardBody.add(Box.createVerticalStrut(4));
                cardBody.add(warn);
            }
            card.add(cardBody, BorderLayout.CENTER);
            card.add(trailingActions(Ui.button("Details", () -> showDetails(flight, fare, null)),
                Ui.button("Remove", () -> remove(returnLeg))), BorderLayout.SOUTH);
        }
        enableCardSelection(card, slot);
    }

    private void syncLeftCabin(Fare chosen) {
        int selected = flights.getSelectedRow();
        if (flights.getSelectedRowCount() != 1 || selected < 0) return;
        int modelIdx = flights.convertRowIndexToModel(selected);
        if (modelIdx >= results.size() || !str(results.get(modelIdx), "flightId").equals(chosen.id())) return;
        syncingCabin = true;
        try {
            if (cabin.getModel() instanceof DefaultComboBoxModel<Fare> model) {
                var match = findFare(model, chosen.cabin());
                if (match != null) model.setSelectedItem(match);
            }
        } finally {
            syncingCabin = false;
        }
    }

    private static JPanel trailingActions(Component... actions) {
        var row = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        row.setOpaque(false);
        for (var action : actions) row.add(action);
        return row;
    }

    private void enableCardSelection(Component component, JToggleButton slot) {
        if (component instanceof AbstractButton || component instanceof JComboBox<?>) return;
        if (component == outboundCard || component == returnCard) {
            for (var listener : component.getMouseListeners()) {
                if (listener instanceof SlotClick) component.removeMouseListener(listener);
            }
        }
        component.addMouseListener(new SlotClick(slot));
        if (component instanceof Container container) {
            for (var child : container.getComponents()) enableCardSelection(child, slot);
        }
    }

    private static final class SlotClick extends java.awt.event.MouseAdapter {
        private final JToggleButton slot;

        SlotClick(JToggleButton slot) { this.slot = slot; }

        @Override public void mousePressed(java.awt.event.MouseEvent event) {
            if (!slot.isSelected() && SwingUtilities.isLeftMouseButton(event)) slot.doClick();
        }
    }

    private void remove(boolean returnLeg) {
        if (returnLeg) {
            returning = null;
        } else {
            outbound = null;
            outboundSlot.setSelected(true);
        }
        renderSelection();
    }

    private void showFlight() {
        int index = flights.getSelectedRow();
        if (index < 0) return;
        var flight = results.get(flights.convertRowIndexToModel(index));
        var fare = (Fare) cabin.getSelectedItem();
        long version = searchVersion;
        java.util.function.Consumer<JsonObject> choose = chosenOffer -> {
            if (version != searchVersion || chosenOffer == null) return;
            var chosen = new Fare(flight, chosenOffer);
            syncLeftCabin(chosen);
            selectFare(chosen);
        };
        showDetails(flight, fare, choose);
    }

    private void compareFlights() {
        int[] selected = flights.getSelectedRows();
        if (selected.length != 2 || filter == null) return;
        var first = results.get(flights.convertRowIndexToModel(selected[0]));
        var second = results.get(flights.convertRowIndexToModel(selected[1]));
        var criteria = filter;
        window.submit(() -> {
            var a = detail(str(first, "flightId"));
            var b = detail(str(second, "flightId"));
            var statistics = new ArrayList<JsonObject>();
            for (String sampling : List.of("MIN", "AVERAGE", "MAX")) {
                statistics.add(window.call("GET_FLIGHT_STATS", obj("filter", criteria, "sampling", sampling)));
            }
            return comparison(a, b, statistics);
        }, rows -> {
            String[] columns = {"Metric", str(first, "flightNumber"), str(second, "flightNumber"),
                "Minimum", "Average", "Maximum"};
            var table = Ui.table(columns);
            Ui.model(table, columns, rows);
            Ui.show(window.frame, "Flight comparison", Ui.tableScroll(table, 234));
        });
    }

    private static List<Object[]> comparison(JsonObject first, JsonObject second, List<JsonObject> benchmark) {
        var result = new ArrayList<Object[]>();
        for (String[] metric : List.of(new String[]{"Departure", "departTime"}, new String[]{"Arrival", "arriveTime"}))
            result.add(new Object[]{metric[0], str(first, metric[1]), str(second, metric[1]), "", "", ""});
        result.add(metric("Duration", duration(first), duration(second), benchmark, "DURATION", ""));
        result.add(metric("Stops", rows(first, "legs").size() - 1, rows(second, "legs").size() - 1, benchmark, "STOPS", ""));
        for (String type : List.of("ECONOMY", "BUSINESS", "FIRST")) {
            String a = fare(first, type);
            String b = fare(second, type);
            if (!a.isEmpty() || !b.isEmpty()) result.add(metric(type, a, b, benchmark, "FARE", type));
        }
        return result;
    }

    private static Object[] metric(String title, Object first, Object second, List<JsonObject> stats, String kind, String cabin) {
        Object[] row = {title, first, second, "", "", ""};
        for (int i = 0; i < stats.size(); ++i)
            for (var value : rows(stats.get(i), "stats"))
                if (str(value, "metric").equals(kind) && str(value, "classType").equals(cabin))
                    row[i + 3] = switch (kind) {
                        case "FARE" -> vnd(num(value, "value"));
                        case "DURATION" -> time(Math.round(value.get("value").getAsDouble()));
                        default -> str(value, "value");
                    };
        return row;
    }

    private static String time(long minutes) { return minutes / 60 + "h " + minutes % 60 + "m"; }

    private static String duration(JsonObject flight) {
        return time(Duration.between(OffsetDateTime.parse(str(flight, "departTime")),
            OffsetDateTime.parse(str(flight, "arriveTime"))).toMinutes());
    }

    private static String fare(JsonObject flight, String cabin) {
        return rows(flight, "classes").stream().filter(row -> str(row, "classType").equals(cabin))
            .findFirst().map(row -> vnd(num(row, "price"))).orElse("");
    }

    private void showDetails(JsonObject flight, Fare fare, java.util.function.Consumer<JsonObject> onSelectCabin) {
        window.submit(() -> detail(str(flight, "flightId")), full -> FlightDetails.showSearch(window.frame, full,
            airportName(str(full, "origin")), airportName(str(full, "destination")),
            fare == null ? "" : fare.cabin(), passengerCount(), onSelectCabin));
    }

    private String airportName(String code) {
        for (int i = 0; i < origin.getItemCount(); i++) {
            var airport = origin.getItemAt(i);
            if (airport.code().equals(code)) return airport.toString();
        }
        return code;
    }

    private JsonObject detail(String id) throws Exception {
        return rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").getFirst();
    }

    private void checkout() {
        if (outbound == null || isReturn() && !compatibleReturn()) return;
        var selected = isReturn() ? List.of(outbound, returning) : List.of(outbound);
        int travelers = passengerCount();
        if (selected.stream().anyMatch(fare -> fare.available() < travelers)) {
            window.status("Not enough seats for the selected passengers");
            return;
        }
        var original = exchange;
        window.submit(() -> {
            var details = new ArrayList<JsonObject>();
            for (var fare : selected) details.add(detail(fare.id()));
            return new Checkout(window, selected, details, original, travelers, num(window.call("GET_BALANCE"), "balance"));
        }, checkout -> checkout.show(() -> {
            clearTrip();
            window.showTickets();
        }));
    }

    static boolean connects(JsonObject outbound, JsonObject returning) {
        return str(outbound, "destination").equals(str(returning, "origin"))
            && str(outbound, "origin").equals(str(returning, "destination"))
            && OffsetDateTime.parse(str(returning, "departTime")).isAfter(OffsetDateTime.parse(str(outbound, "arriveTime")));
    }

    private static String clock(JsonObject flight, String field) {
        return CLOCK.format(OffsetDateTime.parse(str(flight, field)));
    }

    private record Airport(String code, String city) {
        @Override public String toString() { return city + " (" + code + ")"; }
    }

    record Fare(JsonObject preview, JsonObject cabinDetail) {
        String id() { return str(preview, "flightId"); }
        String cabin() { return str(cabinDetail, "classType"); }
        long unitFare() { return num(cabinDetail, "price"); }
        long available() { return num(cabinDetail, "seatCount"); }
        String label() { return str(preview, "flightNumber") + " · " + route(preview) + " · "
            + str(preview, "departTime") + " · " + cabin(); }
        @Override public String toString() { return cabin() + " · " + vnd(unitFare()) + " · " + available() + " seats"; }
    }
}
