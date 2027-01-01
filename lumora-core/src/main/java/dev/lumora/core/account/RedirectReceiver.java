package dev.lumora.core.account;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Receives the answer of Microsoft's sign-in page on {@code http://localhost:<port>/}, like the launcher. Listens on this
 * computer only (127.0.0.1 and ::1, browsers take either for "localhost"). Requests without the {@code state} of this
 * sign-in are refused, so another page cannot slip in a code.
 */
final class RedirectReceiver implements AutoCloseable {
    private static final int REQUEST_MAX = 8192;

    private final ServerSocket v4;
    private final ServerSocket v6;
    private final String state;
    private final boolean german;
    private final CompletableFuture<Map<String, String>> result = new CompletableFuture<>();

    RedirectReceiver(String state, boolean german) throws IOException {
        this.state = state;
        this.german = german;
        v4 = listen("127.0.0.1", 0);
        ServerSocket six = null;
        try {
            six = listen("::1", v4.getLocalPort());
        } catch (IOException e) {
            // no IPv6 on this computer
        }
        v6 = six;
        serve(v4);
        if (v6 != null) {
            serve(v6);
        }
    }

    private static ServerSocket listen(String address, int port) throws IOException {
        ServerSocket s = new ServerSocket();
        try {
            s.bind(new InetSocketAddress(InetAddress.getByName(address), port));
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    String address() {
        return "http://localhost:" + v4.getLocalPort();
    }

    /** The parameters of the answer, or null when none came in time or the receiver was closed. */
    Map<String, String> await(long seconds) throws InterruptedException {
        try {
            return result.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException | ExecutionException e) {
            return null;
        }
    }

    private void serve(ServerSocket server) {
        Thread t = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket s = server.accept()) {
                    s.setSoTimeout(5000);
                    answer(s);
                } catch (IOException e) {
                    // closed, or a browser that hung up
                }
            }
        }, "lumora-sign-in");
        t.setDaemon(true);
        t.start();
    }

    private void answer(Socket s) throws IOException {
        String[] request = requestLine(s.getInputStream()).split(" ");
        String target = request.length < 2 ? "" : request[1];
        int q = target.indexOf('?');
        if (!request[0].equals("GET") || !(q < 0 ? target : target.substring(0, q)).equals("/")) {
            respond(s, "404 Not Found", german ? "Nicht gefunden" : "Not found", "");
            return;
        }
        Map<String, String> query = query(q < 0 ? "" : target.substring(q + 1));
        if (!state.equals(query.get("state"))) {
            respond(s, "400 Bad Request", german ? "Ungültige Anfrage" : "Invalid request",
                    german ? "Diese Antwort gehört nicht zur aktuellen Anmeldung." : "This answer does not belong to the current sign-in.");
            return;
        }
        if (query.containsKey("code")) {
            respond(s, "200 OK", german ? "Anmeldung erfolgreich" : "Signed in",
                    german ? "Du kannst dieses Fenster schließen und zu Minecraft zurückkehren." : "You can close this window and go back to Minecraft.");
        } else {
            respond(s, "200 OK", german ? "Anmeldung abgebrochen" : "Sign-in cancelled",
                    german ? "Du kannst es in Minecraft noch einmal versuchen." : "You can try again in Minecraft.");
        }
        result.complete(query);
    }

    private static String requestLine(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; b.length() < REQUEST_MAX && (c = in.read()) >= 0 && c != '\r' && c != '\n'; ) {
            b.append((char) c);
        }
        // the rest of the request: closing with unread bytes would reset the connection before the browser has the page
        in.skipNBytes(Math.min(in.available(), 1 << 16));
        return b.toString();
    }

    static Map<String, String> query(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            try {
                out.putIfAbsent(URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8),
                        eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            } catch (IllegalArgumentException e) {
                // no valid escape: not from Microsoft
            }
        }
        return out;
    }

    /** Only fixed texts of this class go into the page. */
    private static void respond(Socket s, String status, String title, String text) throws IOException {
        byte[] body = ("<!doctype html><html><head><meta charset=\"utf-8\"><title>Lumora – " + title + "</title><style>"
                + "body{font-family:Segoe UI,sans-serif;background:#070B14;color:#E8EEFA;display:flex;align-items:center;justify-content:center;height:100vh;margin:0}"
                + "div{max-width:480px;padding:32px;background:#0D1424;border:1px solid #22314F;border-radius:12px}h1{color:#3B82F6;font-size:22px}"
                + "</style></head><body><div><h1>" + title + "</h1><p>" + text + "</p></div></body></html>").getBytes(StandardCharsets.UTF_8);
        byte[] head = ("HTTP/1.1 " + status + "\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: "
                + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        s.getOutputStream().write(head);
        s.getOutputStream().write(body);
        s.getOutputStream().flush();
    }

    @Override
    public void close() {
        result.complete(null);
        for (ServerSocket s : new ServerSocket[]{v4, v6}) {
            try {
                if (s != null) {
                    s.close();
                }
            } catch (IOException e) {
                // nothing left to do
            }
        }
    }
}
