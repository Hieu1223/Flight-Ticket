package flight.client;

import com.google.gson.JsonObject;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static flight.client.Jsons.*;

final class FlightWindow {
    private final Connection connection;
    private final ExecutorService tasks = Executors.newSingleThreadExecutor(task -> Connection.daemon(task, "flight-commands"));
    final JFrame frame = new JFrame("Flight Ticket");
    final JTabbedPane tabs = new JTabbedPane();
    private final JLabel account = new JLabel();
    private final JLabel balanceLabel = new JLabel();
    private final JLabel connectionBadge = new JLabel();
    private final CardLayout navigation = new CardLayout();
    private final JPanel screens = new JPanel(navigation);
    private final JTextField loginName = Ui.text("", 24);
    private final JPasswordField loginPassword = new JPasswordField(24);
    private final JButton signIn = Ui.primaryButton("Login", this::login);
    private final JButton register = Ui.navButton("Register", this::registerAccount);
    private final JButton signOut = Ui.navButton("Log out", this::signOut);
    private final JLabel status = new JLabel(" ");
    private final FlightSearch search;
    private final AccountViews views;
    private final FlightAdministration admin;
    private String username = "";
    private boolean busy;
    private int unreadNotifications;

    FlightWindow(Connection connection) {
        this.connection = connection;
        search = new FlightSearch(this);
        views = new AccountViews(this);
        admin = new FlightAdministration(this);
        connection.onEvent(event -> SwingUtilities.invokeLater(() -> {
            views.addNotification(event);
            if (tabs.getSelectedComponent() != views.notifications) {
                unreadNotifications++;
                updateNotificationsTab();
            }
            if (!signedIn() && "DEBUG_NOTIFICATION".equals(str(event, "event"))) status(str(event, "message"));
            if (signedIn() && "FLIGHT_CHANGED".equals(str(event, "event"))) {
                boolean cancelled = str(event, "message").contains("CANCELLED");
                if (cancelled) {
                    refreshBalanceQuietly();
                    status("Flight cancelled — refund credited to wallet");
                } else {
                    status("Flight schedule updated — check Notifications");
                }
                var activeTab = tabs.getSelectedComponent();
                if (activeTab == views.bookings || activeTab == views.tickets
                    || (cancelled && activeTab == views.wallet)) {
                    views.refreshSelected(activeTab);
                }
            }
        }));
        connection.onSessionLost(() -> SwingUtilities.invokeLater(() -> {
            setUser("");
            status.setText("Session expired");
        }));
        connection.onConnectionStatus(connected -> SwingUtilities.invokeLater(() -> updateConnectionStatus(connected)));
        connectionBadge.setOpaque(true);
        connectionBadge.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        connectionBadge.setIconTextGap(7);
        connectionBadge.setToolTipText("Server: " + connection.endpoint());
        updateConnectionStatus(connection.isConnected());
        addNavTab("Flights", search.page);
        addNavTab("Bookings", views.bookings);
        addNavTab("Tickets", views.tickets);
        addNavTab("Wallet", views.wallet);
        addNavTab("Notifications", views.notifications);
        tabs.addChangeListener(event -> {
            if (tabs.getSelectedComponent() == views.notifications) {
                unreadNotifications = 0;
                updateNotificationsTab();
            }
            if (signedIn()) views.refreshSelected(tabs.getSelectedComponent());
        });
        setUser("");
    }

    private void addNavTab(String title, Component content) {
        tabs.addTab(title, content);
        int index = tabs.indexOfComponent(content);
        var label = new JLabel(title, SwingConstants.CENTER);
        label.setFont(Ui.FONT.deriveFont(Font.BOLD, 14f));
        label.setForeground(Ui.INK);
        label.setBorder(new EmptyBorder(4, 14, 4, 14));
        var pref = label.getPreferredSize();
        label.setPreferredSize(new Dimension(Math.max(140, pref.width), Math.max(32, pref.height)));
        tabs.setTabComponentAt(index, label);
    }

    private void updateConnectionStatus(boolean connected) {
        if (connected) {
            connectionBadge.setText("Connected");
            connectionBadge.setIcon(Ui.dotIcon(new Color(22, 163, 74), 10));
            connectionBadge.setForeground(new Color(21, 128, 61));
            connectionBadge.setBackground(new Color(220, 252, 231));
            connectionBadge.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(134, 239, 172)),
                new EmptyBorder(4, 10, 4, 10)));
        } else {
            connectionBadge.setText("Disconnected");
            connectionBadge.setIcon(Ui.dotIcon(new Color(220, 38, 38), 10));
            connectionBadge.setForeground(new Color(185, 28, 28));
            connectionBadge.setBackground(new Color(254, 226, 226));
            connectionBadge.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(252, 165, 165)),
                new EmptyBorder(4, 10, 4, 10)));
        }
        connectionBadge.setToolTipText("Server: " + connection.endpoint());
    }

    void open() {
        var header = new JPanel(new BorderLayout());
        header.setBackground(Color.WHITE);
        header.setBorder(new EmptyBorder(11, 20, 11, 20));
        header.add(Ui.title("Flight Ticket"), BorderLayout.WEST);
        balanceLabel.setFont(Ui.FONT.deriveFont(Font.BOLD, 13f));
        balanceLabel.setForeground(Ui.BLUE);
        balanceLabel.setOpaque(true);
        balanceLabel.setBackground(new Color(230, 242, 255));
        balanceLabel.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(147, 197, 253)),
            new EmptyBorder(4, 10, 4, 10)));
        balanceLabel.setVisible(false);
        balanceLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        balanceLabel.setToolTipText("Current wallet balance — click to open Wallet");
        balanceLabel.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (SwingUtilities.isLeftMouseButton(e) && signedIn() && balanceLabel.isVisible()) {
                    if (tabs.getSelectedComponent() == views.wallet) views.refreshSelected(views.wallet);
                    else tabs.setSelectedComponent(views.wallet);
                }
            }
        });
        signOut.setToolTipText("Sign out of the current account");
        header.add(Ui.row(connectionBadge, balanceLabel, account, signOut), BorderLayout.EAST);

        var content = new JPanel(new BorderLayout(0, 8));
        content.setBackground(Ui.PAPER);
        content.add(header, BorderLayout.NORTH);
        var login = new JPanel(new GridBagLayout());
        login.setOpaque(false);
        var subtitle = new JLabel("Sign in to search, compare, and manage flights");
        subtitle.setForeground(new Color(90, 106, 125));
        var loginCard = Ui.card(Ui.stack(
            Ui.title("Login"),
            Box.createVerticalStrut(4),
            subtitle,
            Box.createVerticalStrut(10),
            Ui.form("Username", loginName, "Password", loginPassword),
            Box.createVerticalStrut(8),
            Ui.row(signIn, register, Ui.navButton("Exit", frame::dispose))));
        loginCard.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(206, 215, 226)),
            new EmptyBorder(24, 30, 20, 30)));
        login.add(loginCard);
        loginName.addActionListener(event -> loginPassword.requestFocusInWindow());
        loginPassword.addActionListener(event -> login());
        screens.add(login, "login");
        screens.add(tabs, "customer");
        screens.add(admin.page, "admin");
        content.add(screens, BorderLayout.CENTER);
        navigation.show(screens, "login");
        status.setBorder(new EmptyBorder(0, 20, 7, 20));
        status.setForeground(Ui.INK);
        content.add(status, BorderLayout.SOUTH);
        frame.setContentPane(content);
        frame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        frame.setSize(1160, 730);
        frame.setMinimumSize(new Dimension(880, 580));
        frame.setLocationRelativeTo(null);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                tasks.shutdownNow();
                Connection.daemon(connection::close, "flight-close").start();
            }
        });
        frame.setVisible(true);
        submit(() -> { connection.open(); return null; }, ignored -> {});
    }

    boolean signedIn() { return !username.isEmpty(); }

    private void updateNotificationsTab() {
        int index = tabs.indexOfComponent(views.notifications);
        if (index >= 0) {
            String title = unreadNotifications == 0 ? "Notifications"
                : "Notifications (" + unreadNotifications + ")";
            tabs.setTitleAt(index, title);
            if (tabs.getTabComponentAt(index) instanceof JLabel label) {
                label.setText(title);
                var pref = label.getPreferredSize();
                label.setPreferredSize(new Dimension(Math.max(140, label.getFontMetrics(label.getFont()).stringWidth(title) + 32),
                    Math.max(32, pref.height)));
            }
        }
    }

    boolean isBusy() { return busy; }

    private void refreshBalanceQuietly() {
        tasks.execute(() -> {
            try {
                var reply = connection.call("GET_BALANCE", obj());
                long bal = num(reply, "balance");
                SwingUtilities.invokeLater(() -> {
                    if (signedIn()) updateBalance(bal);
                });
            } catch (Exception ignored) {
                // Keep existing balance display if transient refresh fails.
            }
        });
    }

    JsonObject call(String type) throws Exception { return call(type, obj()); }

    JsonObject call(String type, JsonObject fields) throws Exception {
        return connection.call(type, fields);
    }

    <T> void submit(Callable<T> task, Consumer<T> completed) {
        submit(task, completed, this::report);
    }

    <T> void submit(Callable<T> task, Consumer<T> completed, Consumer<Throwable> failed) {
        if (busy) return;
        setBusy(true);
        var worker = new SwingWorker<T, Void>() {
            @Override protected T doInBackground() throws Exception { return task.call(); }
            @Override protected void done() {
                setBusy(false);
                if (!frame.isDisplayable()) return;
                try {
                    completed.accept(get());
                } catch (ExecutionException error) {
                    failed.accept(error.getCause());
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException error) {
                    failed.accept(error);
                }
            }
        };
        tasks.execute(worker);
    }

    void report(Throwable error) {
        String text;
        if (error instanceof Connection.ProtocolError problem) {
            if (problem.code.equals("E_SESSION_INVALID")) setUser("");
            var messages = Map.ofEntries(
                Map.entry("E_BAD_CREDENTIALS", "Invalid credentials"),
                Map.entry("E_USERNAME_TAKEN", "Username already registered"),
                Map.entry("E_NOT_AUTHENTICATED", "Sign in required"),
                Map.entry("E_SESSION_INVALID", "Session expired"),
                Map.entry("E_VALIDATION", "Invalid field"),
                Map.entry("E_INVALID_ITINERARY", "Invalid itinerary"),
                Map.entry("E_INVALID_BOOKING", "Invalid booking"),
                Map.entry("E_INSUFFICIENT_BALANCE", "Insufficient wallet balance"),
                Map.entry("E_SOLD_OUT", "Insufficient seat availability"),
                Map.entry("E_IDEMPOTENCY_CONFLICT", "Request conflict — please try again"),
                Map.entry("E_BUSY", "Server busy"),
                Map.entry("E_NOT_CANCELLABLE", "Ticket cannot be cancelled"),
                Map.entry("E_NOT_CHANGEABLE", "Ticket cannot be changed"),
                Map.entry("E_FLIGHT_NOT_FOUND", "Flight not found"),
                Map.entry("E_TICKET_NOT_FOUND", "Ticket not found"),
                Map.entry("E_BOOKING_NOT_FOUND", "Booking not found"),
                Map.entry("E_FORBIDDEN", "Access denied"));
            text = messages.getOrDefault(problem.code, "Request failed");
            if (!problem.field.isEmpty()) text += " · " + problem.field;
        } else if (error instanceof java.net.ConnectException || error instanceof java.net.SocketTimeoutException) {
            text = "Connection unavailable";
        } else if (error instanceof IOException || error instanceof IllegalArgumentException) {
            text = error.getMessage();
        } else text = "Request failed";
        status.setText(text == null || text.isBlank() ? "Request failed" : text);
    }

    void changeTicket(JsonObject ticket) {
        search.exchange(ticket);
        tabs.setSelectedComponent(search.page);
    }

    void showTickets() {
        if (tabs.getSelectedComponent() == views.tickets) views.refreshSelected(views.tickets);
        else tabs.setSelectedComponent(views.tickets);
    }

    void status(String value) { status.setText(value); }

    void updateBalance(long amount) {
        if (signedIn()) {
            balanceLabel.setText(vnd(amount));
            balanceLabel.setVisible(true);
            views.setBalance(amount);
        }
    }

    String statusText() { return status.getText(); }

    private void setBusy(boolean working) {
        busy = working;
        frame.setCursor(Cursor.getPredefinedCursor(working ? Cursor.WAIT_CURSOR : Cursor.DEFAULT_CURSOR));
        status.setText(working ? "Working…" : " ");
    }

    private void setUser(String name) {
        boolean changed = !name.equals(username);
        username = name;
        account.setText(name);
        frame.getRootPane().setDefaultButton(signedIn() ? null : signIn);
        signOut.setVisible(signedIn());
        if (!signedIn()) {
            balanceLabel.setText("");
            balanceLabel.setVisible(false);
        }
        for (int index = 1; index <= 4; ++index) {
            tabs.setEnabledAt(index, signedIn());
            if (tabs.getTabComponentAt(index) instanceof JLabel label) {
                label.setForeground(signedIn() ? Ui.INK : Color.GRAY);
            }
        }
        if (!signedIn()) {
            navigation.show(screens, "login");
            tabs.setSelectedIndex(0);
            views.clear();
            admin.clear();
            unreadNotifications = 0;
            updateNotificationsTab();
            if (changed) search.clearTrip();
        }
    }

    private void signOut() {
        submit(() -> call("LOGOUT"), ignored -> setUser(""));
    }

    private void login() {
        if (busy) return;
        authenticate("LOGIN", loginName.getText(), loginPassword, "");
    }

    private void registerAccount() {
        if (busy) return;
        var name = Ui.text("", 24);
        var email = Ui.text("", 24);
        var password = new JPasswordField(24);
        var confirmation = new JPasswordField(24);
        var form = Ui.form("Username", name, "Email", email, "Password", password, "Confirm password", confirmation);
        var hint = new JLabel("Username: 3–32 chars (letters, digits, _ or -). Password: 8+ characters.");
        hint.setFont(Ui.FONT.deriveFont(12f));
        hint.setForeground(new Color(90, 106, 125));
        if (!Ui.confirm(frame, "Create account", Ui.stack(form, Box.createVerticalStrut(4), hint), "Register")) return;
        var secret = password.getPassword();
        var repeated = confirmation.getPassword();
        boolean matches = Arrays.equals(secret, repeated);
        boolean emptyPassword = secret.length == 0;
        Arrays.fill(secret, '\0');
        Arrays.fill(repeated, '\0');
        if (name.getText().isBlank() || email.getText().isBlank() || emptyPassword) {
            status("Enter username, email, and password");
            return;
        }
        if (!matches) {
            status("Passwords do not match");
            return;
        }
        authenticate("REGISTER", name.getText(), password, email.getText());
    }

    private void authenticate(String handler, String name, JPasswordField password, String email) {
        char[] secret = password.getPassword();
        var fields = obj("username", name.strip(), "password", new String(secret));
        Arrays.fill(secret, '\0');
        password.setText("");
        if ("REGISTER".equals(handler)) fields.addProperty("email", email.strip());
        submit(() -> call(handler, fields), reply -> {
            setUser(str(reply, "username"));
            boolean administrator = reply.has("admin") && reply.get("admin").getAsBoolean();
            if (administrator) {
                balanceLabel.setText("");
                balanceLabel.setVisible(false);
            } else if (reply.has("balance")) {
                updateBalance(num(reply, "balance"));
            }
            navigation.show(screens, administrator ? "admin" : "customer");
            if (administrator) admin.refresh();
            else search.loadAirports();
        });
    }
}
