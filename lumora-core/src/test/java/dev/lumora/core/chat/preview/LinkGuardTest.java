package dev.lumora.core.chat.preview;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LinkGuardTest {
    private static boolean known(String url) {
        return LinkGuard.known(LinkGuard.parse(url));
    }

    /** Only literal addresses: nothing is looked up. */
    private static boolean isPublic(String ip) throws UnknownHostException {
        return LinkGuard.isPublic(InetAddress.getByName(ip));
    }

    @Test
    void ordinaryLinks() {
        for (String ok : List.of("https://imgur.com/a.png", "http://example.com", "HTTPS://Example.com/x?y=z#w", "https://example.com:443/",
                "http://example.com:80/", "www.youtube.com/watch?v=x", "https://example.com/a b|c", "https://example.com./x")) {
            assertNotNull(LinkGuard.parse(ok), ok);
        }
        assertEquals("https://www.youtube.com/x", LinkGuard.parse("www.youtube.com/x").toString());
        assertEquals("http://rebind.example/a%20b?q=%2F", LinkGuard.parse("http://Rebind.Example./a%20b?q=%2F#x").toString(),
                "the request goes to exactly the name that was checked");
    }

    @Test
    void refusedBeforeAnythingIsAsked() {
        for (String bad : new String[] {null, "", "   ", "file:///C:/secret.png", "ftp://example.com/x", "jar:http://example.com/a!/b",
                "javascript:alert(1)", "data:image/png;base64,AAAA", "//example.com/x", "example.com/x", "/x", "mailto:a@example.com",
                "https://example.com:8080/", "http://example.com:443/", "https://example.com:80/", "http://example.com:25565/",
                "https://imgur.com@evil.tld/x.png", "https://user:pw@imgur.com/x", "https://@imgur.com/",
                "http://localhost/", "http://LOCALHOST./", "http://a.localhost/", "http://router/", "http://fritz.local/", "http://nas.lan/",
                "http://x.internal/", "http://printer.home.arpa/", "http://2130706433/", "http://0x7f000001/", "http:///x", "https://",
                "http://exa mple.com/", "https://example.com/%zz", "https://example.com/" + "a".repeat(3000)}) {
            assertNull(LinkGuard.parse(bad), bad);
        }
    }

    @Test
    void lookalikesAreNotKnown() {
        for (String site : List.of("https://imgur.com/a", "https://i.imgur.com/a.png", "https://I.IMGUR.COM/a.png", "https://imgur.com./a",
                "https://youtu.be/abc", "www.youtube.com/x", "https://raw.githubusercontent.com/x")) {
            assertTrue(known(site), site);
        }
        for (String fake : List.of("https://evil-imgur.com/a", "https://imgur.com.evil.tld/a", "https://ximgur.com", "https://imgur.co/a",
                "https://evil.tld/imgur.com", "https://evil.tld/?u=https://imgur.com", "https://evil.tld#imgur.com", "https://com")) {
            assertFalse(LinkGuard.parse(fake) != null && known(fake), fake);
        }
    }

    @Test
    void neverTheOwnComputerOrTheHomeNetwork() throws UnknownHostException {
        for (String home : List.of("127.0.0.1", "127.8.9.1", "0.0.0.0", "0.1.2.3", "10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1",
                "169.254.169.254", "100.64.0.1", "100.127.255.255", "192.0.0.1", "192.0.2.5", "198.18.0.1", "198.19.1.1", "198.51.100.7",
                "203.0.113.9", "224.0.0.1", "239.1.1.1", "240.0.0.1", "255.255.255.255",
                "::", "::1", "fe80::1", "fec0::1", "fc00::1", "fd12:3456::1", "ff02::1", "::ffff:127.0.0.1", "::ffff:192.168.1.1", "::127.0.0.1",
                "64:ff9b::7f00:1", "64:ff9b::c0a8:101", "2002:7f00:1::", "2002:c0a8:101::1", "2001:0:1:2::1")) {
            assertFalse(isPublic(home), home);
        }
        for (String internet : List.of("1.1.1.1", "8.8.8.8", "93.184.216.34", "172.15.0.1", "172.32.0.1", "100.63.0.1", "100.128.0.1",
                "192.169.0.1", "169.253.0.1", "198.20.0.1", "223.255.255.1", "2606:4700:4700::1111", "2a00:1450:4001::1", "64:ff9b::808:808",
                "2002:808:808::1")) {
            assertTrue(isPublic(internet), internet);
        }
        assertFalse(LinkGuard.isPublic(null));
    }

    @Test
    void ipv4WrittenAsIpv6() throws UnknownHostException {
        byte[] mapped = new byte[16];
        mapped[10] = (byte) 0xFF;
        mapped[11] = (byte) 0xFF;
        mapped[12] = 127;
        mapped[15] = 1;
        assertFalse(LinkGuard.isPublic(InetAddress.getByAddress(mapped)));
        assertFalse(LinkGuard.isPublic(java.net.Inet6Address.getByAddress("x.tld", mapped, -1)), "kept as an IPv6 address");
    }
}
