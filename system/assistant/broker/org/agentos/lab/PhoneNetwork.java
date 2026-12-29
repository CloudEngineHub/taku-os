package org.agentos.lab;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The phone's route to the internet for processes of the system user (the task broker and the
 * assistant app), whose traffic an on-device proxy app does not pick up by itself.
 */
public final class PhoneNetwork {
    public static final PhoneNetwork SYSTEM = new PhoneNetwork(new File("/data/local/agentos/network-proxy"), 7890);
    private static final int LISTENING_TIMEOUT_MS = 200;
    // The proxy runs on this phone, and taku-netguard guards only loopback proxy ports. Fixed
    // addresses also keep reading the setting free of DNS lookups that no request deadline bounds.
    private static final byte[] IPV4_LOOPBACK = {127, 0, 0, 1};
    private static final Map<String, byte[]> LOOPBACK_HOSTS = Map.of(
            "127.0.0.1", IPV4_LOOPBACK,
            "localhost", IPV4_LOOPBACK,
            "[::1]", new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1});
    private static volatile boolean androidProxyFailed;
    private final File setting, automaticMarker;
    private final int automaticPort;
    private final AndroidProxy androidProxy;

    /** {@code automaticPort}: the preinstalled FlClash port that {@code taku-runtime-start} writes on its own. */
    PhoneNetwork(File setting, int automaticPort) {
        this(setting, automaticPort, PhoneNetwork::androidProxy);
    }

    interface AndroidProxy {
        Route read() throws IOException;
    }

    /** Both the proxy and its exclusions are fixed when a native process starts. */
    record Route(String endpoint, String exclusions) {
        static Route of(String endpoint) {
            return new Route(endpoint == null ? "" : endpoint, "");
        }
    }

    PhoneNetwork(File setting, int automaticPort, AndroidProxy androidProxy) {
        this.androidProxy = androidProxy;
        this.setting = setting;
        automaticMarker = new File(setting.getPath() + ".auto");
        this.automaticPort = automaticPort;
    }

    public static HttpURLConnection openConnection(URL url) throws IOException {
        return SYSTEM.open(url);
    }

    /** Services on this phone are always reached directly: the proxy has no business with their traffic. */
    public HttpURLConnection open(URL url) throws IOException {
        Proxy proxy = LOOPBACK_HOSTS.containsKey(url.getHost().toLowerCase(Locale.ROOT)) ? Proxy.NO_PROXY : proxy();
        return (HttpURLConnection) (proxy == null ? url.openConnection() : url.openConnection(proxy));
    }

    /**
     * The proxy setting in effect, or null for the phone's own route. The image points at its
     * preinstalled FlClash before the user has ever opened it, so that automatic setting counts only
     * while FlClash listens; without it the phone's other apps go direct too. A proxy the user set
     * is never bypassed.
     */
    String endpoint() throws IOException {
        if (!setting.isFile()) return null;
        String value = new String(Files.readAllBytes(setting.toPath()), StandardCharsets.UTF_8).trim();
        boolean automatic = automaticMarker.isFile() && value.equals("http://127.0.0.1:" + automaticPort);
        return automatic && !listening(automaticPort) ? null : value;
    }

    /**
     * Keep the configured Taku route when in use. Otherwise Codex needs the same proxy and
     * exclusions Android gives applications for this network.
     */
    Route runtimeRoute() throws IOException {
        String configured = endpoint();
        return configured == null ? androidProxy.read() : Route.of(configured);
    }

    /** {@code ConnectivityManager.getDefaultProxy()} without a Context, which the broker does not have. */
    private static Route androidProxy() {
        try {
            Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class)
                    .invoke(null, "connectivity");
            if (binder == null) return Route.of(null);
            Object connectivity = Class.forName("android.net.IConnectivityManager$Stub")
                    .getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
            // No network means the one Android routes this UID through, a VPN included.
            Method read = Class.forName("android.net.IConnectivityManager")
                    .getMethod("getProxyForNetwork", Class.forName("android.net.Network"));
            Object proxy = read.invoke(connectivity, new Object[] {null});
            if (proxy == null) return Route.of(null);
            String endpoint = proxyUrl((String) proxy.getClass().getMethod("getHost").invoke(proxy),
                    (Integer) proxy.getClass().getMethod("getPort").invoke(proxy));
            if (endpoint == null) return Route.of(null);
            String[] exclusions = (String[]) proxy.getClass().getMethod("getExclusionList").invoke(proxy);
            return new Route(endpoint, noProxy(exclusions));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            // Asked every few seconds: say it once.
            if (!androidProxyFailed) System.err.println("Android proxy unavailable: " + unavailable.getClass().getSimpleName());
            androidProxyFailed = true;
            return Route.of(null);
        }
    }

    /** Convert Android's wildcard domains to the suffix notation understood by NO_PROXY. */
    static String noProxy(String[] exclusions) {
        Set<String> domains = new LinkedHashSet<>();
        if (exclusions != null) for (String entry : exclusions) {
            if (entry == null) continue;
            String domain = entry.trim();
            if (domain.startsWith("*.")) domain = domain.substring(1);
            if (!domain.isEmpty() && domain.matches("[A-Za-z0-9._:/\\[\\]-]+")) domains.add(domain);
        }
        return String.join(",", domains);
    }

    /** Null unless Android's {@code host} and {@code port} name a usable proxy; a PAC proxy still starting has no port. */
    static String proxyUrl(String host, int port) {
        if (host == null || port < 1 || port > 65535) return null;
        boolean ipv6 = host.indexOf(':') >= 0;
        if (!host.matches(ipv6 ? "[0-9A-Fa-f:.]+" : "[A-Za-z0-9._-]+")) return null;
        return "http://" + (ipv6 ? "[" + host + "]" : host) + ":" + port;
    }

    private static boolean listening(int port) {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress(InetAddress.getByAddress(IPV4_LOOPBACK), port), LISTENING_TIMEOUT_MS);
            return true;
        } catch (IOException closed) {
            return false;
        }
    }

    /** Read once per connection so the route checked by the caller is the route used. */
    Proxy proxy() throws IOException {
        String configured = endpoint();
        if (configured == null) return null;
        URI endpoint;
        try {
            endpoint = new URI(configured);
        } catch (URISyntaxException invalid) {
            throw new IOException("Invalid phone network proxy configuration");
        }
        byte[] loopback = endpoint.getHost() == null
                ? null : LOOPBACK_HOSTS.get(endpoint.getHost().toLowerCase(Locale.ROOT));
        if (!"http".equals(endpoint.getScheme()) || endpoint.getUserInfo() != null
                || endpoint.getPort() < 1 || endpoint.getPort() > 65535) {
            throw new IOException("Invalid phone network proxy configuration");
        }
        if (loopback == null) {
            throw new IOException("Phone network proxy must be http://127.0.0.1, http://[::1] or http://localhost");
        }
        InetAddress address = InetAddress.getByAddress(endpoint.getHost(), loopback);
        return new Proxy(Proxy.Type.HTTP, new InetSocketAddress(address, endpoint.getPort()));
    }
}
