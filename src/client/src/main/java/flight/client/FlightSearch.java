package flight.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.*;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static flight.client.Jsons.*;

final class FlightSearch {
    private static final String[] COLUMNS = {"Flight", "Airline", "Time", "Class", "Price", "Seats"};
    private static final List<String> CABIN_ORDER = List.of("ECONOMY", "BUSINESS", "FIRST");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/uuuu");
    private static final int PAGE_SIZE = 10;
    private static final int MAX_COMPARE = 6;
    private static final Color GROUP_ALT = new Color(248, 250, 252);
    private static final Color GROUP_DIVIDER = new Color(203, 213, 225);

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
    private final JCheckBox economyFilter = new JCheckBox("Economy", true);
    private final JCheckBox businessFilter = new JCheckBox("Business", true);
    private final JCheckBox firstFilter = new JCheckBox("First", true);
    private final JTable flights = Ui.table(COLUMNS);
    private final JLabel tripTitle = Ui.title("Selection");
    private final JLabel tripTotal = new JLabel("");
    private final JLabel resultsTitle = new JLabel("");
    private final JLabel pageInfo = new JLabel("");
    private final JButton select = Ui.navButton("Select", this::selectCurrentFare);
    private final JButton details = Ui.navButton("Details", this::showFlight);
    private final JButton compare = Ui.navButton("Compare", this::compareFlights);
    private final JButton cancelChange = Ui.navButton("Cancel change", this::cancelTicketChange);
    private final JButton continueBooking = Ui.primaryButton("Continue", this::checkout);
    private final JButton previous = Ui.navButton("Previous", this::previousPage);
    private final JButton next = Ui.navButton("Next", this::nextPage);
    private final JToggleButton outboundSlot = new JToggleButton("Outbound", true);
    private final JToggleButton returnSlot = new JToggleButton("Return");
    private final JPanel outboundCard = new JPanel(new BorderLayout(0, 6));
    private final JPanel returnCard = new JPanel(new BorderLayout(0, 6));
    private List<JsonObject> rawFlights = List.of();
    private List<Fare> filteredFares = List.of();
    private List<Fare> visibleFares = List.of();
    private boolean[] groupStarts = new boolean[0];
    private int[] groupParity = new int[0];
    private JsonObject filter;
    private Fare outbound;
    private Fare returning;
    private JsonObject exchange;
    private int pageIndex;
    private long searchVersion;

    FlightSearch(FlightWindow window) {
        this.window = window;
        origin.setPrototypeDisplayValue(new Airport("SGN", "Ho Chi Minh City"));
        destination.setPrototypeDisplayValue(new Airport("SGN", "Ho Chi Minh City"));
        var trip = new ButtonGroup();
        trip.add(oneWay);
        trip.add(returnTrip);
        oneWay.addActionListener(event -> changeTripType());
        returnTrip.addActionListener(event -> changeTripType());
        for (var box : List.of(economyFilter, businessFilter, firstFilter)) {
            box.setOpaque(false);
            box.setFont(Ui.FONT);
            box.addActionListener(event -> applyClassFilter());
        }
        flights.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        flights.setShowHorizontalLines(false);
        flights.setIntercellSpacing(new Dimension(0, 0));
        configureFlightTable();
        select.setToolTipText("Add the selected fare to your trip");
        details.setToolTipText("View flight details, legs, and all cabin classes (or double-click a row)");
        compare.setToolTipText("Compare selected flights, or all flights in the current search");
        continueBooking.setToolTipText("Proceed to passenger details and payment");
        cancelChange.setToolTipText("Cancel changing this ticket and return to normal search");
        cancelChange.setVisible(false);
        previous.setToolTipText("Previous page of fares");
        next.setToolTipText("Next page of fares");
        pageInfo.setFont(Ui.FONT.deriveFont(13f));
        pageInfo.setForeground(new Color(90, 106, 125));
        flights.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) updateButtons();
        });
        flights.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) {
                    int row = flights.rowAtPoint(event.getPoint());
                    if (row >= 0) {
                        flights.setRowSelectionInterval(row, row);
                        updateButtons();
                        showFlight();
                    }
                }
            }
        });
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

        var filterBar = new JPanel(new BorderLayout(10, 0));
        filterBar.setOpaque(false);
        filterBar.add(Ui.row(new JLabel("Class"), economyFilter, businessFilter, firstFilter), BorderLayout.WEST);
        filterBar.add(Ui.primaryButton("Search", this::search), BorderLayout.EAST);

        var controls = Ui.stack(
            Ui.row(new JLabel("Trip"), oneWay, returnTrip),
            routeBox,
            Box.createVerticalStrut(8),
            datesAndPax,
            Box.createVerticalStrut(6),
            filterBar);

        resultsTitle.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        resultsTitle.setForeground(Ui.BLUE);
        resultsTitle.setVisible(false);

        var table = new JPanel(new BorderLayout(0, 6));
        table.setOpaque(false);
        table.add(resultsTitle, BorderLayout.NORTH);
        var flightScroll = new JScrollPane(flights);
        flightScroll.setPreferredSize(new Dimension(540, 290));
        table.add(flightScroll, BorderLayout.CENTER);
        table.add(Ui.stack(Ui.row(select, details, compare), Ui.row(previous, next, pageInfo)), BorderLayout.SOUTH);

        var selection = Ui.stack(outboundCard, Box.createVerticalStrut(10), returnCard);
        var selectionArea = new JPanel(new BorderLayout());
        selectionArea.setOpaque(false);
        selectionArea.add(selection, BorderLayout.NORTH);
        tripTotal.setFont(Ui.FONT.deriveFont(Font.BOLD, 15f));
        tripTotal.setForeground(Ui.INK);
        var rightFooter = new JPanel(new BorderLayout(10, 0));
        rightFooter.setOpaque(false);
        rightFooter.add(tripTotal, BorderLayout.WEST);
        var footerButtons = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        footerButtons.setOpaque(false);
        footerButtons.add(cancelChange);
        footerButtons.add(continueBooking);
        rightFooter.add(footerButtons, BorderLayout.EAST);
        var left = Ui.page(controls, table, null);
        var right = Ui.page(tripTitle, selectionArea, rightFooter);
        left.setMinimumSize(new Dimension(520, 0));
        right.setMinimumSize(new Dimension(300, 0));
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setContinuousLayout(true);
        split.setResizeWeight(.62);
        split.setDividerLocation(640);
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
            for (int start = 0;;) {
                var batch = rows(window.call("LIST_AIRPORTS", obj("offset", start, "limit", 50)), "airports");
                if (batch.isEmpty()) break;
                for (var row : batch) airports.add(new Airport(str(row, "iataCode"), str(row, "city")));
                start += batch.size();
            }
            var names = new java.util.HashMap<String, String>();
            for (int start = 0;;) {
                var batch = rows(window.call("LIST_AIRLINES", obj("offset", start, "limit", 50)), "airlines");
                if (batch.isEmpty()) break;
                for (var row : batch) {
                    String code = str(row, "code");
                    String name = str(row, "name");
                    if (!code.isEmpty() && !name.isEmpty()) names.put(code, name);
                }
                start += batch.size();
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
        flights.repaint();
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
        updateResultsTitle();
        renderSelection();
        page.revalidate();
        page.repaint();
    }

    private void onSlotChanged() {
        updateResultsTitle();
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
        cancelChange.setVisible(true);
        tripTitle.setText("Change ticket " + str(ticket, "ticketNumber"));
        loadAirports();
    }

    private void cancelTicketChange() {
        clearTrip();
        window.status("Ticket change cancelled");
    }

    void clearTrip() {
        exchange = null;
        outbound = null;
        returning = null;
        oneWay.setSelected(true);
        economyFilter.setSelected(true);
        businessFilter.setSelected(true);
        firstFilter.setSelected(true);
        outboundDateLabel.setText("Date");
        returnDateField.setVisible(false);
        passengers.setValue(1);
        passengers.setEnabled(true);
        returnTrip.setEnabled(true);
        cancelChange.setVisible(false);
        outboundSlot.setSelected(true);
        tripTitle.setText("Selection");
        invalidateResults();
        updateResultsTitle();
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
        load(obj("origin", from.code(), "destination", to.code(), "departDate", outDate.toString()));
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
        load(obj("origin", retOrigin, "destination", retDest, "departDate", retDate.toString()));
    }

    private void load(JsonObject criteria) {
        if (window.isBusy()) return;
        long version = searchVersion;
        window.submit(() -> {
            var all = new ArrayList<JsonObject>();
            for (int start = 0;;) {
                var reply = window.call("SEARCH_FLIGHTS", obj("filter", criteria, "offset", start, "limit", 50));
                var batch = rows(reply, "flights");
                if (batch.isEmpty()) break;
                all.addAll(batch);
                start += batch.size();
            }
            return all;
        }, fetched -> {
            if (version != searchVersion) return;
            rawFlights = fetched;
            filter = criteria;
            if (outbound != null) outbound = refreshFare(outbound, fetched);
            if (returning != null) returning = refreshFare(returning, fetched);
            renderSelection();
            applyClassFilter();
        });
    }

    private static Fare refreshFare(Fare current, List<JsonObject> latest) {
        for (var flight : latest) {
            if (!current.id().equals(str(flight, "flightId"))) continue;
            for (var offer : rows(flight, "classes")) {
                if (current.cabin().equals(str(offer, "classType"))) {
                    return new Fare(flight, offer);
                }
            }
        }
        return current;
    }

    private boolean classAllowed(String cabinType) {
        return switch (cabinType) {
            case "ECONOMY" -> economyFilter.isSelected();
            case "BUSINESS" -> businessFilter.isSelected();
            case "FIRST" -> firstFilter.isSelected();
            default -> true;
        };
    }

    private boolean anyClassSelected() {
        return economyFilter.isSelected() || businessFilter.isSelected() || firstFilter.isSelected();
    }

    private void applyClassFilter() {
        var matched = new ArrayList<Fare>();
        for (var flight : rawFlights) {
            var offers = rows(flight, "classes");
            for (var cabinType : CABIN_ORDER) {
                for (var offer : offers) {
                    if (cabinType.equals(str(offer, "classType")) && classAllowed(cabinType)) {
                        matched.add(new Fare(flight, offer));
                    }
                }
            }
            for (var offer : offers) {
                String cabinType = str(offer, "classType");
                if (!CABIN_ORDER.contains(cabinType) && classAllowed(cabinType)) {
                    matched.add(new Fare(flight, offer));
                }
            }
        }
        filteredFares = matched;
        pageIndex = 0;
        renderPage();
    }

    private void renderPage() {
        int start = pageIndex * PAGE_SIZE;
        int end = Math.min(filteredFares.size(), start + PAGE_SIZE);
        visibleFares = start < end ? filteredFares.subList(start, end) : List.of();
        flights.clearSelection();
        groupStarts = new boolean[visibleFares.size()];
        groupParity = new int[visibleFares.size()];
        var tableRows = new ArrayList<Object[]>(visibleFares.size());
        String prevFlightId = null;
        int group = -1;
        for (int i = 0; i < visibleFares.size(); i++) {
            var fare = visibleFares.get(i);
            String flightId = fare.id();
            boolean firstInGroup = !flightId.equals(prevFlightId);
            if (firstInGroup) {
                ++group;
                prevFlightId = flightId;
            }
            groupStarts[i] = firstInGroup;
            groupParity[i] = group % 2;
            tableRows.add(new Object[]{
                firstInGroup ? str(fare.preview(), "flightNumber") : "",
                firstInGroup ? FlightDetails.airlineName(str(fare.preview(), "airline")) : "",
                firstInGroup ? timeRange(fare.preview()) : "",
                fare.cabin(),
                vnd(fare.unitFare()),
                fare.available()
            });
        }
        Ui.model(flights, COLUMNS, tableRows);
        configureFlightTable();
        updateResultsTitle();
        int totalPages = Math.max(1, (filteredFares.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        pageInfo.setText(filteredFares.isEmpty() ? "" : "Page " + (pageIndex + 1) + " of " + totalPages);
        if (!visibleFares.isEmpty()) {
            int initialRow = 0;
            if (isReturn() && returnSlot.isSelected() && outbound != null) {
                for (int i = 0; i < visibleFares.size(); i++) {
                    if (connects(outbound.preview(), visibleFares.get(i).preview())) {
                        initialRow = i;
                        break;
                    }
                }
            }
            flights.setRowSelectionInterval(initialRow, initialRow);
            window.status(" ");
        } else if (filter != null) {
            window.status(anyClassSelected() ? "No matching flights" : "Select at least one seat class");
        }
        updateButtons();
    }

    private void configureFlightTable() {
        int[] widths = {72, 124, 114, 88, 116, 52};
        var renderer = new GroupedFlightRenderer();
        for (int i = 0; i < widths.length; i++) {
            var col = flights.getColumnModel().getColumn(i);
            col.setPreferredWidth(widths[i]);
            col.setCellRenderer(renderer);
        }
    }

    private final class GroupedFlightRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            int modelRow = table.convertRowIndexToModel(row);
            boolean divider = modelRow > 0 && modelRow < groupStarts.length && groupStarts[modelRow];
            boolean altGroup = modelRow >= 0 && modelRow < groupParity.length && groupParity[modelRow] == 1;
            String text = value == null ? "" : value.toString();

            setHorizontalAlignment(column == 4 || column == 5 ? SwingConstants.RIGHT
                : column == 2 || column == 3 ? SwingConstants.CENTER : SwingConstants.LEFT);
            if (modelRow >= 0 && modelRow < visibleFares.size()) {
                var f = visibleFares.get(modelRow).preview();
                if (column == 2) {
                    setToolTipText(Ui.formatFlightTime(str(f, "departTime")) + " → "
                        + Ui.formatFlightTime(str(f, "arriveTime")) + " (" + time(durationMinutes(f)) + ")");
                } else {
                    setToolTipText(null);
                }
            } else {
                setToolTipText(null);
            }
            if (column == 0) setFont(Ui.FONT.deriveFont(Font.BOLD));
            else if (column == 3) setFont(Ui.FONT.deriveFont(Font.BOLD, 12.5f));
            else setFont(Ui.FONT);

            if (!isSelected) {
                if (column == 3) {
                    setBackground(Ui.classBackground(text));
                    setForeground(Ui.classForeground(text));
                } else {
                    setBackground(altGroup ? GROUP_ALT : Color.WHITE);
                    if (column == 5 && modelRow >= 0 && modelRow < visibleFares.size()
                        && visibleFares.get(modelRow).available() < passengerCount()) {
                        setForeground(new Color(185, 28, 28));
                        setFont(Ui.FONT.deriveFont(Font.BOLD));
                    } else {
                        setForeground(Ui.INK);
                    }
                }
            }
            var padding = new EmptyBorder(0, 8, 0, 8);
            setBorder(divider
                ? BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, GROUP_DIVIDER), padding)
                : padding);
            return this;
        }
    }

    private void updateResultsTitle() {
        if (filter == null) {
            resultsTitle.setText("Choose airports and date, then click Search");
            resultsTitle.setForeground(new Color(90, 106, 125));
            resultsTitle.setFont(Ui.FONT.deriveFont(Font.ITALIC, 12.5f));
            resultsTitle.setVisible(true);
            return;
        }
        String legPrefix = isReturn() ? (returnSlot.isSelected() ? "Return flights · " : "Outbound flights · ") : "";
        if (!anyClassSelected()) {
            resultsTitle.setText(legPrefix + "Select at least one seat class");
            resultsTitle.setForeground(new Color(145, 92, 10));
            resultsTitle.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        } else if (filteredFares.isEmpty()) {
            resultsTitle.setText(legPrefix + "No matching flights found for " + str(filter, "origin") + " → "
                + str(filter, "destination") + " on " + str(filter, "departDate"));
            resultsTitle.setForeground(new Color(145, 92, 10));
            resultsTitle.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        } else {
            int start = pageIndex * PAGE_SIZE + 1;
            int end = Math.min(filteredFares.size(), start + visibleFares.size() - 1);
            resultsTitle.setText(legPrefix + "Showing " + start + "–" + end + " of " + filteredFares.size() + " fares");
            resultsTitle.setForeground(Ui.BLUE);
            resultsTitle.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        }
        resultsTitle.setVisible(true);
    }

    private void previousPage() {
        if (pageIndex > 0) {
            --pageIndex;
            renderPage();
        }
    }

    private void nextPage() {
        if ((pageIndex + 1) * PAGE_SIZE < filteredFares.size()) {
            ++pageIndex;
            renderPage();
        }
    }

    private void invalidateResults() {
        ++searchVersion;
        rawFlights = List.of();
        filteredFares = List.of();
        visibleFares = List.of();
        groupStarts = new boolean[0];
        groupParity = new int[0];
        filter = null;
        pageIndex = 0;
        pageInfo.setText("");
        flights.clearSelection();
        Ui.model(flights, COLUMNS, List.of());
        configureFlightTable();
        updateButtons();
    }

    private Fare selectedFare() {
        if (flights.getSelectedRowCount() != 1) return null;
        int row = flights.getSelectedRow();
        if (row < 0) return null;
        int modelIdx = flights.convertRowIndexToModel(row);
        return modelIdx >= 0 && modelIdx < visibleFares.size() ? visibleFares.get(modelIdx) : null;
    }

    private List<JsonObject> selectedDistinctFlights() {
        var unique = new LinkedHashMap<String, JsonObject>();
        for (int row : flights.getSelectedRows()) {
            int idx = flights.convertRowIndexToModel(row);
            if (idx >= 0 && idx < visibleFares.size()) {
                var flight = visibleFares.get(idx).preview();
                unique.putIfAbsent(str(flight, "flightId"), flight);
            }
        }
        return new ArrayList<>(unique.values());
    }

    private List<JsonObject> flightsToCompare() {
        var selected = selectedDistinctFlights();
        if (selected.size() >= 2) return selected.subList(0, Math.min(MAX_COMPARE, selected.size()));
        var all = new LinkedHashMap<String, JsonObject>();
        for (var fare : filteredFares) {
            var flight = fare.preview();
            all.putIfAbsent(str(flight, "flightId"), flight);
            if (all.size() >= MAX_COMPARE) break;
        }
        return new ArrayList<>(all.values());
    }

    private void updateButtons() {
        var fare = selectedFare();
        select.setEnabled(fare != null && fare.available() >= passengerCount());
        details.setEnabled(fare != null);
        var compareList = flightsToCompare();
        compare.setEnabled(filter != null && compareList.size() >= 2);
        int selectedFlights = selectedDistinctFlights().size();
        compare.setToolTipText(selectedFlights >= 2
            ? "Compare " + Math.min(MAX_COMPARE, selectedFlights) + " selected flights"
            : "Compare up to " + MAX_COMPARE + " flights in this search (Ctrl+click to pick specific flights)");
        continueBooking.setEnabled(outbound != null && outbound.available() >= passengerCount()
            && (!isReturn() || compatibleReturn() && returning.available() >= passengerCount()));
        previous.setEnabled(pageIndex > 0);
        next.setEnabled((pageIndex + 1) * PAGE_SIZE < filteredFares.size());
    }

    private boolean compatibleReturn() {
        return outbound != null && returning != null && connects(outbound.preview(), returning.preview());
    }

    private void selectFare(Fare fare) {
        if (fare == null) return;
        if (fare.available() < passengerCount()) {
            window.status("Not enough seats for " + passengerCount() + " passenger(s)");
            return;
        }
        boolean returnLeg = isReturn() && returnSlot.isSelected();
        if (returnLeg) {
            if (outbound != null && !connects(outbound.preview(), fare.preview())) {
                var outArr = OffsetDateTime.parse(str(outbound.preview(), "arriveTime"));
                window.status("Return flight must depart after " + CLOCK.format(outArr) + " (" + DAY.format(outArr) + ")");
                return;
            }
            returning = fare;
            renderSelection();
            window.status("Return flight selected");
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
            window.status("Outbound selected — choose a return flight");
            searchReturnLeg();
        } else {
            renderSelection();
            window.status("Flight selected");
        }
    }

    private void selectCurrentFare() { selectFare(selectedFare()); }

    private void renderSelection() {
        fillCard(outboundCard, outboundSlot, outbound, false);
        fillCard(returnCard, returnSlot, returning, true);
        returnCard.setVisible(isReturn());
        long total = 0;
        if (outbound != null) total += outbound.unitFare();
        if (isReturn() && returning != null) total += returning.unitFare();
        total *= passengerCount();
        tripTotal.setText(total > 0 ? "Total: " + vnd(total) : "");
        updateButtons();
        page.revalidate();
        page.repaint();
    }

    private void fillCard(JPanel card, JToggleButton slot, Fare fare, boolean returnLeg) {
        card.removeAll();
        boolean active = slot.isSelected();
        slot.setText(returnLeg ? "Return" : "Outbound");
        slot.setFont(Ui.FONT.deriveFont(active ? Font.BOLD : Font.PLAIN));
        card.setOpaque(true);
        card.setBackground(active ? new Color(235, 244, 255) : Color.WHITE);
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(active ? Ui.BLUE : new Color(206, 215, 226), active ? 2 : 1),
            BorderFactory.createEmptyBorder(10, 12, 10, 12)));
        var header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        header.add(slot, BorderLayout.WEST);
        card.add(header, BorderLayout.NORTH);
        if (fare == null) {
            var empty = new JLabel("Not selected");
            empty.setForeground(Color.GRAY);
            card.add(empty, BorderLayout.CENTER);
        } else {
            var flight = fare.preview();
            var departure = OffsetDateTime.parse(str(flight, "departTime"));
            var arrival = OffsetDateTime.parse(str(flight, "arriveTime"));
            header.add(Ui.classBadge(fare.cabin()), BorderLayout.EAST);

            var title = new JLabel(str(flight, "flightNumber") + " · " + FlightDetails.airlineName(str(flight, "airline")));
            title.setFont(Ui.FONT.deriveFont(Font.BOLD));
            var schedule = new JLabel(str(flight, "origin") + " " + CLOCK.format(departure)
                + " → " + str(flight, "destination") + " " + CLOCK.format(arrival)
                + "  (" + DAY.format(departure) + ")");
            var price = new JLabel(vnd(fare.unitFare()) + " / pax");
            price.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
            price.setForeground(Ui.classForeground(fare.cabin()));

            var body = Ui.stack(title, Box.createVerticalStrut(3), schedule, Box.createVerticalStrut(4), price);
            if (fare.available() < passengerCount()) {
                var warn = new JLabel("Only " + fare.available() + " seat(s) left");
                warn.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
                warn.setForeground(new Color(185, 28, 28));
                body.add(Box.createVerticalStrut(3));
                body.add(warn);
            } else if (returnLeg && outbound != null && !compatibleReturn()) {
                var warn = new JLabel("Incompatible with outbound flight");
                warn.setFont(Ui.FONT.deriveFont(Font.BOLD, 12f));
                warn.setForeground(new Color(185, 28, 28));
                body.add(Box.createVerticalStrut(3));
                body.add(warn);
            }
            card.add(body, BorderLayout.CENTER);
            card.add(trailingActions(Ui.button("Details", () -> showDetails(fare, null)),
                Ui.button("Remove", () -> remove(returnLeg))), BorderLayout.SOUTH);
        }
        enableCardSelection(card, slot);
    }

    private static JPanel trailingActions(Component... actions) {
        var row = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 0));
        row.setOpaque(false);
        for (var action : actions) row.add(action);
        return row;
    }

    private void enableCardSelection(Component component, JToggleButton slot) {
        if (component instanceof AbstractButton) return;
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
        var fare = selectedFare();
        if (fare == null) return;
        long version = searchVersion;
        showDetails(fare, () -> {
            if (version == searchVersion) selectFare(fare);
        });
    }

    private void showDetails(Fare fare, Runnable onSelect) {
        window.submit(() -> detail(fare.id()),
            full -> FlightDetails.showSearch(window.frame, full, fare.cabinDetail(), passengerCount(), onSelect));
    }

    private void compareFlights() {
        var chosen = flightsToCompare();
        if (chosen.size() < 2 || filter == null) return;
        var criteria = filter;
        var activeCabins = CABIN_ORDER.stream().filter(this::classAllowed).toList();
        window.submit(() -> {
            var ids = new JsonArray();
            for (var flight : chosen) ids.add(str(flight, "flightId"));
            var fullFlights = rows(window.call("GET_FLIGHT", obj("flightIds", ids)), "flights");
            var statistics = new ArrayList<JsonObject>();
            for (String sampling : List.of("MIN", "AVERAGE", "MAX")) {
                statistics.add(window.call("GET_FLIGHT_STATS", obj("filter", criteria, "sampling", sampling)));
            }
            return buildComparison(fullFlights, statistics, activeCabins);
        }, data -> {
            var table = Ui.table(data.columns());
            Ui.model(table, data.columns(), data.rows());
            var renderer = new ComparisonRenderer(data.best(), data.flightCount());
            for (int c = 0; c < data.columns().length; c++) {
                var col = table.getColumnModel().getColumn(c);
                col.setCellRenderer(renderer);
                col.setPreferredWidth(c == 0 ? 105 : c > data.flightCount() ? 120 : 155);
            }
            var scroll = new JScrollPane(table);
            int width = Math.min(1040, 105 + data.flightCount() * 155 + 360 + 24);
            int height = Math.min(340, 42 + data.rows().size() * 31);
            scroll.setPreferredSize(new Dimension(width, height));
            var legend = new JLabel("Green cells highlight shortest duration and lowest fare per class. Min / Avg / Max cover all matching flights.");
            legend.setFont(Ui.FONT.deriveFont(Font.ITALIC, 12f));
            legend.setForeground(new Color(90, 106, 125));
            Ui.show(window.frame, "Compare flights", Ui.stack(scroll, Box.createVerticalStrut(6), legend));
        });
    }

    private record ComparisonTable(String[] columns, List<Object[]> rows, boolean[][] best, int flightCount) {}

    private static ComparisonTable buildComparison(List<JsonObject> fullFlights, List<JsonObject> benchmark,
                                                   List<String> activeCabins) {
        int n = fullFlights.size();
        int totalCols = 1 + n + 3;
        var columns = new String[totalCols];
        columns[0] = "Metric";
        for (int i = 0; i < n; i++) columns[1 + i] = str(fullFlights.get(i), "flightNumber");
        columns[1 + n] = "Min";
        columns[2 + n] = "Avg";
        columns[3 + n] = "Max";

        var rowsOut = new ArrayList<Object[]>();
        var bestOut = new ArrayList<boolean[]>();

        // Airline
        var airlineRow = new Object[totalCols];
        airlineRow[0] = "Airline";
        for (int i = 0; i < n; i++) airlineRow[1 + i] = FlightDetails.airlineName(str(fullFlights.get(i), "airline"));
        fillStatsBlanks(airlineRow, n);
        rowsOut.add(airlineRow);
        bestOut.add(new boolean[totalCols]);

        // Departure & Arrival
        for (String[] pair : List.of(new String[]{"Departure", "departTime"}, new String[]{"Arrival", "arriveTime"})) {
            var row = new Object[totalCols];
            row[0] = pair[0];
            for (int i = 0; i < n; i++) row[1 + i] = Ui.formatFlightTime(str(fullFlights.get(i), pair[1]));
            fillStatsBlanks(row, n);
            rowsOut.add(row);
            bestOut.add(new boolean[totalCols]);
        }

        // Duration (highlight shortest)
        var durRow = new Object[totalCols];
        var durBest = new boolean[totalCols];
        durRow[0] = "Duration";
        long[] mins = new long[n];
        long minDur = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            mins[i] = durationMinutes(fullFlights.get(i));
            durRow[1 + i] = time(mins[i]);
            minDur = Math.min(minDur, mins[i]);
        }
        boolean durVaries = false;
        for (long m : mins) if (m != minDur) { durVaries = true; break; }
        if (durVaries) for (int i = 0; i < n; i++) if (mins[i] == minDur) durBest[1 + i] = true;
        fillStats(durRow, n, benchmark, "DURATION", "");
        rowsOut.add(durRow);
        bestOut.add(durBest);

        // Seat-class fares (highlight lowest price per class)
        var cabinsToShow = activeCabins.isEmpty() ? CABIN_ORDER : activeCabins;
        for (String cabin : cabinsToShow) {
            long[] prices = new long[n];
            long minPrice = Long.MAX_VALUE;
            boolean any = false;
            for (int i = 0; i < n; i++) {
                prices[i] = fareAmount(fullFlights.get(i), cabin);
                if (prices[i] >= 0) {
                    any = true;
                    minPrice = Math.min(minPrice, prices[i]);
                }
            }
            if (!any) continue;
            var fareRow = new Object[totalCols];
            var fareBest = new boolean[totalCols];
            fareRow[0] = cabin;
            boolean priceVaries = false;
            for (long p : prices) if (p >= 0 && p != minPrice) { priceVaries = true; break; }
            for (int i = 0; i < n; i++) {
                fareRow[1 + i] = prices[i] >= 0 ? vnd(prices[i]) : "—";
                if (priceVaries && prices[i] == minPrice) fareBest[1 + i] = true;
            }
            fillStats(fareRow, n, benchmark, "FARE", cabin);
            rowsOut.add(fareRow);
            bestOut.add(fareBest);
        }

        return new ComparisonTable(columns, rowsOut, bestOut.toArray(boolean[][]::new), n);
    }

    private static void fillStatsBlanks(Object[] row, int flightCount) {
        row[1 + flightCount] = "";
        row[2 + flightCount] = "";
        row[3 + flightCount] = "";
    }

    private static void fillStats(Object[] row, int flightCount, List<JsonObject> stats, String kind, String cabin) {
        fillStatsBlanks(row, flightCount);
        for (int i = 0; i < stats.size(); ++i) {
            for (var value : rows(stats.get(i), "stats")) {
                if (str(value, "metric").equals(kind) && str(value, "classType").equals(cabin)) {
                    row[1 + flightCount + i] = switch (kind) {
                        case "FARE" -> vnd(num(value, "value"));
                        case "DURATION" -> time(Math.round(value.get("value").getAsDouble()));
                        default -> str(value, "value");
                    };
                }
            }
        }
    }

    private static final class ComparisonRenderer extends DefaultTableCellRenderer {
        private final boolean[][] best;
        private final int flightCount;

        ComparisonRenderer(boolean[][] best, int flightCount) {
            this.best = best;
            this.flightCount = flightCount;
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                       boolean hasFocus, int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            String text = value == null ? "" : value.toString();
            setBorder(column == flightCount + 1
                ? BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 2, 0, 0, GROUP_DIVIDER), new EmptyBorder(0, 8, 0, 8))
                : new EmptyBorder(0, 8, 0, 8));
            setHorizontalAlignment(column == 0 ? SwingConstants.LEFT : SwingConstants.CENTER);
            if (!isSelected) {
                if (column == 0 && CABIN_ORDER.contains(text)) {
                    setFont(Ui.FONT.deriveFont(Font.BOLD, 12.5f));
                    setBackground(Ui.classBackground(text));
                    setForeground(Ui.classForeground(text));
                } else if (row >= 0 && row < best.length && column >= 0 && column < best[row].length && best[row][column]) {
                    setFont(Ui.FONT.deriveFont(Font.BOLD));
                    setBackground(new Color(220, 245, 229));
                    setForeground(new Color(20, 108, 56));
                } else if (column == 0) {
                    setFont(Ui.FONT.deriveFont(Font.BOLD));
                    setBackground(GROUP_ALT);
                    setForeground(Ui.INK);
                } else if (column > flightCount) {
                    setFont(Ui.FONT.deriveFont(13f));
                    setBackground(GROUP_ALT);
                    setForeground(new Color(71, 85, 105));
                } else {
                    setFont(Ui.FONT);
                    setBackground(Color.WHITE);
                    setForeground(Ui.INK);
                }
            }
            return this;
        }
    }

    private static String time(long minutes) { return minutes / 60 + "h " + minutes % 60 + "m"; }

    private static long durationMinutes(JsonObject flight) {
        return Duration.between(OffsetDateTime.parse(str(flight, "departTime")),
            OffsetDateTime.parse(str(flight, "arriveTime"))).toMinutes();
    }

    private static long fareAmount(JsonObject flight, String cabin) {
        return rows(flight, "classes").stream().filter(row -> str(row, "classType").equals(cabin))
            .findFirst().map(row -> num(row, "price")).orElse(-1L);
    }

    private JsonObject detail(String id) throws Exception {
        return rows(window.call("GET_FLIGHT", obj("flightIds", arr(id))), "flights").getFirst();
    }

    private void checkout() {
        if (outbound == null || isReturn() && !compatibleReturn()) return;
        var selected = isReturn() ? List.of(outbound, returning) : List.of(outbound);
        int travelers = passengerCount();
        if (selected.stream().anyMatch(fare -> fare.available() < travelers)) {
            window.status("Not enough seats for " + travelers + " passenger(s)");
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
        }, () -> {
            if (filter != null) load(filter);
        }));
    }

    static boolean connects(JsonObject outbound, JsonObject returning) {
        return str(outbound, "destination").equals(str(returning, "origin"))
            && str(outbound, "origin").equals(str(returning, "destination"))
            && OffsetDateTime.parse(str(returning, "departTime")).isAfter(OffsetDateTime.parse(str(outbound, "arriveTime")));
    }

    private static String timeRange(JsonObject flight) {
        var dep = OffsetDateTime.parse(str(flight, "departTime"));
        var arr = OffsetDateTime.parse(str(flight, "arriveTime"));
        long days = Duration.between(dep.toLocalDate().atStartOfDay(), arr.toLocalDate().atStartOfDay()).toDays();
        return CLOCK.format(dep) + " → " + CLOCK.format(arr) + (days > 0 ? " +" + days : "");
    }

    private record Airport(String code, String city) {
        @Override public String toString() { return city + " (" + code + ")"; }
    }

    record Fare(JsonObject preview, JsonObject cabinDetail) {
        String id() { return str(preview, "flightId"); }
        String cabin() { return str(cabinDetail, "classType"); }
        long unitFare() { return num(cabinDetail, "price"); }
        long available() { return num(cabinDetail, "seatCount"); }
        String label() {
            return str(preview, "flightNumber") + " · " + route(preview) + " · "
                + Ui.formatFlightTime(str(preview, "departTime"));
        }
    }
}
