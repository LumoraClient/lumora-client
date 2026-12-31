package dev.lumora.social.server;

import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Role;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Overview, export and deletion of an account; {@link AccountPgTest} runs the same with PostgreSQL. */
class AccountTest extends ServerFixture {
    private static final long GRACE = DeletionService.graceMs;
    private static final String DM = Conv.dm(MAX.uuid, TOBY.uuid);

    @AfterEach
    void standard() {
        DeletionService.graceMs = GRACE;
    }

    /** Leaves an entry of the release service, which only exists with a database. */
    void actOnReleases(Profile p) throws Exception {
    }

    /** Whether the store still knows anything of the account; for the PostgreSQL test. */
    void checkNothingIsLeft(String uuid) throws Exception {
        try (var files = Files.list(data)) {
            for (var f : files.filter(Files::isRegularFile).toList()) {
                assertFalse(Files.readString(f).contains(uuid), f.getFileName().toString());
            }
        }
        try (var files = Files.list(data.resolve("messages"))) {
            for (var f : files.toList()) {
                assertFalse(f.getFileName().toString().contains(uuid));
                assertFalse(Files.readString(f).contains(uuid));
            }
        }
    }

    /** Uses everything of phase 2, in both directions, between friends. */
    static void useEverythingNew(TestPlayer a, TestPlayer b, String text) throws Exception {
        for (TestPlayer[] pair : new TestPlayer[][]{{a, b}, {b, a}}) {
            TestPlayer p = pair[0];
            String other = pair[1].profile.uuid;
            String own = p == a ? text : "Fremdes";
            String folder = p.ok("{'op':'friend.folder.save','position':3,'color':9133302,'icon':'star'}").get("id").toString();
            p.ok("{'op':'friend.meta','uuid':'" + other + "','favorite':true,'pinned':true,'position':7,'color':9133302,'folders':["
                    + folder + "]}");
            p.ok("{'op':'privacy.set','key':'online','level':'friends_of_friends'}");
            p.ok("{'op':'privacy.exception','uuid':'" + other + "','key':'last_seen','allow':false}");
            p.ok("{'op':'status.text.set','text':'" + own + "','emoji':'house','until':0}");
            p.ok("{'op':'report','uuid':'" + other + "','reason':'cheating','text':'" + own + " gemeldet'}");
            p.ok("{'op':'msg.read','conv':'" + Conv.dm(a.profile.uuid, b.profile.uuid) + "','id':1000000}");
        }
    }

    /** Somebody who was declined and may not ask again for a while. */
    static void decline(TestPlayer asks, TestPlayer declines) throws Exception {
        asks.ok("{'op':'friend.request','name':'" + declines.profile.name + "'}");
        declines.ok("{'op':'friend.decline','uuid':'" + asks.profile.uuid + "'}");
    }

    @Test
    void theExportHoldsWhatPhase2Added() throws Exception {
        start();
        try (TestPlayer max = TestPlayer.login(server.port(), MAX); TestPlayer toby = TestPlayer.login(server.port(), TOBY);
             TestPlayer sarah = TestPlayer.login(server.port(), SARAH)) {
            TestPlayer.befriend(max, toby);
            useEverythingNew(max, toby, "Eigenes");
            decline(max, sarah);
            sarah.ok("{'op':'privacy.exception','uuid':'" + MAX.uuid + "','key':'online','allow':false}");
            sarah.ok("{'op':'report','uuid':'" + MAX.uuid + "','reason':'other','text':'Nur fuer das Team'}");
        }
        List<String> log = Js.list(api.export(MAX.uuid), "log", a -> Js.str(a, "action", ""));
        assertFalse(log.contains("privacy") || log.contains("settings"), "would grow with every click: " + log);
        // logins are forgotten sooner than what is about the safety of the account
        assertTrue(log.contains("login") && log.contains("report"), log.toString());
        store.forgetAudits(Long.MAX_VALUE, 0);
        List<String> left = Js.list(api.export(MAX.uuid), "log", a -> Js.str(a, "action", ""));
        assertEquals(log.stream().filter(a -> !a.equals("login")).toList(), left);
        String all = api.export(MAX.uuid).toString();
        for (String part : List.of("Eigenes", "house", "Eigenes gemeldet", "cheating", "last_seen", "friends_of_friends", "9133302",
                "favorite",
                "pinned", "star")) {
            assertTrue(all.contains(part), part + " is missing in " + all);
        }
        // what others wrote or set about the account is theirs: a report or an exception would tell who made it
        assertFalse(all.contains("Fremdes") || all.contains("Nur fuer das Team"), all);
        for (String theirs : List.of("privacy", "reports")) {
            assertFalse(String.valueOf(api.export(MAX.uuid).get(theirs)).contains(SARAH.uuid), theirs);
        }
    }

    @Test
    void aDeletionTakesWhatPhase2Added() throws Exception {
        start();
        TestPlayer max = TestPlayer.login(server.port(), MAX);
        try (max; TestPlayer toby = TestPlayer.login(server.port(), TOBY); TestPlayer sarah = TestPlayer.login(server.port(), SARAH)) {
            TestPlayer.befriend(max, toby);
            useEverythingNew(toby, max, "Eigenes");
            decline(toby, sarah);
            decline(sarah, toby);
            DeletionService.graceMs = 100;
            api.requestDeletion(TOBY.uuid);
            assertEquals("account.deleted", Js.str(toby.wire.expect("rejected"), "code", ""));
            DeletionService.graceMs = GRACE;
            SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "the deletion");
            // the friend is no longer sorted, no exception is left, and the open report has lost its author
            max.await("friend.meta", o -> Js.obj(o, "friends").has(TOBY.uuid) && Js.obj(o, "friends").get(TOBY.uuid).isJsonNull());
            max.await("privacy", o -> o.getAsJsonArray("exceptions").isEmpty());
        }
        SocialServerTest.await(() -> {
            try {
                return store.accounts().deletions().isEmpty();
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the job");
        assertFalse(api.export(MAX.uuid).toString().contains(TOBY.uuid));
        restart();
        assertFalse(api.export(MAX.uuid).toString().contains("Eigenes"));
        stop();
        checkNothingIsLeft(TOBY.uuid);
        checkAuthorIsGone("Eigenes gemeldet");
    }

    /** Also without a restart in between. */
    @Test
    void theReportOfADeletedAccountCanBeClosed() throws Exception {
        start();
        login(MOD);
        rank(MOD, "team");
        login(MAX);
        RawClient toby = login(TOBY);
        long id = Js.num(toby.ok("{\"op\":\"report\",\"uuid\":\"" + MAX.uuid + "\",\"reason\":\"spam\",\"text\":\"x\"}"), "id", 0);
        DeletionService.graceMs = 100;
        api.requestDeletion(TOBY.uuid);
        SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "the deletion");
        JsonObject closed = api.closeReport(MOD.uuid, id, "erledigt");
        assertNotNull(closed);
        assertTrue(closed.get("reporter").isJsonNull(), closed.toString());
        assertEquals("closed", Js.str(closed, "status", ""));
        assertNull(api.closeReport(MOD.uuid, id, "noch einmal"));
    }

    /** The report is still there for the moderators. */
    void checkAuthorIsGone(String report) throws Exception {
        try (var files = Files.list(data)) {
            assertTrue(files.filter(Files::isRegularFile).anyMatch(f -> {
                try {
                    return Files.readString(f).contains(report);
                } catch (java.io.IOException e) {
                    throw new AssertionError(e);
                }
            }), "the open report");
        }
    }

    @Test
    void theExportHoldsEverythingOwnAndNothingPrivateOfOthers() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        RawClient sarah = login(SARAH);
        login(MOD);
        rank(MOD, "team");
        befriend(max, MAX, toby, TOBY);
        String group = group(max, "Bauteam");
        max.ok("{\"op\":\"group.add\",\"id\":\"" + group + "\",\"uuid\":\"" + TOBY.uuid + "\"}");
        send(max, DM, "Hallo Toby");
        send(toby, DM, "Geheimes von Toby");
        send(max, Conv.group(group), "Hallo Gruppe");
        max.ok("{\"op\":\"conv.mute\",\"conv\":\"" + DM + "\",\"muted\":true}");
        max.ok("{\"op\":\"settings.set\",\"presenceMode\":\"busy\"}");
        max.ok("{\"op\":\"block\",\"uuid\":\"" + MOD.uuid + "\"}");
        sarah.ok("{\"op\":\"block\",\"uuid\":\"" + MAX.uuid + "\"}"); // must not be told
        api.sanction(MOD.uuid, MAX.uuid, "warning", "Bitte freundlicher", 0);

        JsonObject o = api.export(MAX.uuid);
        JsonObject account = Js.obj(o, "account");
        assertEquals(MAX.name, Js.str(account, "name", ""));
        assertEquals(List.of(MAX.name), Js.list(account, "names", n -> Js.str(n, "name", "")));
        assertEquals("busy", Js.str(Js.obj(o, "settings"), "presenceMode", ""));
        assertEquals(List.of(TOBY.uuid), Js.list(o, "friends", f -> Js.str(f, "uuid", "")));
        assertEquals(List.of(MOD.uuid), Js.list(o, "blocked", f -> Js.str(f, "uuid", "")));
        JsonObject g = Js.list(o, "groups", x -> x).get(0);
        assertEquals("Bauteam", Js.str(g, "name", ""));
        assertTrue(Js.bool(g, "owner", false));
        assertEquals(List.of("Hallo Toby", "Hallo Gruppe"), Js.list(o, "messages", m -> Js.str(m, "text", "")));
        JsonObject dm = Js.list(o, "conversations", c -> c).stream().filter(c -> DM.equals(Js.str(c, "id", ""))).findFirst().orElseThrow();
        assertTrue(Js.bool(dm, "muted", false));
        assertTrue(Js.num(dm, "read", 0) > 0);
        assertEquals(TOBY.name, Js.str(Js.obj(dm, "with"), "name", ""));
        assertEquals("Bitte freundlicher", Js.str(Js.list(o, "sanctions", s -> s).get(0), "reason", ""));
        List<String> log = Js.list(o, "log", a -> Js.str(a, "action", ""));
        assertTrue(log.containsAll(List.of("login", "block")), log.toString());

        String all = o.toString();
        assertFalse(all.contains("Geheimes von Toby"));
        assertFalse(all.contains(SARAH.uuid) || all.contains(SARAH.name), "nobody hears of being blocked");
        assertNull(api.export("9".repeat(32)));
        assertNull(api.me("9".repeat(32)));
    }

    @Test
    void aDeletionCanBeTakenBack() throws Exception {
        start();
        RawClient max = login(MAX);
        assertFalse(api.cancelDeletion(MAX.uuid));
        long due = api.requestDeletion(MAX.uuid);
        assertTrue(due > System.currentTimeMillis() + GRACE - 60_000);
        assertEquals(due, api.requestDeletion(MAX.uuid), "a second one changes nothing");
        awaitLast(max, "account", o -> Js.num(Js.obj(o, "deletion"), "due", 0) == due);
        restart();
        assertEquals(due, Js.num(Js.obj(login(MAX).await("account"), "deletion"), "due", 0), "signing in does not cancel it");
        assertEquals(due, Js.num(Js.obj(api.me(MAX.uuid), "deletion"), "due", 0));
        assertTrue(api.cancelDeletion(MAX.uuid));
        assertTrue(api.me(MAX.uuid).get("deletion").isJsonNull());
        restart();
        assertTrue(login(MAX).await("account").get("deletion").isJsonNull());
        refused("player.unknown", () -> api.requestDeletion("9".repeat(32)));
    }

    /** Toby owns a group with Max (member) and Sarah (may manage), and one alone. */
    private String[] prepare() throws Exception {
        start();
        RawClient max = login(MAX);
        RawClient toby = login(TOBY);
        RawClient sarah = login(SARAH);
        befriend(max, MAX, toby, TOBY);
        befriend(sarah, SARAH, toby, TOBY);
        String shared = group(toby, "Zusammen");
        String alone = group(toby, "Allein");
        toby.ok("{\"op\":\"group.add\",\"id\":\"" + shared + "\",\"uuid\":\"" + MAX.uuid + "\"}");
        toby.ok("{\"op\":\"group.add\",\"id\":\"" + shared + "\",\"uuid\":\"" + SARAH.uuid + "\"}");
        toby.ok("{\"op\":\"group.role.save\",\"id\":\"" + shared + "\",\"role\":{\"name\":\"Leitung\",\"manage\":true}}");
        String role = Js.str(last(toby, "ok"), "id", "");
        toby.ok("{\"op\":\"group.member.role\",\"id\":\"" + shared + "\",\"uuid\":\"" + SARAH.uuid + "\",\"roleId\":\"" + role + "\"}");
        send(toby, DM, "privat");
        send(toby, Conv.group(shared), "von Toby");
        send(max, Conv.group(shared), "von Max");
        return new String[]{shared, alone};
    }

    private void checkDeleted(String shared) throws Exception {
        SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "the deletion");
        RawClient max = login(MAX);
        JsonObject welcome = max.await("welcome");
        assertEquals(List.of(), Js.list(welcome, "friends", f -> f));
        List<JsonObject> groups = Js.list(welcome, "groups", g -> g);
        assertEquals(List.of(shared), groups.stream().map(g -> Js.str(g, "id", "")).toList());
        assertEquals(SARAH.uuid, Js.str(groups.get(0), "owner", ""), "who managed the group owns it");
        assertFalse(groups.get(0).toString().contains(TOBY.uuid));
        assertFalse(Js.list(welcome, "conversations", c -> c).toString().contains(TOBY.uuid));
        max.ok("{\"op\":\"msg.history\",\"conv\":\"" + Conv.group(shared) + "\"}");
        assertEquals(List.of("von Max"), Js.list(max.await("history"), "messages", m -> Js.str(m, "text", "")));
    }

    @Test
    void aDueDeletionTakesEverythingAndKeepsTheGroup() throws Exception {
        String shared = prepare()[0];
        RawClient toby = login(TOBY);
        RawClient max = login(MAX);
        DeletionService.graceMs = 500;
        api.requestDeletion(TOBY.uuid);
        JsonObject end = toby.await("rejected");
        assertEquals("account.deleted", Js.str(end, "code", ""));
        assertFalse(Js.bool(end, "retry", true), "the client must not make the account again by itself");
        // for a friend it looks like the end of the friendship
        awaitLast(max, "friends", o -> Js.list(o, "friends", f -> f).isEmpty());
        checkDeleted(shared);
        SocialServerTest.await(() -> {
            try {
                return store.accounts().deletions().isEmpty();
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the job");
        restart();
        checkDeleted(shared);
        stop();
        checkNothingIsLeft(TOBY.uuid);

        start();
        JsonObject again = login(TOBY).await("welcome"); // like somebody new
        for (String part : List.of("friends", "requests", "groups", "conversations", "blocked")) {
            assertEquals(0, again.getAsJsonArray(part).size(), part);
        }
    }

    @Test
    void aDeletionIsRepeatedAfterACrashInTheMiddle() throws Exception {
        String shared = prepare()[0];
        RawClient toby = login(TOBY);
        actOnReleases(TOBY);
        DeletionService.graceMs = 4_000; // enough to break the store before
        api.requestDeletion(TOBY.uuid);
        store.broken = true;
        toby.await("rejected");
        SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "gone from the memory");
        Thread.sleep(1_500); // several tries without a store
        JsonObject r = Js.object(RawClient.rejected(server.port(), TOBY));
        assertEquals("account.deleting", Js.str(r, "code", ""), "nothing new gets between");
        assertTrue(Js.bool(r, "retry", false));
        refused("account.deleting", () -> api.cancelDeletion(TOBY.uuid));
        crash();
        checkDeleted(shared);
        restart();
        checkDeleted(shared);
        stop();
        checkNothingIsLeft(TOBY.uuid);
    }

    @Test
    void aDeletionWaitsForTheStoreAndThenEnds() throws Exception {
        String shared = prepare()[0];
        DeletionService.graceMs = 4_000;
        api.requestDeletion(TOBY.uuid);
        store.broken = true;
        SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "gone from the memory");
        store.broken = false;
        checkDeleted(shared);
        SocialServerTest.await(() -> {
            try {
                RawClient c = RawClient.open(server.port(), TOBY);
                c.send("{\"op\":\"login\"}");
                SocialServerTest.await(() -> !all(c, "welcome").isEmpty() || !all(c, "rejected").isEmpty(), "answer");
                boolean in = !all(c, "welcome").isEmpty();
                c.close();
                return in;
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        }, "a new login");
    }

    @Test
    void aBanOutlivesTheAccount() throws Exception {
        start();
        login(MOD);
        rank(MOD, "team");
        login(TOBY);
        long ban = Js.num(api.sanction(MOD.uuid, TOBY.uuid, "ban", "x", 0), "id", 0);
        api.sanction(MOD.uuid, TOBY.uuid, "warning", "y", 0);
        DeletionService.graceMs = 100;
        api.requestDeletion(TOBY.uuid);
        SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "the deletion");
        SocialServerTest.await(() -> rejectedNow().equals("account.banned"), "the ban");
        restart();
        assertEquals("account.banned", rejected(TOBY));
        assertEquals(List.of(ban), Js.list(api.sanctions(TOBY.uuid), "sanctions", s -> Js.num(s, "id", 0)), "what is over goes");
        assertTrue(api.lift(MOD.uuid, ban));
        assertNotNull(login(TOBY));
    }

    private String rejectedNow() {
        try {
            return rejected(TOBY);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** The account is gone from the state, but the crash came before the messages and the job. */
    @Test
    void aHalfFinishedDeletionInFilesIsFinished() throws Exception {
        if (getClass() != AccountTest.class) {
            return; // a database does it in one transaction
        }
        try (FileStore s = new FileStore(data)) {
            State state = new State();
            state.users.put(MAX.uuid, new State.User(MAX.uuid, MAX.name));
            State.GroupRec g = new State.GroupRec("gruppe");
            g.name = "Rest";
            g.icon = "flag";
            g.owner = MAX.uuid;
            g.roles.put(Role.MEMBER, new Role(Role.MEMBER, "Mitglied", "circle", 0, false));
            g.members.put(MAX.uuid, new State.MemberRec(Role.MEMBER, 1));
            state.groups.put(g.id, g);
            state.nextMessageId = 10;
            s.append(new ChatMessage(1, "g:gruppe", TOBY.uuid, "Rest", 5), null);
            s.append(new ChatMessage(2, DM, TOBY.uuid, "Rest", 5), null);
            s.save(state);
            s.addDeletion(TOBY.uuid, new Persistence.Deletion(1, 2));
        }
        start();
        SocialServerTest.await(() -> !Files.exists(data.resolve("messages").resolve(DM.replace(':', '_') + ".jsonl")), "the end");
        SocialServerTest.await(() -> {
            try {
                return store.accounts().deletions().isEmpty();
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        }, "the end of the job");
        stop();
        checkNothingIsLeft(TOBY.uuid);
    }
}
