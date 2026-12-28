package flight.server;

import javax.swing.*;
import java.awt.GraphicsEnvironment;
import java.time.YearMonth;
import java.util.List;

import static flight.server.Wire.*;

final class Program {
    void start(String[] args) {
        if(args.length>0&&args[0].equals("--seed-month")) {
            seed(args);
            return;
        }
        boolean headless=List.of(args).contains("--headless")||GraphicsEnvironment.isHeadless();
        try(var server=new Server()) {
            var shutdown=new Thread(server::close,"flight-shutdown");
            Runtime.getRuntime().addShutdownHook(shutdown);
            if(!headless) SwingUtilities.invokeLater(()->{
                try {
                    for(var style:UIManager.getInstalledLookAndFeels()) if(style.getName().equals("Nimbus")) {
                        UIManager.setLookAndFeel(style.getClassName());
                        break;
                    }
                } catch(ReflectiveOperationException|UnsupportedLookAndFeelException ignored) {}
                new Monitor(server).open();
            });
            try { server.serve(); }
            finally {
                try { Runtime.getRuntime().removeShutdownHook(shutdown); } catch(IllegalStateException ignored) {}
            }
        } catch(Exception error) {
            System.err.println(error.getMessage());
            if(!headless) SwingUtilities.invokeLater(()->JOptionPane.showMessageDialog(null,error.getMessage(),
                "Flight Ticket Server",JOptionPane.ERROR_MESSAGE));
        }
    }
    private void seed(String[] args) {
        try {
            if(args.length>2) throw new IllegalArgumentException("Expected a month in YYYY-MM format");
            var month=args.length==2?YearMonth.parse(args[1]):YearMonth.now();
            if(month.getYear()<1||month.getYear()>9999) throw new IllegalArgumentException("Invalid year");
            var lock=new java.net.ServerSocket();
            try(lock) {
                lock.bind(new java.net.InetSocketAddress(env("FLIGHT_BIND","127.0.0.1"),option("FLIGHT_PORT",4700,1,65535)));
                try(var database=new Database(configuredPath("FLIGHT_DB","flight-ticket.db").toString())) {
                    System.out.println(month+" - "+MonthlySchedule.populate(database,month)+" flights added");
                }
            }
        } catch(Exception error) {
            System.err.println(error.getMessage());
            System.exit(1);
        }
    }

}
