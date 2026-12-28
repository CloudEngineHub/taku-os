package org.agentos.lab;

import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.net.SocketFactory;

/** Keep the URL hostname for TLS, SNI and Host, but dial only this hop's validated addresses. */
final class PinnedHttpsConnection {
    private PinnedHttpsConnection() {}

    static HttpURLConnection open(URI uri, List<InetAddress> addresses, SocketFactory sockets)
            throws ReflectiveOperationException, MalformedURLException {
        // The platform broker has libcore's module API. Never fall back to a new system DNS lookup.
        Class<?> factoryClass = Class.forName("libcore.net.http.HttpURLConnectionFactory");
        Class<?> dnsClass = Class.forName("libcore.net.http.Dns");
        Object factory = factoryClass.getMethod("createInstance").invoke(null);
        String host = uri.getHost();
        List<InetAddress> pinned = List.copyOf(addresses);
        Object dns = java.lang.reflect.Proxy.newProxyInstance(dnsClass.getClassLoader(),
                new Class<?>[]{dnsClass}, (proxy, method, args) -> switch (method.getName()) {
                    case "lookup" -> {
                        if (!(args[0] instanceof String target) || !host.equalsIgnoreCase(target))
                            throw new UnknownHostException();
                        yield pinned;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "TakuServicePinnedDns";
                    default -> throw new UnsupportedOperationException();
                });
        factoryClass.getMethod("setDns", dnsClass).invoke(factory, dns);
        // Neither a shared pool nor an ambient proxy may choose an address from another lookup.
        factoryClass.getMethod("setNewConnectionPool", int.class, long.class, TimeUnit.class)
                .invoke(factory, 0, 1L, TimeUnit.SECONDS);
        return (HttpURLConnection) factoryClass.getMethod("openConnection", URL.class, SocketFactory.class, Proxy.class)
                .invoke(factory, uri.toURL(), sockets, Proxy.NO_PROXY);
    }
}
