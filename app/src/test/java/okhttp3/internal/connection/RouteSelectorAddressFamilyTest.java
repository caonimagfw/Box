package okhttp3.internal.connection;

import org.junit.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.Arrays;

import okhttp3.Address;
import okhttp3.EventListener;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Route;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class RouteSelectorAddressFamilyTest {
    @Test public void postponedIpv4StillPrecedesIpv6() throws Exception {
        InetAddress failedIpv4 = InetAddress.getByName("192.0.2.1");
        InetAddress healthyIpv4 = InetAddress.getByName("192.0.2.2");
        InetAddress ipv6 = InetAddress.getByName("2001:db8::1");
        OkHttpClient client = new OkHttpClient();
        Address address = new Address("example.test", 80,
                host -> Arrays.asList(ipv6, failedIpv4, healthyIpv4), client.socketFactory(),
                null, null, null, client.proxyAuthenticator(), Proxy.NO_PROXY,
                client.protocols(), client.connectionSpecs(), client.proxySelector());
        RouteDatabase db = new RouteDatabase();
        db.failed(new Route(address, Proxy.NO_PROXY, new InetSocketAddress(failedIpv4, 80)));
        RouteSelector selector = new RouteSelector(address, db,
                client.newCall(new Request.Builder().url("http://example.test/").build()), EventListener.NONE);
        RouteSelector.Selection routes = selector.next();
        assertEquals(healthyIpv4, routes.next().socketAddress().getAddress());
        assertEquals(failedIpv4, routes.next().socketAddress().getAddress());
        assertEquals(ipv6, routes.next().socketAddress().getAddress());
        assertFalse(routes.hasNext());
    }
}
