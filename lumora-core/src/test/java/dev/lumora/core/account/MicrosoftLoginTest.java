package dev.lumora.core.account;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The sign-in with made-up services; the browser is a plain request to the address in Microsoft's page. */
class MicrosoftLoginTest {
    private final FakeServices services = new FakeServices("Alex", AccountStoreTest.ALEX);
    private final MicrosoftLogin login = new MicrosoftLogin(services, false);

    static Map<String, String> query(String page) {
        return RedirectReceiver.query(URI.create(page).getRawQuery());
    }

    /** What a browser does when Microsoft sends it back; returns the first line of the answer. */
    static String visit(String address, String target) {
        try (Socket s = new Socket(InetAddress.getByName("127.0.0.1"), URI.create(address).getPort())) {
            s.getOutputStream().write(("GET " + target + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.UTF_8).lines().findFirst().orElse("");
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void signsInWithTheBrowser() throws Exception {
        StoredSession s = login.signIn(r -> { }, page -> {
            assertTrue(page.startsWith("https://login.microsoftonline.com/consumers/oauth2/v2.0/authorize?"), page);
            Map<String, String> q = query(page);
            assertEquals("S256", q.get("code_challenge_method"));
            String back = q.get("redirect_uri");
            assertEquals("HTTP/1.1 404 Not Found", visit(back, "/favicon.ico"));
            assertEquals("HTTP/1.1 400 Bad Request", visit(back, "/?code=evil&state=guessed"), "another page cannot slip in a code");
            assertEquals("HTTP/1.1 200 OK", visit(back, "/?code=good&state=" + q.get("state")));
        });
        assertEquals("Alex", s.name());
        assertEquals(AccountStoreTest.ALEX, s.uuid());
        assertEquals("77", s.xuid());
        assertEquals("new-refresh", s.refreshToken());
        assertTrue(s.valid(System.currentTimeMillis() / 1000));
        assertTrue(services.asked.get(0).contains("code=good"));
        assertTrue(services.asked.get(0).contains("code_verifier="));
        assertFalse(services.asked.get(0).contains("evil"));
    }

    @Test
    void closingTheReceiverEndsTheSignIn() throws Exception {
        AtomicReference<RedirectReceiver> receiver = new AtomicReference<>();
        assertNull(login.signIn(receiver::set, page -> receiver.get().close()));
        assertTrue(services.asked.isEmpty());
    }

    @Test
    void cancellingInTheBrowserIsToldApart() {
        LoginException e = assertThrows(LoginException.class, () -> login.signIn(r -> { }, page -> {
            Map<String, String> q = query(page);
            visit(q.get("redirect_uri"), "/?error=access_denied&state=" + q.get("state"));
        }));
        assertEquals("The sign-in was cancelled in the browser.", e.getMessage());
    }

    @Test
    void refreshesAndSaysWhatIsWrong() throws Exception {
        StoredSession old = new StoredSession("Old", AccountStoreTest.ALEX, "1", "x", 1, "old-refresh");
        assertFalse(old.valid(System.currentTimeMillis() / 1000));
        assertEquals("Alex", login.refresh(old).name());
        assertTrue(services.asked.get(0).contains("refresh_token=old-refresh"));
        services.answers.put(MicrosoftLogin.MICROSOFT + "token", FakeServices.ok("{\"access_token\":\"ms\"}"));
        assertEquals("old-refresh", login.refresh(old).refreshToken(), "the old one while there is no new one");

        services.answers.put(MicrosoftLogin.MINECRAFT + "minecraft/profile", new MicrosoftLogin.Http.Answer(404, "{}"));
        assertTrue(assertThrows(LoginException.class, () -> login.refresh(old)).getMessage().contains("no player name"));
        services.answers.put(MicrosoftLogin.MINECRAFT + "entitlements/mcstore", FakeServices.ok("{\"items\":[]}"));
        assertTrue(assertThrows(LoginException.class, () -> login.refresh(old)).getMessage().contains("no licence"));
        services.answers.put(MicrosoftLogin.XSTS, new MicrosoftLogin.Http.Answer(401, "{\"XErr\":2148916238}"));
        assertTrue(assertThrows(LoginException.class, () -> login.refresh(old)).getMessage().contains("Child account"));
        services.answers.put(MicrosoftLogin.MICROSOFT + "token", new MicrosoftLogin.Http.Answer(400, "{\"error\":\"invalid_grant\"}"));
        assertTrue(assertThrows(LoginException.class, () -> login.refresh(old)).getMessage().contains("expired"));
        assertThrows(LoginException.class, () -> login.refresh(new StoredSession("A", AccountStoreTest.ALEX, null, null, 0, null)));
    }
}
