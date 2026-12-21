package flight.client;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

public final class Program {
    public void start() {
        SwingUtilities.invokeLater(() -> {
            try {
                for (var style : UIManager.getInstalledLookAndFeels()) {
                    if ("Nimbus".equals(style.getName())) {
                        UIManager.setLookAndFeel(style.getClassName());
                        break;
                    }
                }
            } catch (ReflectiveOperationException | javax.swing.UnsupportedLookAndFeelException ignored) {
                // Swing's default look and feel is available.
            }
            new FlightWindow(new Connection()).open();
        });
    }
}
