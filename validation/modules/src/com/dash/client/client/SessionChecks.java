package com.dash.client.client;

import java.util.List;

/** Pure address and opt-in tests. No DNS, network or file access. */
public final class SessionChecks {
    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        var saved = new DoubleSession.Selection("  ExAMple.Org. ", true);
        require(saved.matches("example.org:25565"), "default port");
        require(!saved.matches("example.org:25566"), "port scope");
        require(!saved.matches("example.org.evil"), "hostname scope");
        require(!saved.matches(null), "local game");
        require(!new DoubleSession.Selection("example.org", false).matches("example.org"), "disabled");
        require(new DoubleSession.Selection("[::1]:25565", true).matches("::1"), "ipv6");
        require(new DoubleSession.Selection("привіт.example", true).matches(
                java.net.IDN.toASCII("привіт.example")), "international name");
        require(new DoubleSession.Selection("127.0.0.1:1", true).matches("127.0.0.1:1"), "ipv4");
        for (String bad : List.of("", " ", "server:", "host:-1", "host:0", "host:65536", "host:part",
                "a..b", "127.0.0.999", "https://example.org", "server user", "user@host",
                "host/\nname", "foo:1:2", "[::1", "host%1", ":25565", "x".repeat(64) + ".org")) {
            try {
                new DoubleSession.Selection(bad, true);
                throw new AssertionError("Accepted malformed address " + bad);
            } catch (IllegalArgumentException expected) {
                require(!saved.matches(bad), "malformed match");
            }
        }
        System.out.println("PASS Double Session address validation, isolation, IPv4, IPv6, IDN and opt-out");
    }
}
