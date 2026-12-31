package dev.lumora.core.cosmetics;

import dev.lumora.api.game.WorldAccess;
import dev.lumora.core.cosmetics.anim.Animation;
import dev.lumora.core.cosmetics.anim.AnimationParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The type and duration of emotes and what else they can do, each on its own and together. */
class EmoteTypesTest {
    private static final double EPS = 1e-6;
    private static final UUID ME = new UUID(0, 1);
    private static final UUID ANNA = new UUID(0, 2);
    private static final UUID BEN = new UUID(0, 3);

    private static final Map<String, Animation> ANIMS = AnimationParser.parse("""
            {"animations": {
              "all": {"loop": false, "animation_length": 2, "sound_effects": {"0": {"effect": "clap"}},
                "particle_effects": {"0": {"effect": "minecraft:heart"}},
                "bones": {"right_arm": {"rotation": [-90, 0, 0]}, "left_leg": {"rotation": [30, 0, 0]}, "root": {"position": [0, 4, 0]}}},
              "arm": {"loop": true, "animation_length": 2, "bones": {"right_arm": {"rotation": {"0": [0, 0, 0], "2": [-90, 0, 0]}}}},
              "join": {"loop": false, "animation_length": 2, "bones": {"left_arm": {"rotation": [-90, 0, 0]}}},
              "wait": {"loop": true, "animation_length": 1, "bones": {"right_arm": {"rotation": [-170, 0, 0]}}}
            }}""");

    private static EmoteDefinition.Builder emote(String animation) {
        return EmoteDefinition.builder().id("test").keyframes(ANIMS.get(animation));
    }

    // --- the definition

    @Test
    void everyCombinationCanBeBuilt() {
        for (EmoteType t : EmoteType.values()) {
            for (BodyType b : BodyType.values()) {
                for (EmoteDuration d : EmoteDuration.values()) {
                    for (boolean together : new boolean[] {true, false}) {
                        for (int beats : new int[] {0, 4}) {
                            EmoteDefinition.Builder builder = emote("all").type(t).body(b).duration(d).together(together).beats(beats);
                            if (t == EmoteType.SYNCED) {
                                builder.partner(ANIMS.get("join"), ANIMS.get("wait"));
                            }
                            EmoteDefinition e = builder.sound(false).particles(true).build();
                            assertEquals(t != EmoteType.TRAVEL, e.stopOnMove());
                            assertEquals(b == BodyType.FULL_BODY, e.keyframes().boneIndex("left_leg") >= 0);
                            assertEquals(b == BodyType.FULL_BODY, e.keyframes().boneIndex("root") >= 0);
                            assertTrue(e.keyframes().boneIndex("right_arm") >= 0);
                            assertEquals(d == EmoteDuration.INFINITY, !e.keyframes().finished(100));
                            assertEquals(t, e.type());
                            assertEquals(together || t == EmoteType.SYNCED, e.joinable());
                            assertEquals(beats, e.beats());
                            assertFalse(e.sound());
                            assertTrue(e.particles());
                        }
                    }
                }
            }
        }
    }

    @Test
    void whatIsNotSetFollowsFromTheAnimation() {
        EmoteDefinition all = emote("all").build();
        assertEquals(EmoteType.STATIONARY, all.type(), "it moves the legs");
        assertEquals(EmoteDuration.ONE_TAKE, all.duration());
        EmoteDefinition arm = emote("arm").build();
        assertEquals(EmoteType.TRAVEL, arm.type());
        assertEquals(EmoteDuration.INFINITY, arm.duration());
        assertEquals(EmoteType.TRAVEL, emote("all").body(BodyType.UPPER_BODY).build().type(), "the legs are left out");
        assertThrows(IllegalArgumentException.class, () -> EmoteDefinition.builder().id("x").build());
        assertThrows(IllegalArgumentException.class, () -> emote("all").type(EmoteType.SYNCED).build());
    }

    @Test
    void builtInEmotesCoverAllTypes() {
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadBuiltIn();
        assertEquals(List.of(), warnings);
        assertEquals(50, r.emotes().size());
        EmoteDefinition walk = r.emote("moonwalk");
        assertFalse(walk.stopOnMove());
        assertEquals(BodyType.FULL_BODY, walk.body());
        assertTrue(walk.keyframes().boneIndex("left_leg") >= 0);
        assertEquals(BodyType.UPPER_BODY, r.emote("fist_pump").body());
        EmoteDefinition five = r.emote("high_five");
        assertEquals(EmoteDuration.ONE_TAKE, five.duration());
        for (String id : List.of("high_five", "hug", "fist_bump", "rock_paper_scissors")) {
            assertEquals(EmoteType.SYNCED, r.emote(id).type(), id);
            assertNotNull(r.emote(id).waiting(), id);
            assertTrue(r.emote(id).distance() > 0, id);
        }
        assertEquals(EmoteDuration.INFINITY, r.emote("sit").duration());
        assertEquals(Animation.Loop.HOLD_ON_LAST_FRAME, r.emote("sit").keyframes().loop(), "stays seated");
        assertEquals(EmoteType.STATIONARY, r.emote("groove").type());
        assertTrue(r.emote("groove").together(), "dances still move in time");
        assertTrue(r.emote("groove").beats() > 0);
        // as before
        assertTrue(r.emote("sit").stopOnMove());
        assertFalse(r.emote("wave").stopOnMove());
        assertTrue(r.emote("headbang").stopOnMove());
    }

    @Test
    void ownEmotesAreConfiguredInAFileNextToThem(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("emotes"));
        Files.writeString(dir.resolve("emotes/mine.animation.json"), """
                {"animations": {
                  "duo": {"animation_length": 1, "bones": {"head": {"rotation": [1, 0, 0]}}},
                  "duo_join": {"animation_length": 1, "bones": {"head": {"rotation": [1, 0, 0]}}},
                  "step": {"animation_length": 1, "bones": {"left_leg": {"rotation": [1, 0, 0]}}},
                  "bad": {"animation_length": 1, "bones": {"head": {"rotation": [1, 0, 0]}}}}}""");
        Files.writeString(dir.resolve("emotes/mine.emotes.json"), """
                {"duo": {"name": "Zu zweit", "type": "synced", "distance": 0.5, "partner": "duo_join"},
                 "step": {"type": "travel", "duration": "infinity", "together": true, "beats": 2},
                 "bad": {"type": "flying"}, "gone": {}}""");
        List<String> warnings = new ArrayList<>();
        CosmeticRegistry r = new CosmeticRegistry(warnings::add);
        r.loadCustom(dir);
        assertEquals(3, r.emotes().size(), "the partner's part is no emote of its own");
        EmoteDefinition duo = r.emote("custom:mine/duo");
        assertEquals("Zu zweit", duo.name());
        assertEquals(EmoteType.SYNCED, duo.type());
        assertEquals(0.5, duo.distance());
        EmoteDefinition step = r.emote("custom:mine/step");
        assertFalse(step.stopOnMove());
        assertEquals(EmoteDuration.INFINITY, step.duration());
        assertTrue(step.together());
        assertEquals(2, step.beats());
        assertNotNull(r.emote("custom:mine/bad"));
        assertEquals(2, warnings.size(), warnings.toString());
    }

    // --- beat

    @Test
    void tappingFindsTempoAndPhase() {
        BeatClock beat = new BeatClock();
        double[] late = {0.01, -0.015, 0.012, -0.008, 0.01, -0.01, 0.004, -0.004};
        for (int i = 0; i < 3; i++) {
            beat.tap(100 + i * 0.5 + late[i]);
        }
        assertFalse(beat.running());
        assertEquals(3, beat.counting(101.1));
        for (int i = 3; i < 8; i++) {
            beat.tap(100 + i * 0.5 + late[i]);
        }
        assertEquals(120, beat.bpm(), 1);
        assertEquals(20, beat.beat(110), 0.1);
        // a new attempt keeps the tempo until it knows better
        beat.tap(200);
        assertTrue(beat.running());
        assertEquals(1, beat.counting(201));
        assertEquals(0, beat.counting(203), "gave up: the tempo so far is shown again");
        beat.stop();
        assertFalse(beat.running());
        // hectic clicking is no tempo
        for (int i = 0; i < 6; i++) {
            beat.tap(300 + i * 0.05);
        }
        assertFalse(beat.running());
    }

    @Test
    void animationsStretchToTheBeat() {
        BeatClock beat = new BeatClock();
        EmoteDefinition loop = emote("arm").beats(4).build();
        assertTrue(Double.isNaN(beat.time(loop, loop.keyframes(), 0, 1)), "no music: own speed");
        beat.play(60, 10); // 4 beats take 4 s instead of 2
        assertEquals(0, beat.time(loop, loop.keyframes(), 11.3, 10), EPS);
        assertEquals(0.5, beat.time(loop, loop.keyframes(), 11.3, 11), EPS);
        assertEquals(1.5, beat.time(loop, loop.keyframes(), 11.3, 17), EPS, "the same for whoever started when");
        EmoteDefinition once = emote("all").beats(4).build();
        assertEquals(0, beat.time(once, once.keyframes(), 11.3, 11.8), EPS, "waits for the next beat");
        assertEquals(1, beat.time(once, once.keyframes(), 11.3, 14), EPS);
        assertEquals(1, beat.time(once, once.keyframes(), 11.1, 13), EPS, "just after a beat still counts");
        assertTrue(Double.isNaN(beat.time(emote("arm").build(), loop.keyframes(), 0, 1)), "no beat emote");
    }

    // --- together

    private static EmoteGroups groups() {
        return new EmoteGroups((e, part, now) -> part.keyframes().finished(now - part.start()));
    }

    private static EmoteGroups.Performer at(UUID id, EmoteDefinition e, double start, double x) {
        return new EmoteGroups.Performer(id, e, start, x, 64, 0);
    }

    @Test
    void groupsShareTheClockOfWhoeverWasFirst() {
        EmoteDefinition e = emote("arm").together(true).build();
        EmoteGroups g = groups();
        g.update(List.of(at(ANNA, e, 5, 0)), 5);
        g.update(List.of(at(ANNA, e, 5, 0), at(BEN, e, 6.3, 4), at(ME, e, 6.5, 40)), 6.5);
        assertEquals(5, g.part(BEN, 6.3).start());
        assertEquals(6.5, g.part(ME, 6.5).start(), "too far away");
        assertNull(g.part(BEN, 7), "another start: not known yet");
        // Anna stops: Ben keeps the time, and who comes next takes it over
        g.update(List.of(at(BEN, e, 6.3, 4), at(ME, e, 8, 0)), 8);
        assertEquals(5, g.part(ME, 8).start());
    }

    @Test
    void whatIsOverCannotBeJoined() {
        EmoteDefinition e = emote("all").together(true).build();
        EmoteGroups g = groups();
        g.update(List.of(at(ANNA, e, 5, 0)), 5);
        assertSame(e, g.joinable(ANNA, 1, 64, 0, 6));
        assertNull(g.joinable(ANNA, 1, 64, 0, 7.5));
        g.update(List.of(at(ANNA, e, 5, 0), at(BEN, e, 7.5, 1)), 7.5);
        assertEquals(7.5, g.part(BEN, 7.5).start());
    }

    @Test
    void partnersWaitThenStartTogether() {
        EmoteDefinition e = emote("all").partner(ANIMS.get("join"), ANIMS.get("wait")).build();
        EmoteGroups g = groups();
        g.update(List.of(at(ANNA, e, 5, 0)), 5);
        assertTrue(g.part(ANNA, 5).waiting());
        assertSame(e.waiting(), g.part(ANNA, 5).keyframes());
        g.update(List.of(at(ANNA, e, 5, 0), at(BEN, e, 9, 2)), 9);
        assertSame(e.keyframes(), g.part(ANNA, 5).keyframes());
        assertSame(e.partner(), g.part(BEN, 9).keyframes());
        assertEquals(9, g.part(ANNA, 5).start());
        assertEquals(9, g.part(BEN, 9).start());
        assertNull(g.joinable(ANNA, 1, 64, 0, 9), "two are enough");
        // a third one waits for somebody else
        g.update(List.of(at(ANNA, e, 5, 0), at(BEN, e, 9, 2), at(ME, e, 9.5, 1)), 9.5);
        assertTrue(g.part(ME, 9.5).waiting());
        // Ben goes: what plays once is played to its end
        g.update(List.of(at(ANNA, e, 5, 0)), 10);
        assertFalse(g.part(ANNA, 5).waiting());
        // an endless one waits again
        EmoteDefinition endless = emote("all").partner(ANIMS.get("join"), ANIMS.get("wait")).duration(EmoteDuration.INFINITY).build();
        g.update(List.of(at(ANNA, endless, 20, 0), at(BEN, endless, 21, 1)), 21);
        assertFalse(g.part(ANNA, 20).waiting());
        g.update(List.of(at(ANNA, endless, 20, 0)), 22);
        assertTrue(g.part(ANNA, 20).waiting());
    }

    /** Each choice beats exactly one other and loses to the third; both players see the same result. */
    @Test
    void rockPaperScissorsHasOneWinner() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        EmoteDefinition game = r.emote("rock_paper_scissors");
        List<EmoteDefinition> all = r.choices(game);
        assertEquals(List.of("rock_paper_scissors/rock", "rock_paper_scissors/paper", "rock_paper_scissors/scissors"),
                all.stream().map(EmoteDefinition::id).toList());
        assertTrue(all.stream().allMatch(e -> r.emote(e.id()) == e && !r.emotes().contains(e)), "known, but not in the menu");
        List<String> wins = new ArrayList<>();
        for (EmoteDefinition a : all) {
            for (EmoteDefinition b : all) {
                EmoteGroups g = groups();
                g.update(List.of(at(ANNA, a, 5, 0)), 5);
                assertSame(game, g.joinable(ANNA, 1, 64, 0, 5), "the choice stays a secret");
                g.update(List.of(at(ANNA, a, 5, 0), at(BEN, b, 9, 2)), 9);
                Animation first = g.part(ANNA, 5).keyframes();
                Animation second = g.part(BEN, 9).keyframes();
                if (a == b) {
                    assertSame(game.keyframes(), first);
                    assertSame(game.partner(), second);
                } else {
                    boolean won = first == a.choice().win();
                    assertSame(won ? a.choice().win() : a.choice().lose(), first);
                    assertSame(won ? b.choice().lose() : b.choice().win(), second);
                    if (won) {
                        wins.add(a.id().substring(20) + ">" + b.id().substring(20));
                    }
                }
            }
        }
        assertEquals(List.of("rock>scissors", "paper>rock", "scissors>paper"), wins);
    }

    // --- in the game

    private final Map<UUID, EmoteDefinition> others = new HashMap<>();
    private final Map<UUID, Double> starts = new HashMap<>();
    private final List<WorldAccess.PlayerInfo> near = new ArrayList<>();

    private Cosmetics game() {
        CosmeticRegistry r = new CosmeticRegistry(null);
        r.loadBuiltIn();
        Cosmetics c = new Cosmetics(r, new CosmeticsState(null));
        c.remote(new Cosmetics.RemoteSource() {
            @Override
            public EmoteDefinition emote(UUID player) {
                return others.get(player);
            }

            @Override
            public double emoteStart(UUID player) {
                return starts.getOrDefault(player, 0.0);
            }

            @Override
            public boolean syncedEmotes() {
                return !others.isEmpty();
            }
        });
        return c;
    }

    private void other(UUID id, EmoteDefinition e, double start, double x) {
        others.put(id, e);
        starts.put(id, start);
        near.add(new WorldAccess.PlayerInfo(id, "p", x, 65.6, 0, false, true, OptionalInt.empty()));
    }

    private WorldAccess world() {
        return (WorldAccess) Proxy.newProxyInstance(EmoteTypesTest.class.getClassLoader(), new Class<?>[] {WorldAccess.class}, (p, m, a) ->
                switch (m.getName()) {
                    case "viewPoint" -> Optional.of(new WorldAccess.ViewPoint(ME, 0, 65.6, 0, 0, 0, 1, false));
                    case "players" -> List.copyOf(near);
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    private static PlayerInput input(UUID id) {
        PlayerInput in = new PlayerInput();
        in.id = id;
        in.self = id.equals(ME);
        return in;
    }

    private static float arm(PlayerFrame f, AttachPoint p) {
        return (float) Math.toDegrees(f.pose().rotation(p.ordinal(), 0, 0));
    }

    @Test
    void joiningAnotherPlayerMovesInTimeWithThem() {
        Cosmetics c = game();
        // turns steadily for 2 s, so every moment looks different
        EmoteDefinition sway = emote("arm").together(true).build();
        other(ANNA, sway, Cosmetics.now() - 0.7, 3);
        c.frame(input(ANNA));
        c.tick(world());
        assertSame(sway, c.joinable(ANNA));
        assertNull(c.joinable(BEN));
        assertTrue(c.playEmote(sway));
        assertNull(c.joinable(ANNA), "already dancing along");
        c.tick(world());
        c.frame(input(ME));
        sleep(250); // blended in
        PlayerFrame mine = c.frame(input(ME));
        float a = arm(mine, AttachPoint.RIGHT_ARM);
        float b = arm(c.frame(input(ANNA)), AttachPoint.RIGHT_ARM);
        assertEquals(b, a, 1.5, "a few ms between the two frames");
        assertTrue(a < -35, "about 1 s into it, not at its start: " + a);
        // alone it would be somewhere else
        near.clear();
        c.stopEmote();
        c.playEmote(sway);
        c.tick(world());
        c.frame(input(ME));
        sleep(250);
        assertTrue(Math.abs(arm(c.frame(input(ME)), AttachPoint.RIGHT_ARM) - arm(c.frame(input(ANNA)), AttachPoint.RIGHT_ARM)) > 15);
    }

    /** The key joins the nearest player; there is nothing to join too far away, alone or while already dancing along. */
    @Test
    void theKeyJoinsTheNearestPlayer() {
        Cosmetics c = game();
        assertFalse(c.join());
        EmoteDefinition groove = c.registry().emote("groove");
        EmoteDefinition five = c.registry().emote("high_five");
        other(ANNA, groove, Cosmetics.now(), 6);
        c.tick(world());
        assertEquals(new Cosmetics.Invitation(ANNA, "p", groove), c.invitation());
        other(BEN, five, Cosmetics.now(), 2);
        c.tick(world());
        assertEquals(five, c.invitation().emote(), "Ben is nearer");
        assertTrue(c.join());
        assertEquals(five, c.currentEmote());
        assertNull(c.invitation());
        c.tick(world());
        assertEquals(groove, c.invitation().emote(), "changing over is possible, Ben has his partner");
        c.stopEmote();
        others.clear();
        near.clear();
        other(ANNA, groove, Cosmetics.now(), 11);
        other(BEN, c.registry().emote("wave"), Cosmetics.now(), 2);
        c.tick(world());
        assertNull(c.invitation(), "too far away, and waving is for oneself");
        c.tick(null);
        assertNull(c.invitation());
    }

    @Test
    void theHintFitsIntoEveryWindow() {
        for (int w : new int[] {120, 320, 427, 960}) {
            dev.lumora.core.FakeGraphics g = new dev.lumora.core.FakeGraphics();
            dev.lumora.core.cosmetics.ui.JoinHint.draw(g, "Right Shift", "High Five mitmachen", "EinSehrLangerNam", w, 240);
            assertEquals("Right Shift", g.texts.get(0));
            assertTrue(g.texts.stream().mapToInt(g::textWidth).sum() <= w, g.texts.toString());
            assertEquals(w > 320, g.texts.contains(" · EinSehrLangerNam"), w + ": " + g.texts);
        }
    }

    @Test
    void aHighFiveWaitsForThePartnerAndEndsForBoth() {
        Cosmetics c = game();
        EmoteDefinition five = c.registry().emote("high_five");
        List<EmoteDefinition> sent = new ArrayList<>();
        c.emoteListener(sent::add);
        c.playEmote(five);
        c.tick(world());
        c.frame(input(ME));
        sleep(250);
        assertTrue(arm(c.frame(input(ME)), AttachPoint.RIGHT_ARM) < -140, "the hand is up");
        other(ANNA, five, Cosmetics.now() - 1.2, 1);
        c.tick(world());
        c.frame(input(ME));
        sleep(300);
        c.frame(input(ME));
        assertNull(c.currentEmote(), "played to its end");
        List<EmoteDefinition> expected = new ArrayList<>(List.of(five));
        expected.add(null);
        assertEquals(expected, sent, "the end is told, others may not have seen the partner");
    }

    /** Wherever the two stand and look: they end up face to face, as far apart as the emote needs, and go back afterwards. */
    @Test
    void partnersTurnToEachOtherAndStepCloser() {
        EmoteDefinition hug = game().registry().emote("hug");
        for (float[] yaw : new float[][] {{0, 180}, {25, 160}, {-170, 40}, {90, 90}}) {
            others.clear();
            near.clear();
            Cosmetics c = game();
            other(ANNA, hug, Cosmetics.now() - 1, 2.4);
            PlayerInput me = input(ME);
            me.bodyYaw = yaw[0];
            PlayerInput anna = input(ANNA);
            anna.x = 2.4;
            anna.bodyYaw = yaw[1];
            c.frame(anna);
            c.tick(world());
            assertTrue(c.join());
            c.tick(world());
            c.frame(me);
            c.frame(anna);
            sleep(700); // close, and the emote itself has moved both a little to the side
            double[] a = place(c.frame(me), me);
            double[] b = place(c.frame(anna), anna);
            double side = 2 * 1.4 / 16;
            assertEquals(Math.hypot(hug.distance(), side), Math.hypot(b[0] - a[0], b[1] - a[1]), 0.03, "yaw " + yaw[0]);
            assertEquals(1.2, (a[0] + b[0]) / 2, 0.03, "in the middle");
            assertEquals(-1, a[2] * b[2] + a[3] * b[3], 1e-3, "face to face");
            assertTrue(a[2] > 0.99, "looks at the other one: " + a[2]);
            near.clear();
            others.clear();
            c.stopEmote();
            c.tick(world());
            c.frame(me);
            sleep(400);
            PlayerFrame after = c.frame(me);
            assertTrue(after == null || !after.pose().hasRoot(), "back where the player stands");
        }
    }

    /** Where a player is drawn (x, z) and in which direction it looks (x, z). */
    private static double[] place(PlayerFrame f, PlayerInput in) {
        double b = Math.toRadians(180 - in.bodyYaw);
        EmotePose p = f.pose();
        double turn = b + p.rootRotY();
        return new double[] {in.x + p.rootX() * Math.cos(b) + p.rootZ() * Math.sin(b), in.z - p.rootX() * Math.sin(b) + p.rootZ() * Math.cos(b),
                -Math.sin(turn), -Math.cos(turn)};
    }

    /** What is chosen is sent with the emote and shown in the hand once it is time. */
    @Test
    void theHandShowsWhatWasChosen() {
        Cosmetics c = game();
        List<EmoteDefinition> sent = new ArrayList<>();
        c.emoteListener(sent::add);
        EmoteDefinition game = c.registry().emote("rock_paper_scissors");
        assertTrue(c.playEmote(game));
        assertSame(game, c.currentEmote());
        assertTrue(c.registry().choices(game).contains(sent.get(0)));
        assertEquals(0, c.frame(input(ME)).count(), "still waiting");
        other(ANNA, c.registry().emote("rock_paper_scissors/paper"), Cosmetics.now() - 1.8, 1);
        c.frame(input(ANNA));
        others.put(BEN, c.registry().emote("rock_paper_scissors/rock"));
        starts.put(BEN, Cosmetics.now() - 1.7);
        near.add(new WorldAccess.PlayerInfo(BEN, "b", 2, 65.6, 0, false, true, OptionalInt.empty()));
        c.stopEmote();
        c.tick(world());
        PlayerInput anna = input(ANNA);
        c.frame(anna);
        sleep(250);
        PlayerFrame f = c.frame(anna);
        assertEquals(1, f.count());
        assertEquals("lumora:textures/cosmetics/rock_paper_scissors.png", f.item(0).texture());
        assertTrue(f.item(0).mesh().vertices(AttachPoint.RIGHT_ARM) > 0);
        assertFalse(f.item(0).follows());
    }

    @Test
    void walkingEndsStationaryEmotesOnly() {
        for (EmoteType t : List.of(EmoteType.STATIONARY, EmoteType.TRAVEL)) {
            Cosmetics c = game();
            EmoteDefinition e = emote("all").type(t).duration(EmoteDuration.INFINITY).build();
            c.playEmote(e);
            PlayerInput in = input(ME);
            in.groundSpeed = 0.2f;
            sleep(320);
            c.frame(in);
            assertEquals(t == EmoteType.TRAVEL, c.currentEmote() != null, t.name());
        }
    }

    @Test
    void soundAndParticlesCanBeSwitchedOffAlone() {
        for (boolean sound : new boolean[] {true, false}) {
            for (boolean particles : new boolean[] {true, false}) {
                Cosmetics c = game();
                EmoteDefinition e = emote("all").sound(sound).particles(particles).build();
                List<String> mine = new ArrayList<>();
                c.effects((event, x, y, z) -> mine.add(event.kind()));
                c.playEmote(e);
                c.frame(input(ME));
                List<String> expected = new ArrayList<>();
                if (sound) {
                    expected.add("sound");
                }
                if (particles) {
                    expected.add("particle");
                }
                assertEquals(expected, mine);
                // sounds are only for the own player, particles for everybody in sight
                mine.clear();
                others.clear();
                near.clear();
                other(ANNA, e, Cosmetics.now(), 3);
                c.frame(input(ANNA));
                assertEquals(particles ? List.of("particle") : List.of(), mine);
                others.clear();
                near.clear();
            }
        }
    }

    @Test
    void theBeatLeadsAndLetsGoWithoutAJump() {
        Cosmetics c = game();
        EmoteDefinition e = emote("arm").beats(4).build();
        c.beat().play(60, Cosmetics.now() - 2); // in the middle of 4 slow beats
        c.playEmote(e);
        c.frame(input(ME));
        sleep(250);
        float led = arm(c.frame(input(ME)), AttachPoint.RIGHT_ARM);
        assertEquals(-90 * (2.25 / 4), led, 6);
        c.beat().stop();
        assertEquals(led, arm(c.frame(input(ME)), AttachPoint.RIGHT_ARM), 3);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
