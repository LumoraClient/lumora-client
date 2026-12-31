package dev.lumora.core.social;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.e2ee.DeviceKeys;
import dev.lumora.social.e2ee.DeviceStore;
import dev.lumora.social.e2ee.IdentityData;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/** The library with one encrypted chat, without encryption: what is written stands in the history at once. */
final class ChatStore implements DeviceStore {
    private static final int PAGE = 50;
    private final String partner;
    private final List<JsonObject> lines = new ArrayList<>();
    /** The commands of the player, in their order. */
    final List<JsonObject> written = new CopyOnWriteArrayList<>();
    volatile String problem;
    /** Then the chat is a group of these, the first one is the owner. */
    private final List<String> members;

    ChatStore(String partner) {
        this(partner, List.of());
    }

    ChatStore(String chat, List<String> members) {
        this.partner = chat;
        this.members = members;
    }

    static String id(int n) {
        return String.format("%032x", n);
    }

    synchronized ChatStore line(boolean mine, String text) {
        return add(mine ? SocialFixture.ME.uuid : partner, "text", text, new JsonObject());
    }

    synchronized ChatStore add(String sender, String kind, String text, JsonObject more) {
        int n = lines.size() + 1;
        lines.add(Js.obj().put("n", n).put("id", id(n)).put("uuid", partner).put("group", !members.isEmpty()).put("sender", sender)
                .put("mine", sender.equals(SocialFixture.ME.uuid)).put("at", 1_700_000_000_000L + n * 60_000L)
                .put("kind", kind).put("state", "sent").put("read", true).put("provable", true).put("text", text).putAll(more).json());
        return this;
    }

    private JsonObject roster() {
        JsonArray players = new JsonArray();
        members.forEach(m -> players.add(Js.obj().put("uuid", m).put("role", players.size() == 0 ? 0 : 3).put("joined", true)
                .put("under", players.size() > 0).json()));
        JsonArray roles = new JsonArray();
        for (int i = 0; i < 4; i++) {
            roles.add(Js.obj().put("id", i).put("rights", i < 2 ? 127 : i == 2 ? 99 : 0).put("name", "").put("icon", "star").put("under", i > 0).json());
        }
        return Js.obj().put("uuid", partner).put("name", "Squad").put("description", "Fridays").put("icon", "flag").put("owner", members.get(0))
                .put("rights", 127).put("roles", roles).put("players", players).json();
    }

    /** Waits until everything asked so far is done. */
    static void settle(SocialFixture f) throws Exception {
        f.client.chats().search(null, "-", 0).get(10, TimeUnit.SECONDS);
        // what a command changed is told on the thread of the client
        for (int i = 0; i < 3; i++) {
            Thread.sleep(10);
            f.social.tick();
        }
    }

    static SocialFixture fixture(java.nio.file.Path dir, ChatStore store) throws InterruptedException {
        SocialFixture f = new SocialFixture(dir, new DeviceKeys(() -> store));
        f.offerKeys();
        return f;
    }

    @Override
    public synchronized JsonObject chat(JsonObject c) {
        String what = Js.str(c, "do", "");
        switch (what) {
            case "chats" -> {
                JsonArray a = new JsonArray();
                if (!lines.isEmpty()) {
                    Js.Obj o = Js.obj().put("uuid", partner).put("last", lines.get(lines.size() - 1)).put("unread", 0).put("held", 0);
                    if (!members.isEmpty()) {
                        o.put("group", true).put("name", "Squad").put("icon", "flag").put("members", members.size()).put("rights", 127);
                    }
                    a.add((problem == null ? o : o.put("problem", problem)).json());
                }
                return Js.obj().put("result", a).json();
            }
            case "group" -> {
                return Js.obj().put("result", roster()).json();
            }
            case "history" -> {
                long before = Js.num(c, "before", 0);
                int end = before == 0 ? lines.size() : (int) before - 1;
                return Js.obj().put("result", Js.array(lines.subList(Math.max(0, end - PAGE), end), x -> x)).json();
            }
            case "search" -> {
                String text = Js.str(c, "text", "");
                List<JsonObject> found = new ArrayList<>(lines.stream().filter(l -> Js.str(l, "text", "").contains(text)).toList());
                java.util.Collections.reverse(found);
                return Js.obj().put("result", Js.array(found, x -> x)).json();
            }
            case "evidence" -> {
                return Js.obj().put("result", Js.array(Js.strings(c, "ids"), i -> Js.obj().put("content", i).put("at", 1).put("stamp", "s").json())).json();
            }
            case "pins" -> {
                return Js.obj().put("result", new JsonArray()).json();
            }
            default -> {
                Js.Obj out = Js.obj();
                if (List.of("write", "retry", "forget").contains(what)) {
                    written.add(c);
                    if (Js.str(c, "kind", "").equals("text")) {
                        line(true, Js.str(c, "text", ""));
                    }
                    out.put("chats", Js.array(List.of(partner), Js::prim));
                }
                return Js.obj().put("out", out.json()).json();
            }
        }
    }

    // ------------------------------------------------------------------ the keys, which do nothing here

    @Override
    public String account() {
        return SocialFixture.ME.uuid;
    }

    @Override
    public String device() {
        return "d".repeat(32);
    }

    @Override
    public byte[] signHello(byte[] challenge) {
        return new byte[64];
    }

    @Override
    public List<byte[]> packages(int n) {
        return List.of();
    }

    @Override
    public byte[] lastResort() {
        return new byte[1];
    }

    @Override
    public int packageCount() {
        return 0;
    }

    @Override
    public Check check(String uuid, IdentityData d) {
        return Check.SAME;
    }

    @Override
    public void accept(String uuid) {
    }

    @Override
    public void keep(String uuid) {
    }

    @Override
    public void verified(String uuid, boolean verified) {
    }

    @Override
    public Known known(String uuid) {
        return null;
    }

    @Override
    public String safetyNumber(String uuid) {
        return "";
    }

    @Override
    public void close() {
    }
}
