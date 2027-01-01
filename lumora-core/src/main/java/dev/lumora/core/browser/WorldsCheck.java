package dev.lumora.core.browser;

import dev.lumora.core.LumoraCore;
import dev.lumora.core.browser.WorldPlan.Difficulty;
import dev.lumora.core.browser.WorldPlan.Mode;
import dev.lumora.core.browser.WorldPlan.Type;
import dev.lumora.core.worlds.FriendWorlds;
import dev.lumora.core.worlds.WorldHostPlatform;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.FriendRequest;
import dev.lumora.social.model.SharedWorld;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * In-game smoke test of "create world" and "play with friends", the same for every Minecraft version: creates a world in
 * each mode through the adapter and reads from level.dat what became of it, opens Minecraft's own menu with a plan, and
 * shares a world for a test guest that comes through the tunnel of a local server. Logs one line {@code LUMORA_WORLDS}.
 * The version's own smoke test calls {@link #step} once per tick, from the main menu on.
 */
public final class WorldsCheck {
    /** {@code -Dlumora.smokeTest.only=worlds}: only this check. */
    public static final boolean ONLY = "worlds".equals(System.getProperty("lumora.smokeTest.only"));

    private static final String PREFIX = "Lumora Check ";
    private static final List<WorldPlan> PLANS = List.of(
            new WorldPlan(PREFIX + "Survival", Mode.SURVIVAL, Difficulty.EASY, true, "lumora", Type.NORMAL, false, true),
            new WorldPlan(PREFIX + "Creative", Mode.CREATIVE, Difficulty.PEACEFUL, false, "12345", Type.FLAT, true, false),
            new WorldPlan(PREFIX + "Hardcore", Mode.HARDCORE, Difficulty.HARD, false, "-7", Type.AMPLIFIED, true, false));
    private static final int WORLD_TICKS = 20 * 180;
    private static final int GUEST_TICKS = 20 * 90;

    /** What the check needs from the version. */
    public interface Game {
        void closeScreen();

        void pauseMenu();

        void screenshot(String name);

        /** The smoke test runs as a demo, in which older versions create only the demo world: from now on it does not. */
        void noDemo() throws ReflectiveOperationException;

        /** The test guest has no Minecraft account: the own world does not ask Mojang. */
        void offline();
    }

    private enum Step { START, CREATE, ENTER, WAIT_FRIEND, PAUSE, SHARE, GUEST, GUEST_GONE, LEAVE, SAVED, MENU, CLASSIC, DONE }

    private static Step step = Step.START;
    private static int ticks;
    private static int world;
    private static final StringBuilder log = new StringBuilder();

    private WorldsCheck() {
    }

    private static void go(Step next) {
        step = next;
        ticks = 0;
        since = 0;
    }

    /** One tick; returns {@code true} when the check is over. */
    public static boolean step(LumoraCore core, Game game, List<String> problems) {
        ticks++;
        try {
            tick(core, game, problems);
        } catch (IOException | ReflectiveOperationException | RuntimeException e) {
            problems.add("worlds: " + step + ": " + e);
            go(Step.DONE);
        }
        if (step == Step.DONE) {
            core.platform().logger().info("LUMORA_WORLDS " + (problems.isEmpty() ? "PASSED" : "FAILED " + problems) + log);
            return true;
        }
        return false;
    }

    private static void tick(LumoraCore core, Game game, List<String> problems) throws IOException, ReflectiveOperationException {
        WorldHostPlatform host = core.platform().worldHost();
        BrowserPlatform browsers = core.platform().browsers();
        FriendWorlds worlds = FriendWorlds.get();
        SocialClient client = worlds == null ? null : worlds.client();
        Path saves = core.platform().gameDir().resolve("saves");
        boolean inWorld = core.platform().game().inWorld() && core.platform().game().player().isPresent();
        switch (step) {
            case START -> {
                game.noDemo();
                for (Worlds.World w : Worlds.list(saves)) { // of an earlier run
                    if (w.name().startsWith(PREFIX)) {
                        Worlds.delete(saves, w.folder());
                    }
                }
                go(Step.CREATE);
            }
            case CREATE -> {
                browsers.createWorld(PLANS.get(world), false);
                go(Step.ENTER);
            }
            case ENTER -> {
                if (!inWorld && ticks > WORLD_TICKS) {
                    throw new IllegalStateException(PLANS.get(world).name() + " did not open");
                } else if (inWorld && settled(100)) {
                    game.closeScreen();
                    String mode = core.platform().game().gameMode().orElse("?");
                    log.append(" | ").append(PLANS.get(world).mode()).append(" in ").append(mode);
                    if (host.port() != 0) {
                        problems.add("worlds: a new world is open: " + host.port());
                    }
                    if (!PLANS.get(world).name().equals(host.worldName())) {
                        problems.add("worlds: name " + host.worldName());
                    }
                    go(world == 0 && System.getProperty("lumora.social.server") != null ? Step.WAIT_FRIEND : Step.LEAVE);
                }
            }
            case WAIT_FRIEND -> {
                if (client != null) {
                    for (FriendRequest r : client.requests()) {
                        if (r.incoming) {
                            client.acceptFriend(r.profile.uuid);
                        }
                    }
                }
                if (client != null && !client.friends().isEmpty() && worlds.canShare()) {
                    game.screenshot("worlds-survival");
                    go(Step.PAUSE);
                } else if (ticks > GUEST_TICKS) {
                    problems.add("worlds: no connection or no friend: " + (client == null ? "off" : client.status() + " " + client.friends().size()));
                    go(Step.LEAVE);
                }
            }
            case PAUSE -> {
                if (ticks == 5) {
                    game.pauseMenu();
                } else if (ticks == 25) {
                    if (FriendWorlds.button() == null) {
                        problems.add("worlds: no button in the pause menu");
                    }
                    game.screenshot("worlds-pause");
                } else if (ticks == 30) {
                    FriendWorlds.clicked();
                } else if (ticks == 50) {
                    game.screenshot("worlds-share");
                } else if (ticks == 55) {
                    worlds.share();
                    go(Step.SHARE);
                }
            }
            case SHARE -> {
                SharedWorld shared = client.sharedWorld();
                if (worlds.sharing() && shared != null && settled(20)) {
                    game.offline();
                    int port = host.port();
                    if (port <= 0 || !FriendWorlds.local()) {
                        problems.add("worlds: shared, but port " + port + " local " + FriendWorlds.local());
                    }
                    if (!answers(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port)) {
                        problems.add("worlds: not open on this computer");
                    }
                    for (InetAddress a : homeNetwork()) {
                        if (answers(a, port)) {
                            problems.add("worlds: open in the home network");
                        }
                    }
                    go(Step.GUEST);
                } else if (ticks > 400) {
                    throw new IllegalStateException("not shared");
                }
            }
            case GUEST -> { // the guest looks at the world, tries a wrong name, and then stays for a moment
                SharedWorld shared = client.sharedWorld();
                if (shared != null && !shared.guests().isEmpty() && settled(10)) {
                    game.screenshot("worlds-guest");
                    go(Step.GUEST_GONE);
                } else if (ticks > GUEST_TICKS) {
                    problems.add("worlds: no guest came");
                    go(Step.GUEST_GONE);
                }
            }
            case GUEST_GONE -> {
                if (ticks < Integer.getInteger("lumora.smokeTest.guestTicks", 200)) {
                    return;
                }
                worlds.stopSharing();
                log.append(" | shared, then port ").append(host.port());
                if (worlds.sharing() || FriendWorlds.refuse(new InetSocketAddress("127.0.0.1", 1), new java.util.UUID(1, 2)) == null && host.port() > 0) {
                    problems.add("worlds: still open for guests");
                }
                go(Step.LEAVE);
            }
            case LEAVE -> {
                if (ticks == 1) {
                    game.screenshot("worlds-" + PLANS.get(world).mode().name().toLowerCase(java.util.Locale.ROOT));
                } else if (ticks == 20) {
                    host.leave();
                    go(Step.SAVED);
                }
            }
            case SAVED -> {
                if (!core.platform().game().inWorld() && host.ready() && host.port() < 0 && settled(40)) {
                    compare(saves, PLANS.get(world), problems);
                    world++;
                    go(world < PLANS.size() ? Step.CREATE : Step.MENU);
                } else if (ticks > 1200) {
                    throw new IllegalStateException("world was not left");
                }
            }
            case MENU -> {
                if (ticks == 1) {
                    core.platform().views().show(new CreateWorldView(core.platform(), browsers));
                } else if (ticks == 20) {
                    game.screenshot("worlds-create");
                    browsers.createWorld(PLANS.get(0), true);
                    go(Step.CLASSIC);
                }
            }
            case CLASSIC -> {
                if (ticks == 60) {
                    game.screenshot("worlds-classic");
                    log.append(" | classic ").append(core.platform().game().screen().orElse("none"));
                } else if (ticks == 65) {
                    game.closeScreen();
                } else if (ticks == 90) {
                    go(Step.DONE);
                }
            }
            case DONE -> { }
        }
    }

    private static int since;

    /** Whether what the step waits for has been there for this many ticks; call it only while it is. */
    private static boolean settled(int wanted) {
        return ++since >= wanted;
    }

    private static boolean answers(InetAddress a, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(a, port), 700);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static List<InetAddress> homeNetwork() throws IOException {
        return NetworkInterface.networkInterfaces().filter(n -> {
            try {
                return n.isUp() && !n.isLoopback();
            } catch (IOException e) {
                return false;
            }
        }).flatMap(NetworkInterface::inetAddresses).filter(a -> a instanceof Inet4Address).limit(3).toList();
    }

    private static void compare(Path saves, WorldPlan plan, List<String> problems) throws IOException {
        Worlds.World w = Worlds.list(saves).stream().filter(x -> x.name().equals(plan.name())).findFirst().orElse(null);
        if (w == null) {
            problems.add("worlds: " + plan.name() + " was not saved");
            return;
        }
        if ((w.gameMode() == 1) != plan.creative() || w.hardcore() != plan.hardcore() || w.cheats() != plan.cheats()) {
            problems.add("worlds: " + plan + " became " + w);
        }
        Object data;
        try (InputStream in = Files.newInputStream(saves.resolve(w.folder()).resolve("level.dat"))) {
            data = Nbt.readGzip(in).get("Data");
        }
        // where these are differs between the versions: what is there has to fit, and the log shows what was there
        StringBuilder found = new StringBuilder();
        check(data, plan, found, problems);
        for (Path extra : List.of(Path.of("data", "minecraft", "world_gen_settings.dat"), Path.of("data", "world_gen_settings.dat"))) {
            Path file = saves.resolve(w.folder()).resolve(extra);
            if (Files.isRegularFile(file)) {
                try (InputStream in = Files.newInputStream(file)) {
                    check(Nbt.readGzip(in), plan, found, problems);
                }
            }
        }
        if (found.indexOf("seed=") < 0) {
            problems.add("worlds: no seed found in " + plan.name());
        }
        log.append(' ').append(found);
    }

    private static void check(Object at, WorldPlan plan, StringBuilder found, List<String> problems) {
        if (!(at instanceof Map<?, ?> map)) {
            return;
        }
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String key = String.valueOf(e.getKey());
            Object v = e.getValue();
            boolean fits = switch (key) {
                case "RandomSeed", "seed" -> !(v instanceof Long l) || l == plan.seedValue().orElse(0);
                case "generate_features", "generate_structures", "MapFeatures" -> !(v instanceof Byte b) || b != 0 == plan.structures();
                case "bonus_chest" -> !(v instanceof Byte b) || b != 0 == plan.bonusChest();
                case "Difficulty" -> !(v instanceof Byte b) || b == plan.difficulty().ordinal();
                case "generatorName" -> plan.type() == Type.LARGE_BIOMES || String.valueOf(v).equals(
                        plan.type() == Type.NORMAL ? "default" : plan.type().id());
                default -> {
                    if (!key.equals("dimensions") && !key.equals("Player")) {
                        check(v, plan, found, problems);
                    } else if (key.equals("dimensions")) {
                        check(v, plan, new StringBuilder(), problems); // some versions have the seed here again
                        String text = String.valueOf(v);
                        found.append(text.contains("minecraft:flat") ? "flat " : text.contains("amplified") ? "amplified " : "normal ");
                        if (text.contains("minecraft:flat") != (plan.type() == Type.FLAT) || text.contains("amplified") != (plan.type() == Type.AMPLIFIED)) {
                            problems.add("worlds: " + plan.type() + " became " + text.substring(0, Math.min(200, text.length())));
                        }
                    }
                    yield true;
                }
            };
            if (List.of("RandomSeed", "seed").contains(key) && v instanceof Long) {
                found.append("seed=").append(v).append(' ');
            } else if (List.of("generate_features", "generate_structures", "MapFeatures", "bonus_chest", "Difficulty", "generatorName").contains(key)) {
                found.append(key).append('=').append(v).append(' ');
            }
            if (!fits) {
                problems.add("worlds: " + plan.name() + " has " + key + " " + v);
            }
        }
    }
}
