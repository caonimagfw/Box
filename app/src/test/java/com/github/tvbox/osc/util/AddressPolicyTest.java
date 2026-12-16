package com.github.tvbox.osc.util;

import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collections;

import okhttp3.dnsoverhttps.DnsOverHttps;

import static org.junit.Assert.assertEquals;

public class AddressPolicyTest {
    @Test
    public void ipv4FirstPreservesOrderWithinEachFamily() throws Exception {
        InetAddress ipv6 = InetAddress.getByName("2001:db8::1");
        InetAddress first = InetAddress.getByName("192.0.2.1");
        InetAddress second = InetAddress.getByName("192.0.2.2");
        assertEquals(Arrays.asList(first, second, ipv6),
                DnsOverHttps.orderAddresses("example.test", Arrays.asList(ipv6, first, second), true));
        assertEquals(Arrays.asList(first, second),
                DnsOverHttps.orderAddresses("example.test", Arrays.asList(ipv6, first, second), false));
        assertEquals(Collections.singletonList(ipv6),
                DnsOverHttps.orderAddresses("example.test", Collections.singletonList(ipv6), true));
    }

    @Test(expected = UnknownHostException.class)
    public void ipv4OnlyRejectsIpv6OnlyResult() throws Exception {
        DnsOverHttps.orderAddresses("example.test",
                Collections.singletonList(InetAddress.getByName("2001:db8::1")), false);
    }
}
