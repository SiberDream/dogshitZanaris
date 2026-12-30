import io.netty.buffer.PooledByteBufAllocator;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import net.rsprox.proxy.ProxyService;
import net.rsprox.proxy.target.ProxyTargetConfig;
import net.rsprox.proxy.target.YamlProxyTargetConfig;
import net.rsprox.proxy.util.NopSessionMonitor;

public final class Launch {
    private static final String TARGET_NAME = "dogshitZanaris League X";

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--check")) {
            Class.forName("net.rsprox.proxy.ProxyService", false, Launch.class.getClassLoader());
            checkRecordingDisabled();
            checkServer();
            System.out.println("League X endpoint reachable on TCP 1337");
            return;
        }
        SwingUtilities.invokeLater(Launch::show);
    }

    private static void show() {
        JFrame frame = new JFrame("dogshitZanaris");
        JLabel status = new JLabel("  Starting League X…");
        JButton launch = new JButton("Launch another client");
        launch.setEnabled(false);
        JButton close = new JButton("Close");
        close.addActionListener(event -> System.exit(0));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(launch);
        buttons.add(close);
        frame.add(status, BorderLayout.CENTER);
        frame.add(buttons, BorderLayout.SOUTH);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setSize(390, 115);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        new Thread(() -> {
            try {
                checkRecordingDisabled();
                checkServer();
                ProxyService proxy = new ProxyService(PooledByteBufAllocator.DEFAULT);
                proxy.start(null, null, (percent, action, detail, progress) -> update(status, detail));
                var target = proxy.getProxyTargets().stream()
                    .filter(entry -> entry.getName().equals(TARGET_NAME))
                    .findFirst().orElseThrow(() -> new IllegalStateException("League X target is missing."));
                if (target.getBinaryFolder() != null) throw new IllegalStateException("Traffic recording must be disabled for League X.");
                launchClient(proxy, target, status);
                SwingUtilities.invokeLater(() -> {
                    status.setText("  Keep this window open while you play.");
                    launch.addActionListener(event -> launchAnotherClient(frame, status, launch, proxy, target));
                    launch.setEnabled(true);
                });
            } catch (Exception failure) {
                failure.printStackTrace();
                SwingUtilities.invokeLater(() -> {
                    JOptionPane.showMessageDialog(frame, failure.getMessage(), "Unable to start League X", JOptionPane.ERROR_MESSAGE);
                    System.exit(1);
                });
            }
        }, "league-x-launch").start();
    }

    private static void launchAnotherClient(JFrame frame, JLabel status, JButton launch, ProxyService proxy, ProxyTargetConfig target) {
        launch.setEnabled(false);
        new Thread(() -> {
            try {
                launchClient(proxy, target, status);
            } catch (Exception failure) {
                failure.printStackTrace();
                SwingUtilities.invokeLater(() -> JOptionPane.showMessageDialog(
                    frame, failure.getMessage(), "Unable to launch another client", JOptionPane.ERROR_MESSAGE));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    status.setText("  Keep this window open while you play.");
                    launch.setEnabled(true);
                });
            }
        }, "league-x-launch").start();
    }

    private static void launchClient(ProxyService proxy, ProxyTargetConfig target, JLabel status) {
        update(status, "Starting RuneLite…");
        int port = proxy.allocatePort();
        proxy.launchRuneLiteClient(NopSessionMonitor.INSTANCE, null, port, proxy.initializeHttpServer(port, target));
    }

    private static void update(JLabel status, String message) {
        SwingUtilities.invokeLater(() -> status.setText("  " + message));
    }

    private static void checkRecordingDisabled() {
        Path config = Path.of(System.getProperty("user.home"), ".rsprox", "proxy-targets.yaml");
        var target = YamlProxyTargetConfig.Companion.load(config).getEntries().stream()
            .filter(entry -> entry.getName().equals(TARGET_NAME))
            .findFirst().orElseThrow(() -> new IllegalStateException("League X target is missing."));
        if (target.getExportBinaries()) throw new IllegalStateException("Traffic recording must be disabled for League X.");
    }

    private static void checkServer() throws Exception {
        URI config = URI.create(Files.readString(Path.of("server-url.txt")).trim());
        var http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
        var request = HttpRequest.newBuilder(config).timeout(Duration.ofSeconds(8)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200 || !response.body().lines().anyMatch("param=25=243"::equals)) {
            throw new IllegalStateException("Expected the revision 243 startup configuration at " + config + " (HTTP " + response.statusCode() + ").");
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(config.getHost(), 1337), 5_000);
        }
    }
}
