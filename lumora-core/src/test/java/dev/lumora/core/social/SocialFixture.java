package dev.lumora.core.social;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.core.FakeGraphics;
import dev.lumora.core.FakePlatform;
import dev.lumora.core.LanguageFiles;
import dev.lumora.core.LumoraCore;
import dev.lumora.social.Js;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Folder;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMeta;
import dev.lumora.social.model.FriendMetas;
import dev.lumora.social.model.Presence;
import dev.lumora.social.model.Profile;

import java.lang.reflect.Method;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Lumora Social with a client that gets the messages of a server without a connection. */
public final class SocialFixture implements AutoCloseable {
    public static final Profile ME = new Profile("99999999999949999999999999999999", "Me");
    public static final Profile ALEX = new Profile("11111111111141118111111111111111", "Alex");
    public static final Profile TOBY = new Profile("22222222222242228222222222222222", "Toby");
    public static final Presence MENU = new Presence(Presence.State.MENU, "", "26.3");
    /** What a server of phase 2 knows. */
    static final List<String> CAPS = List.of("account", "privacy", "friend.meta", "status", "report");

    public final FakePlatform platform;
    public final LumoraCore core;
    public final SocialClient client;
    public final LumoraSocial social;

    public SocialFixture(Path dir) {
        platform = new FakePlatform(dir);
        platform.translations = LanguageFiles.translations("en_us");
        core = new LumoraCore(platform);
        client = new SocialClient(URI.create("ws://127.0.0.1:1/"), new SocialClient.Identity() {
            @Override
            public Profile profile() {
                return ME;
            }

            @Override
            public void join(String serverId) {
                throw new AssertionError("no login in this test");
            }
        }, "game", "26.3", MENU); // never started
        social = new LumoraSocial(core, platform, client, null, null, true);
    }

    @Override
    public void close() {
        social.stop();
        core.stopping();
    }

    /** A message of the server. */
    public void receive(Js.Obj message) {
        try {
            Method handle = SocialClient.class.getDeclaredMethod("handle", String.class);
            handle.setAccessible(true);
            handle.invoke(client, message.toString());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        social.tick();
    }

    static Js.Obj settings(String op, String presenceMode) {
        return Js.op(op).put("settings", Js.obj().put("requestPolicy", "everyone").put("presenceMode", presenceMode).json());
    }

    public static Js.Obj welcome(List<Friend> friends) {
        return settings("welcome", "online").put("self", ME.json()).put("caps", Js.array(CAPS, Js::prim)).put("friends",
                Js.array(friends, Friend::json));
    }

    public void metas(Map<String, FriendMeta> metas, Folder... folders) {
        receive(Js.op("friend.meta").putAll(FriendMetas.push(true, metas, List.of(folders))));
    }

    public static Friend friend(int i, boolean online) {
        return new Friend(new Profile(String.format("%012x41118%015x", i + 1, i + 1), "Friend" + i), online ? MENU : Presence.OFFLINE, 1);
    }

    /** These players are in the tab list of the server. */
    public void onServer(Profile... players) {
        List<WorldAccess.TabEntry> tab = new ArrayList<>();
        for (Profile p : players) {
            tab.add(new WorldAccess.TabEntry(SocialInfoImpl.uuid(p.uuid), p.name));
        }
        platform.worldAccess = world(tab);
        social.serverPlayers().clear();
        social.serverPlayers().refresh(platform.worldAccess);
    }

    public static WorldAccess world(List<WorldAccess.TabEntry> tab) {
        return new WorldAccess() {
            @Override public Optional<ViewPoint> viewPoint() { return Optional.empty(); }
            @Override public List<PlayerInfo> players(int limit) { return List.of(); }
            @Override public List<TabEntry> tabList() { return tab; }
            @Override public Optional<TabEntry> crosshairPlayer() { return tab.stream().findFirst(); }
            @Override public boolean lineOfSightBlocked(double x1, double y1, double z1, double x2, double y2, double z2) { return false; }
            @Override public int seaLevel() { return 63; }
            @Override public String remoteIp() { return ""; }
            @Override public void actionBar(String message) { }
            @Override public void playClickSound() { }
        };
    }

    static UUID id(Profile p) {
        return SocialInfoImpl.uuid(p.uuid);
    }

    public SocialView view() {
        return new SocialView(social, platform.views());
    }

    static FakeGraphics draw(SocialView view) {
        FakeGraphics g = new FakeGraphics();
        view.render(g, 400, 300, 0, 0);
        return g;
    }

    /** Clicks the first text that is exactly {@code label}. */
    static void click(SocialView view, String label) {
        int[] at = at(draw(view), label);
        view.mouseClicked(at[0] + 2, at[1] + 4, 0);
    }

    static int[] at(FakeGraphics g, String label) {
        int i = g.texts.indexOf(label);
        if (i < 0) {
            throw new AssertionError("no " + label + " in " + g.texts);
        }
        return g.textAt.get(i);
    }
}
