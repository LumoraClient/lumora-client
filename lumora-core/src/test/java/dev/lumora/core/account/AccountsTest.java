package dev.lumora.core.account;

import dev.lumora.core.FakePlatform;
import dev.lumora.core.social.GameSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Switching between made-up accounts; the game is a field. */
class AccountsTest {
    private static final String ALEX = AccountStoreTest.ALEX;
    private static final String TOBY = AccountStoreTest.TOBY;
    private static final String MIA = "44444444444444444444444444444444";
    @TempDir
    Path dir;
    private FakePlatform platform;
    private AccountStore store;
    private final FakeServices services = new FakeServices("Mia", MIA);
    private String used;
    private RuntimeException broken;

    @BeforeEach
    void setUp() throws IOException {
        platform = new FakePlatform(dir);
        platform.gameSession = Optional.of(new GameSession("Alex", ALEX, () -> "t"));
        store = new AccountStore(dir.resolve("auth"), AccountStoreTest.WINDOWS);
        store.save(AccountStoreTest.session("Alex", ALEX));
        store.save(AccountStoreTest.session("Toby", TOBY));
    }

    private Accounts accounts(Consumer<String> browser) {
        Accounts a = new Accounts(platform, (name, uuid, token) -> () -> {
            if (broken != null) {
                throw broken;
            }
            used = name + " " + token;
            platform.gameSession = Optional.of(new GameSession(name, uuid.toString(), () -> token));
        }, store, new MicrosoftLogin(services, false), browser, false);
        a.reload();
        return a;
    }

    private static boolean finish(Accounts a) throws InterruptedException {
        for (int i = 0; i < 1000 && a.state() != Accounts.State.IDLE; i++) {
            if (a.poll()) {
                return true;
            }
            Thread.sleep(5);
        }
        assertEquals(Accounts.State.IDLE, a.state());
        return false;
    }

    @Test
    void switchesToAnAccountOfTheLauncher() throws Exception {
        Accounts a = accounts(p -> { });
        assertEquals(List.of("Alex", "Toby"), a.entries().stream().map(Accounts.Entry::name).toList());
        assertEquals(ALEX, a.current());
        a.use(TOBY);
        assertNull(used, "only poll changes the game");
        assertTrue(finish(a));
        assertEquals("Toby access-Toby", used);
        assertEquals(TOBY, a.current());
        assertTrue(services.asked.isEmpty(), "the token is still good");
    }

    @Test
    void anOldTokenIsRenewedAndKept() throws Exception {
        store.save(new StoredSession("Mia", MIA, "1", "old", 1, "r"));
        Accounts a = accounts(p -> { });
        a.use(MIA);
        assertTrue(finish(a));
        assertEquals("new-refresh", store.load(MIA).refreshToken());
        assertFalse(used.endsWith(" old"));
    }

    @Test
    void signsInAndKeepsTheAccount() throws Exception {
        Accounts a = accounts(page -> {
            Map<String, String> q = MicrosoftLoginTest.query(page);
            MicrosoftLoginTest.visit(q.get("redirect_uri"), "/?code=c&state=" + q.get("state"));
        });
        a.add();
        assertTrue(finish(a));
        assertEquals(MIA, a.current());
        assertEquals(List.of("Alex", "Toby", "Mia"), a.entries().stream().map(Accounts.Entry::name).toList());
    }

    @Test
    void cancellingWhileTheBrowserIsOpenChangesNothing() throws Exception {
        Accounts a = accounts(page -> { });
        a.add();
        for (int i = 0; i < 1000 && a.state() != Accounts.State.BROWSER; i++) {
            Thread.sleep(5);
        }
        assertEquals(Accounts.State.BROWSER, a.state());
        assertNotNull(a.page());
        a.cancel();
        assertEquals(Accounts.State.IDLE, a.state());
        Thread.sleep(50);
        assertFalse(a.poll());
        assertNull(a.error());
        assertNull(used);
        assertEquals(2, store.list().size());
    }

    @Test
    void neverInAWorldAndFailuresAreTold() throws Exception {
        Accounts a = accounts(p -> { });
        platform.inWorld = true;
        a.use(TOBY);
        assertFalse(finish(a));
        assertEquals("The account cannot be switched in a world.", a.error());
        platform.inWorld = false;
        broken = new IllegalStateException("secret");
        a.use(TOBY);
        assertFalse(finish(a));
        assertEquals("Switching the account failed.", a.error());
        a.use(UUID.randomUUID().toString());
        assertFalse(finish(a));
        assertTrue(a.error().contains("expired"));
        assertNull(used);
    }

    @Test
    void theAccountInUseIsNotRemoved() {
        Accounts a = accounts(p -> { });
        a.remove(ALEX);
        a.remove(TOBY);
        assertEquals(List.of("Alex"), a.entries().stream().map(Accounts.Entry::name).toList());
    }
}
