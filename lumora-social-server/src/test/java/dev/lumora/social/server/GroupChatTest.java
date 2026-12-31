package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.model.Profile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Encrypted groups as the server sees them: what is in the entries are only bytes here. The members do what the library would
 * do; {@link E2eeTalkTest} has the real one.
 */
@Timeout(240)
class GroupChatTest extends DeviceFixture {
    private static final long INVITE = CircleService.inviteMs;
    private static final long LINK = CircleService.linkMs;
    private static final int SOONEST = 5;

    final String chat = E2ee.hex(E2ee.random(16));
    private byte[] mls = E2ee.random(32);
    /** The devices in the group as its members know it. */
    private final Set<String> tree = new TreeSet<>();
    private int handshake = 40;

    Member max;
    Member toby;
    Member sarah;

    /** The game of a player. */
    final class Member {
        final Profile player;
        final TestPc pc;
        final String id;
        TestPlayer on;
        final List<JsonObject> entries = new ArrayList<>();
        private int pushed;

        Member(Profile player) throws IOException {
            this.player = player;
            pc = computer(player, "PC");
            id = pc.device(E2ee.GAME);
            back();
            pc.packages(on, E2ee.GAME, 5, true);
        }

        /** A fresh connection with everything that waited. */
        Member back() throws IOException {
            if (on != null) {
                on.close();
            }
            on = pc.hello(GroupChatTest.this.connect(player), E2ee.GAME);
            pushed = 0;
            JsonObject page;
            do {
                page = on.ok("{'op':'mls.sync'}");
                List<JsonObject> some = Js.list(page, "entries", x -> x);
                add(some);
                if (!some.isEmpty()) {
                    on.ok("{'op':'mls.ack','n':" + Js.num(some.get(some.size() - 1), "n", 0) + "}");
                }
            } while (Js.bool(page, "more", true));
            return this;
        }

        /** What was not confirmed comes again on the next connection. */
        private void add(List<JsonObject> some) {
            for (JsonObject e : some) {
                if (entries.stream().noneMatch(old -> Js.num(old, "n", 0) == Js.num(e, "n", 0))) {
                    entries.add(e);
                }
            }
        }

        List<JsonObject> read() throws IOException {
            on.wire.sync();
            List<JsonObject> all = on.all("mls.entry");
            add(all.subList(pushed, all.size()));
            pushed = all.size();
            return entries;
        }

        /** The messages of others, in the order of the server. */
        List<String> texts() throws IOException {
            return read().stream().filter(e -> "message".equals(Js.str(e, "kind", "")) && e.has("data")).map(ChatTest::text).toList();
        }

        Js.Obj request(String op) {
            return Js.op(op).put("chat", chat).put("id", E2ee.b64(E2ee.random(16)));
        }

        JsonObject state() throws IOException {
            return on.ok("{'op':'mls.state','chat':'" + chat + "'}");
        }

        /** Makes the group with only this device in it. */
        String create(byte[] group, byte[] replaces, String owner) throws IOException {
            Js.Obj o = request("mls.create").put("group", E2ee.b64(group)).put("members", names(Set.of(id))).put("owner", owner)
                    .put("replaces", replaces == null ? JsonNull.INSTANCE : Js.prim(E2ee.b64(replaces)));
            String code = TestPc.code(on, o.json());
            if (code.equals("ok")) {
                mls = group;
                tree.clear();
                tree.add(id);
            }
            return code;
        }

        String send(String text) throws IOException {
            return send(Js.num(state(), "epoch", 0), text);
        }

        String send(long epoch, String text) throws IOException {
            return TestPc.code(on, request("mls.send").put("group", E2ee.b64(mls)).put("epoch", epoch)
                    .put("data", E2ee.b64(ChatTest.bytes(text))).put("proof", E2ee.b64(E2ee.random(32))).json());
        }

        String commit(String act, String owner, Collection<String> add, Collection<String> remove) throws IOException {
            Js.Obj o = request("mls.commit").put("group", E2ee.b64(mls)).put("epoch", Js.num(state(), "epoch", 0)).put("owner", owner)
                    .put("commit", E2ee.b64(E2ee.random(handshake))).put("add", names(add)).put("remove", names(remove))
                    .put("act", act == null ? null : TestPlayer.json(act));
            String code = TestPc.code(on, (add.isEmpty() ? o : o.put("welcome", E2ee.b64(E2ee.random(2 * handshake)))).json());
            if (code.equals("ok")) {
                tree.removeAll(remove);
                tree.addAll(add);
            }
            return code;
        }

        /** Changes something in the group; "ok" or why not. */
        String change(String act) throws IOException {
            return commit(act, null, Set.of(), Set.of());
        }

        /** Brings the group to what the server says. */
        void tidy() throws IOException {
            tidy(null);
        }

        void tidy(String owner) throws IOException {
            JsonObject s = state();
            Set<String> gone = new TreeSet<>(tree);
            gone.removeAll(named(s, "members"));
            assertEquals("ok", commit(null, owner, named(s, "missing"), gone));
        }

        String role(Member who, int role) throws IOException {
            return change("{'role':{'uuid':'" + who.player.uuid + "','role':" + role + "}}");
        }

        String invite(Profile who) throws IOException {
            return change("{'invite':'" + who.uuid + "'}");
        }

        String group(String op) throws IOException {
            return on.code("{'op':'" + op + "','id':'" + chat + "'}");
        }

        String group(String op, Member who) throws IOException {
            return on.code("{'op':'" + op + "','id':'" + chat + "','uuid':'" + who.player.uuid + "'}");
        }
    }

    private static JsonArray names(Collection<String> devices) {
        return Js.array(List.copyOf(devices), Js::prim);
    }

    private static Set<String> named(JsonObject o, String field) {
        Set<String> all = new TreeSet<>();
        o.getAsJsonArray(field).forEach(e -> all.add(e.getAsString()));
        return all;
    }

    private static Set<String> players(JsonObject state) {
        return new TreeSet<>(Js.list(state, "players", p -> Js.str(p, "uuid", "")));
    }

    private static Set<String> uuids(Member... members) {
        return new TreeSet<>(Arrays.stream(members).map(m -> m.player.uuid).toList());
    }

    /** Three players with one device each, Max is a friend of both. */
    void players() throws Exception {
        start();
        friends(MAX, TOBY);
        friends(MAX, SARAH);
        max = new Member(MAX);
        toby = new Member(TOBY);
        sarah = new Member(SARAH);
    }

    private void bring(Member by, Member who) throws IOException {
        assertEquals("ok", by.invite(who.player));
        assertEquals("ok", who.group("group.accept"));
        by.tidy();
    }

    /** All three in one group. */
    void group() throws Exception {
        players();
        assertEquals("ok", max.create(mls, null, null));
        bring(max, toby);
        bring(max, sarah);
    }

    private void everybodyBack(Member... members) throws IOException {
        for (Member m : members) {
            m.back();
        }
    }

    @AfterEach
    void standardGroups() {
        CircleService.inviteMs = INVITE;
        CircleService.linkMs = LINK;
    }

    // ------------------------------------------------------------------ who gets what

    @Test
    void whoIsNewGetsNothingOldAndWhoIsGoneNothingNew() throws Exception {
        players();
        assertEquals("ok", max.create(mls, null, null));
        JsonObject made = max.on.await("group", o -> true);
        assertEquals(chat, Js.str(Js.obj(made, "group"), "id", ""));
        assertTrue(max.on.told.indexOf(made) < max.on.told.indexOf(max.on.await("mls.entry", o -> true)), "the group comes first");
        assertEquals("ok", max.send("allein"));
        assertEquals("group.not_found", toby.on.code("{'op':'mls.state','chat':'" + chat + "'}"));
        bring(max, toby);
        assertEquals("ok", max.send("eins"));
        assertEquals(List.of("eins"), toby.texts());
        assertEquals("welcome", Js.str(toby.entries.get(0), "kind", ""));
        assertEquals(chat, Js.str(toby.entries.get(0), "chat", ""));
        assertFalse(toby.entries.get(0).has("uuid"));
        bring(max, sarah);
        assertEquals("ok", toby.send("zwei"));
        assertEquals(List.of("zwei"), sarah.texts());
        assertEquals(uuids(max, toby, sarah), players(sarah.state()));

        toby.on.close(); // what he did not fetch yet he does not get any more
        assertEquals("ok", max.send("drei"));
        assertEquals("ok", max.group("group.kick", toby));
        assertEquals("chat.rekey", max.send("nicht bevor er heraus ist"));
        assertEquals("chat.rekey", sarah.send("nicht bevor er heraus ist"));
        crash();
        everybodyBack(max, toby, sarah);
        assertEquals("[]", toby.on.welcome.get("encryptedGroups").toString());
        assertEquals("chat.rekey", max.send("auch jetzt nicht"));
        sarah.tidy(); // anybody can do it
        assertEquals("ok", max.send("vier"));
        assertEquals(List.of("zwei", "drei", "vier"), sarah.texts());
        assertEquals("group.not_found", toby.on.code("{'op':'mls.state','chat':'" + chat + "'}"));
        assertEquals("group.not_found", toby.send(1, "darf ich?"));
        assertEquals(List.of("eins"), toby.texts());
        toby.back();
        assertEquals(List.of("eins"), toby.texts());
        assertEquals(Set.of(max.id, sarah.id), named(max.state(), "members"));
    }

    @Test
    void whoIsThrownOutIsTold() throws Exception {
        group();
        assertEquals("ok", max.group("group.kick", toby));
        assertEquals("kicked", Js.str(toby.on.await("group.removed", o -> chat.equals(Js.str(o, "id", ""))), "why", ""));
        assertEquals("ok", sarah.group("group.leave"));
        assertEquals("left", Js.str(sarah.on.await("group.removed", o -> true), "why", ""));
        max.on.await("group", o -> Js.list(Js.obj(o, "group"), "members", x -> x).size() == 1);
        max.tidy();
        assertEquals("ok", max.send("allein"));
        // and may come again
        bring(max, toby);
        assertEquals("ok", max.send("willkommen"));
        toby.read();
        assertEquals("willkommen", ChatTest.text(toby.entries.get(toby.entries.size() - 1)));
    }

    /** The members still have the device in the group, so the server must not forget it. */
    @Test
    void aDeletedAccountHasToGoFirst() throws Exception {
        group();
        long grace = DeletionService.graceMs;
        DeletionService.graceMs = 100;
        try {
            api.requestDeletion(TOBY.uuid);
            SocialServerTest.await(() -> api.me(TOBY.uuid) == null, "the deletion");
        } finally {
            DeletionService.graceMs = grace;
        }
        for (int i = 0; i < 2; i++) {
            assertEquals("chat.rekey", max.send("noch nicht"));
            restart();
            everybodyBack(max, sarah);
        }
        assertEquals(uuids(max, sarah), players(max.state()));
        max.tidy();
        assertEquals("ok", max.send("jetzt"));
    }

    @Test
    void aGroupNobodyHasAnyMoreIsMadeAnew() throws Exception {
        group();
        String lost = "{'op':'mls.lost','chat':'" + chat + "','group':'" + E2ee.b64(mls) + "'}";
        byte[] old = mls;
        max.on.ok(lost);
        assertEquals("chat.not_member", max.send("x"));
        assertEquals("chat.rekey", toby.send("x"));
        assertEquals("chat.stale_epoch", max.create(E2ee.random(32), old, null), "the others still have it");
        toby.on.ok(lost);
        sarah.on.ok(lost);
        assertEquals(Set.of(), named(toby.state(), "members"));
        assertEquals("chat.stale_epoch", toby.create(E2ee.random(32), null, null));
        assertEquals("ok", toby.create(E2ee.random(32), old, null));
        toby.tidy();
        assertEquals("ok", max.send("weiter"));
        assertEquals("weiter", toby.texts().get(toby.texts().size() - 1));
    }

    // ------------------------------------------------------------------ rights

    @Test
    void everybodyOnlyDoesWhatTheRoleAllows() throws Exception {
        group();
        assertEquals("group.forbidden", toby.invite(MOD));
        assertEquals("group.friends_only", max.invite(MOD));
        assertEquals("group.already_member", max.invite(TOBY));
        assertEquals("group.forbidden", toby.change("{'info':true}"));
        assertEquals("ok", max.change("{'info':true}"));
        assertEquals("group.forbidden", toby.group("group.kick", sarah));
        assertEquals("group.not_possible", max.group("group.kick", max));
        assertEquals("group.forbidden", toby.role(sarah, Circle.MODERATOR));
        assertEquals("group.role_missing", max.role(toby, 9));
        assertEquals("group.role_missing", max.role(toby, Circle.OWNER));
        assertEquals("group.owner_delete", toby.group("group.delete"));

        // equals cannot do anything to each other, and nobody to the owner
        assertEquals("ok", max.role(toby, Circle.ADMIN));
        assertEquals("ok", max.role(sarah, Circle.ADMIN));
        assertEquals("group.forbidden", toby.group("group.kick", sarah));
        assertEquals("group.forbidden", toby.group("group.kick", max));
        assertEquals("group.forbidden", toby.role(sarah, Circle.MEMBER));
        assertEquals("group.forbidden", toby.role(max, Circle.MEMBER));
        assertEquals("ok", max.role(sarah, Circle.MODERATOR));
        assertEquals("group.forbidden", toby.role(sarah, Circle.ADMIN), "not more than they have themselves");

        String roles = "{'roles':[[0,127],[1,127],[2,99],[3,0]%s]}";
        assertEquals("group.forbidden", sarah.change(roles.formatted(",[4,1]")));
        assertEquals("group.forbidden", toby.change(roles.formatted(",[4,127]")));
        assertEquals("ok", toby.change(roles.formatted(",[4,1]")));
        assertEquals("ok", toby.role(sarah, 4));
        for (String wrong : List.of("{'roles':[[0,99],[1,127],[2,99],[3,0]]}", "{'roles':[[0,127],[1,127],[2,99]]}", "{'roles':'x'}",
                roles.formatted(",[3,1]"), roles.formatted(",[4,128]"), roles.formatted(",[4]"), "{'nonsense':1}", "{}",
                "{'info':true,'invite':'" + MOD.uuid + "'}")) {
            assertEquals("chat.invalid", max.change(wrong), wrong);
        }
        assertEquals("ok", max.change(roles.formatted("")));
        JsonObject g = Js.obj(sarah.on.await("group", o -> Js.obj(o, "group").getAsJsonArray("roles").size() == 4), "group");
        assertEquals(Circle.MEMBER, role(g, SARAH), "the role is gone");

        assertEquals("group.forbidden", toby.change("{'owner':'" + TOBY.uuid + "'}"));
        assertEquals("ok", max.change("{'owner':'" + TOBY.uuid + "'}"));
        restart();
        everybodyBack(max, toby, sarah);
        g = max.on.welcome.getAsJsonArray("encryptedGroups").get(0).getAsJsonObject();
        assertEquals(TOBY.uuid, Js.str(g, "owner", ""));
        assertEquals(Circle.ADMIN, role(g, MAX));
        assertEquals(Circle.OWNER, role(g, TOBY));
        assertEquals("group.owner_delete", max.group("group.delete"));
        assertEquals("ok", toby.group("group.delete"));
        assertEquals("deleted", Js.str(max.on.await("group.removed", o -> true), "why", ""));
        assertEquals("group.not_found", toby.group("group.leave"));
        restart();
        assertEquals("{}", store.chats().circles().toString());
        assertEquals("{}", store.chats().groups().toString());
    }

    private static int role(JsonObject group, Profile p) {
        return Js.list(group, "members", m -> p.uuid.equals(Js.str(Js.obj(m, "profile"), "uuid", "")) ? (int) Js.num(m, "role", -1) : -1)
                .stream().filter(r -> r >= 0).findFirst().orElse(-1);
    }

    /** Who follows the members know. The server only takes one with the most rights. */
    @Test
    void theGroupGoesOnWithoutItsOwner() throws Exception {
        group();
        assertEquals("ok", max.role(toby, Circle.MODERATOR));
        assertEquals("chat.stale_epoch", toby.commit(null, TOBY.uuid, Set.of(), Set.of()), "there is one");
        assertEquals("ok", max.group("group.leave"));
        sarah.on.await("group", o -> Js.obj(o, "group").get("owner").isJsonNull());
        assertFalse(sarah.state().has("owner"));
        assertEquals("chat.stale_epoch", sarah.commit(null, SARAH.uuid, Set.of(), Set.of(max.id)));
        assertEquals("chat.stale_epoch", sarah.commit(null, MAX.uuid, Set.of(), Set.of(max.id)));
        sarah.tidy(TOBY.uuid);
        assertEquals(TOBY.uuid, Js.str(sarah.state(), "owner", ""));
        assertEquals("ok", toby.role(sarah, Circle.ADMIN));
        assertEquals("ok", toby.group("group.leave"));
        assertEquals("ok", sarah.group("group.leave"));
        assertEquals("group.not_found", sarah.group("group.leave"));
        restart();
        assertEquals("{}", store.chats().circles().toString());
    }

    // ------------------------------------------------------------------ invitations and links

    @Test
    void invitationsEnd() throws Exception {
        players();
        assertEquals("ok", max.create(mls, null, null));
        assertEquals("group.invite_gone", toby.group("group.accept"));
        CircleService.inviteMs = 1;
        assertEquals("ok", max.invite(TOBY));
        Thread.sleep(SOONEST);
        assertEquals("group.invite_gone", toby.group("group.accept"), "too late");
        CircleService.inviteMs = INVITE;

        assertEquals("ok", max.invite(TOBY));
        restart();
        everybodyBack(max, toby);
        JsonObject invite = toby.on.welcome.getAsJsonArray("groupInvites").get(0).getAsJsonObject();
        assertEquals(chat, Js.str(invite, "id", ""));
        assertEquals(MAX.uuid, Js.str(Js.obj(invite, "from"), "uuid", ""));
        assertEquals(Set.of(TOBY.uuid), named(max.state(), "invited"));
        assertEquals("ok", toby.group("group.decline"));
        assertEquals("group.invite_gone", toby.group("group.accept"));
        assertEquals(Set.of(), named(max.state(), "invited"));

        assertEquals("ok", max.invite(TOBY));
        toby.on.await("group.invite", o -> chat.equals(Js.str(Js.obj(o, "invite"), "id", "")));
        int before = toby.on.all("group.invite.gone").size();
        assertEquals("group.not_found", toby.group("group.uninvite", toby));
        assertEquals("ok", max.group("group.uninvite", toby));
        toby.on.wire.sync();
        assertEquals(before + 1, toby.on.all("group.invite.gone").size());
        assertEquals("group.invite_gone", toby.group("group.accept"));

        toby.on.ok("{'op':'privacy.set','key':'groups','level':'nobody'}");
        assertEquals("group.not_accepting", max.invite(TOBY));
    }

    @Test
    void linksWorkWithoutFriendshipUntilTheyEnd() throws Exception {
        players();
        Member mod = new Member(MOD);
        assertEquals("ok", max.create(mls, null, null));
        bring(max, toby);
        byte[] code = E2ee.random(32);
        String id = id(code);
        assertEquals("group.forbidden", toby.change(link(id, 1)));
        assertEquals("ok", max.change(link(id, 1)));
        assertEquals("chat.invalid", max.change(link(id, 1)), "there is one");
        String open = "{'op':'group.link.open','lookup':'" + E2ee.b64(code) + "'}";
        JsonObject seen = mod.on.ok(open);
        assertEquals(chat, Js.str(seen, "id", ""));
        assertEquals("Vorschau", new String(E2ee.b64(Js.str(seen, "data", "")), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(2, Js.num(seen, "members", 0));
        assertEquals("group.link_gone", mod.on.code("{'op':'group.link.open','lookup':'" + E2ee.b64(E2ee.random(32)) + "'}"));
        byte[] proof = E2ee.random(64);
        String join = "{'op':'group.link.join','lookup':'" + E2ee.b64(code) + "','sig':'%s'}";
        assertEquals("chat.invalid", mod.on.code(join.formatted(E2ee.b64(E2ee.random(63)))));
        assertEquals("ok", mod.on.code(join.formatted(E2ee.b64(proof))));
        assertEquals("ok", mod.on.code(join.formatted(E2ee.b64(proof))).replace("group.link_gone", "ok"), "a second time does no harm");
        assertEquals("group.link_gone", sarah.on.code(open), "one use was allowed");
        restart();
        everybodyBack(max, toby, sarah, mod);

        // whoever lets the player in gets the proof, and with it the link counts until then
        JsonObject state = toby.state();
        JsonObject one = Js.list(state, "joins", x -> x).get(0);
        assertEquals(MOD.uuid, Js.str(one, "uuid", ""));
        assertEquals(E2ee.b64(proof), Js.str(one, "sig", ""));
        assertEquals(Set.of(id), named(state, "links"));
        toby.tidy();
        assertEquals("[]", max.state().get("joins").toString());
        assertEquals(Set.of(), named(max.state(), "links"));
        assertEquals("ok", mod.send("da bin ich"));
        assertEquals("da bin ich", max.texts().get(max.texts().size() - 1));

        code = E2ee.random(32);
        assertEquals("ok", max.change(link(id(code), 0)));
        open = "{'op':'group.link.open','lookup':'" + E2ee.b64(code) + "'}";
        sarah.on.ok(open);
        assertEquals("ok", max.change("{'unlink':'" + id(code) + "'}"));
        assertEquals("group.link_gone", sarah.on.code(open));
        CircleService.linkMs = 1;
        code = E2ee.random(32);
        String late = max.change(link(id(code), 0));
        assertTrue(late.equals("ok") || late.equals("chat.invalid"), late); // over before it was made
        Thread.sleep(SOONEST);
        assertEquals("group.link_gone", sarah.on.code("{'op':'group.link.open','lookup':'" + E2ee.b64(code) + "'}"));
        CircleService.linkMs = LINK;
        for (int i = 0; i < 10; i++) {
            assertEquals("ok", max.change(link(E2ee.hex(E2ee.random(16)), 0)));
        }
        assertEquals("group.too_many_links", max.change(link(E2ee.hex(E2ee.random(16)), 0)));
    }

    @Test
    void whoIsThrownOutDoesNotComeBackWithAnOldLink() throws Exception {
        group();
        byte[] code = E2ee.random(32);
        assertEquals("ok", max.change(link(id(code), 0)));
        String join = "{'op':'group.link.join','lookup':'" + E2ee.b64(code) + "','sig':'" + E2ee.b64(E2ee.random(64)) + "'}";
        assertEquals("ok", max.group("group.kick", toby));
        assertEquals("group.link_gone", toby.on.code(join));
        assertEquals(Set.of(), named(max.state(), "links"));
        max.tidy();
        // somebody who leaves takes nothing away from the others
        code = E2ee.random(32);
        assertEquals("ok", max.change(link(id(code), 0)));
        assertEquals("ok", sarah.group("group.leave"));
        assertEquals("ok", toby.on.code("{'op':'group.link.open','lookup':'" + E2ee.b64(code) + "'}"));
    }

    private static String id(byte[] code) {
        return E2ee.hex(Arrays.copyOf(KeyFormat.sha256(code), 16));
    }

    private static String link(String id, int uses) {
        return "{'link':{'id':'" + id + "','data':'" + E2ee.b64(ChatTest.bytes("Vorschau")) + "','uses':" + uses + ",'until':"
                + (System.currentTimeMillis() + 3_600_000) + "}}";
    }

    // ------------------------------------------------------------------ what is told

    @Test
    void oneDeviceIsAskedToTidyUpButNotOfAnInvisiblePlayer() throws Exception {
        players();
        assertEquals("ok", max.create(mls, null, null));
        bring(max, toby);
        assertEquals("ok", max.invite(SARAH));
        max.on.ok("{'op':'settings.set','presenceMode':'invisible'}");
        max.on.wire.sync();
        int before = max.on.all("mls.tidy").size();
        assertEquals("ok", sarah.group("group.accept"));
        toby.on.await("mls.tidy", o -> chat.equals(Js.str(o, "chat", "")));
        toby.on.await("mls.changed", o -> chat.equals(Js.str(o, "chat", "")));
        max.on.wire.sync();
        assertEquals(before, max.on.all("mls.tidy").size());
        assertEquals(Set.of(max.id, toby.id), named(toby.state(), "members"));
        toby.tidy();
        assertEquals("ok", sarah.send("danke"));

        // nobody was there who could do it: the next one who comes is asked
        assertEquals("ok", max.group("group.kick", sarah));
        toby.on.close();
        toby.back();
        toby.on.await("mls.tidy", o -> true);

        // typing tells that somebody is there
        toby.tidy();
        max.on.ok("{'op':'typing','chat':'" + chat + "'}");
        toby.on.wire.sync();
        assertEquals(List.of(), toby.on.all("typing"));
        toby.on.ok("{'op':'typing','chat':'" + chat + "'}");
        assertEquals(TOBY.uuid, Js.str(max.on.await("typing", o -> chat.equals(Js.str(o, "chat", ""))), "uuid", ""));
    }

    @Test
    void olderClientsHearNothingOfIt() throws Exception {
        group();
        TestPlayer old = connect(MAX, List.of("e2ee.keys", "e2ee.chat"));
        assertFalse(old.welcome.toString().contains(chat), old.welcome.toString());
        String conv = Conv.group(chat);
        assertEquals("conv.not_found", old.code("{'op':'msg.send','conv':'" + conv + "','text':'offen','nonce':'n'}"));
        assertEquals("ok", max.change("{'info':true}"));
        assertEquals("ok", toby.send("x"));
        max.on.ok("{'op':'conv.mute','conv':'" + conv + "','muted':true}");
        assertEquals("ok", max.group("group.kick", sarah));
        old.wire.sync();
        assertFalse(old.told.toString().contains(chat), old.told.toString());
        restart();
        max.back();
        JsonObject info = Js.list(max.on.welcome, "conversations", x -> x).stream().filter(c -> conv.equals(Js.str(c, "conv", "")))
                .findFirst().orElseThrow();
        assertTrue(Js.bool(info, "muted", false));
        String export = api.export(TOBY.uuid).toString();
        assertTrue(export.contains("encryptedGroups") && export.contains(chat), export);
        assertFalse(export.contains(MAX.uuid + "\",\"role"), export);
    }

    @Test
    void keysOfTheOthersAreThereWithoutFriendship() throws Exception {
        group();
        toby.on.ok("{'op':'privacy.set','key':'messages','level':'nobody'}");
        String claim = "{'op':'keys.claim','chat':'" + chat + "','devices':['%s','%s']}";
        JsonArray packages = sarah.on.ok(claim.formatted(toby.id, max.id)).getAsJsonArray("packages");
        assertEquals(2, packages.size());
        assertFalse(TestPc.identityOf(sarah.on, TOBY.uuid) == null);
        assertEquals("ok", max.group("group.kick", toby));
        packages = sarah.on.ok(claim.formatted(toby.id, max.id)).getAsJsonArray("packages");
        assertEquals(1, packages.size(), "not in the group any more");
        assertEquals("group.not_found", toby.on.code(claim.formatted(sarah.id, max.id)));
    }

    // ------------------------------------------------------------------ as large as it gets

    private static <T> List<T> all(ExecutorService threads, List<Callable<T>> work) throws Exception {
        List<T> out = new ArrayList<>();
        for (Future<T> f : threads.invokeAll(work)) {
            out.add(f.get());
        }
        return out;
    }

    /** With entries as large as the ones of the library; crowd.rs has the same with real keys, but without a server. */
    @Test
    void aHundredPlayersWriteToEachOther() throws Exception {
        int count = CircleService.MEMBERS_MAX;
        int each = 3;
        start();
        try (ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Member> members = all(threads, IntStream.range(0, count).<Callable<Member>>mapToObj(i ->
                    () -> new Member(new Profile(String.format("%032x", 0xabc0000 + i), "Spieler" + i))).toList());
            Member first = members.get(0);
            assertEquals("ok", first.create(mls, null, null));
            byte[] code = E2ee.random(32);
            assertEquals("ok", first.change(link(id(code), 0)));
            long start = System.nanoTime();
            all(threads, members.subList(1, count).stream().<Callable<JsonObject>>map(m -> () -> m.on.ok("{'op':'group.link.join','lookup':'"
                    + E2ee.b64(code) + "','sig':'" + E2ee.b64(E2ee.random(64)) + "'}")).toList());
            long joined = System.nanoTime();
            Member late = new Member(MOD);
            assertEquals("group.full", late.on.code("{'op':'group.link.join','lookup':'" + E2ee.b64(code) + "','sig':'"
                    + E2ee.b64(E2ee.random(64)) + "'}"));
            handshake = 100_000;
            first.tidy();
            assertEquals(count, tree.size());
            long tidied = System.nanoTime();
            long epoch = Js.num(first.state(), "epoch", 0);
            Queue<Long> took = new ConcurrentLinkedQueue<>();
            all(threads, members.stream().<Callable<Void>>map(m -> () -> {
                for (int i = 0; i < each; i++) {
                    long t = System.nanoTime();
                    assertEquals("ok", m.send(epoch, m.player.name + " " + i));
                    took.add(System.nanoTime() - t);
                }
                return null;
            }).toList());
            long sent = System.nanoTime();
            for (Member m : members) {
                SocialServerTest.await(() -> m.on.all("mls.entry").stream().filter(e -> "message".equals(Js.str(e, "kind", ""))).count()
                        == (long) count * each, "all messages at " + m.player);
            }
            long read = System.nanoTime();
            List<Long> order = messages(first);
            assertEquals(order.stream().sorted().distinct().toList(), order);
            for (Member m : members) {
                assertEquals(order, messages(m), m.player.name);
                assertEquals((count - 1) * each, m.texts().size());
            }
            List<Long> slow = took.stream().sorted().toList();
            long p99 = slow.get(slow.size() * 99 / 100) / 1_000_000;
            System.out.printf("GroupChatTest: %d players came in %d ms, one commit let them in in %d ms, %d messages in %d ms (p50 %d ms, "
                    + "p99 %d ms), everybody had them %d ms later%n", count, (joined - start) / 1_000_000, (tidied - joined) / 1_000_000,
                    count * each, (sent - tidied) / 1_000_000, slow.get(slow.size() / 2) / 1_000_000, p99, (read - sent) / 1_000_000);
            assertTrue(p99 < 5_000, "p99 of all messages: " + p99 + " ms");

            // one is thrown out: for everybody else it goes on, with a new key
            Member gone = members.get(count - 1);
            int had = gone.texts().size();
            assertEquals("ok", first.group("group.kick", gone));
            assertEquals("chat.rekey", first.send("noch nicht"));
            first.tidy();
            assertEquals("ok", first.send("ohne den letzten"));
            assertEquals(had, gone.texts().size());
            for (Member m : members.subList(1, count - 1)) {
                assertEquals("ohne den letzten", m.texts().get(m.texts().size() - 1), m.player.name);
            }
        }
    }

    private static List<Long> messages(Member m) {
        return m.on.all("mls.entry").stream().filter(e -> "message".equals(Js.str(e, "kind", ""))).map(e -> Js.num(e, "n", 0)).toList();
    }
}
