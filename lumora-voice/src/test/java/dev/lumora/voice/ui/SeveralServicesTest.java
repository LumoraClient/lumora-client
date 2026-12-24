package dev.lumora.voice.ui;

import dev.lumora.api.config.Setting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.render.NameTags;
import dev.lumora.voice.Connections;
import dev.lumora.voice.VoiceClient;
import dev.lumora.voice.VoiceConfig;
import dev.lumora.voice.VoiceConfig.Service;
import dev.lumora.voice.audio.SilentAudio;
import dev.lumora.voice.audio.VoiceAudio;
import dev.lumora.voice.lumora.VoiceNameTag;
import dev.lumora.voice.platform.VoicePlatform;
import dev.lumora.voice.render.NameTagState;
import dev.lumora.voice.render.ServiceBadge;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Name tags, dialogs and HUD while you are connected to several voice services at once. */
class SeveralServicesTest {
    private static final UUID ME = new UUID(1, 1), STEVE = new UUID(0, 2), ALEX = new UUID(0, 3);
    @TempDir Path directory;
    private final VoiceUiTest.Platform platform = new VoiceUiTest.Platform();
    private final VoiceUiTest.Host host = new VoiceUiTest.Host();
    private VoiceConfig config;
    private VoiceClient voice;
    private Connections net;
    private FakeGraphics g = new FakeGraphics();

    @BeforeEach void setUp() throws Exception {
        config = VoiceConfig.load(directory.resolve("lumoravoice.json"));
        config.enabled = true;
        var constructor = VoiceClient.class.getDeclaredConstructor(VoicePlatform.class, VoiceConfig.class, String.class, VoiceAudio.class);
        constructor.setAccessible(true);
        voice = constructor.newInstance(platform, config, "test", SilentAudio.create(config));
        net = new Connections(voice, ME);
    }

    @AfterEach void tearDown() { voice.close(); net.close(); }

    // --- name tags

    private NameTags.Icon tag(UUID player, NameTags.Place place) { return VoiceNameTag.icon(voice, player, place).orElseThrow(); }

    @Test void nameTagShowsTheStateAndEveryServiceOfThePlayer() {
        net.fake(Service.SIMPLE_VOICE_CHAT, STEVE); net.fake(Service.LABY, STEVE, ALEX);
        var steve = tag(STEVE, NameTags.Place.WORLD);
        assertEquals(NameTagState.IDLE.glyph() + ServiceBadge.SIMPLE.glyph() + ServiceBadge.LABY.glyph(), steve.glyph(), "best service first, one text");
        assertEquals("♪ SVC LABY", steve.fallback(), "1.8.9 and 1.12.2");
        assertEquals(NameTagState.FONT, steve.font());
        assertEquals("♪ LABY", tag(ALEX, NameTags.Place.TAB_LIST).fallback());
        assertEquals("♪ SVC LABY", tag(ME, NameTags.Place.TAB_LIST).fallback(), "you yourself: where you are connected");
        assertTrue(VoiceNameTag.icon(voice, new UUID(0, 9), NameTags.Place.WORLD).isEmpty(), "not in voice chat");
        for (var state : NameTagState.values()) if (state != NameTagState.ABSENT) assertEquals(0xFFFFFF, state.color(), state + ": another tint would color the badges");
    }

    @Test void nameTagFollowsTheSettings() {
        net.fake(Service.SIMPLE_VOICE_CHAT, STEVE);
        config.showServiceTags = false;
        assertEquals(NameTagState.IDLE.glyph(), tag(STEVE, NameTags.Place.WORLD).glyph());
        assertEquals("♪", tag(STEVE, NameTags.Place.WORLD).fallback());
        config.showServiceTags = true; config.showNameIcons = false;
        assertTrue(VoiceNameTag.icon(voice, STEVE, NameTags.Place.WORLD).isEmpty());
        assertEquals("♪ SVC", tag(STEVE, NameTags.Place.TAB_LIST).fallback());
        config.showTabIcons = false;
        assertTrue(VoiceNameTag.icon(voice, STEVE, NameTags.Place.TAB_LIST).isEmpty());
        config.showTabIcons = true;
        config.block(STEVE, "Steve");
        assertTrue(VoiceNameTag.icon(voice, STEVE, NameTags.Place.TAB_LIST).isEmpty(), "blocked players show nothing");
    }

    @Test void theChannelIsUnderTheNameOnly() throws Exception {
        var laby = net.laby("Bauteam");
        laby.players.add(STEVE);
        net.labySwitch(laby, STEVE, "Steve", Connections.id("Bauteam"));
        assertEquals("[Bauteam]", tag(STEVE, NameTags.Place.WORLD).subtitle());
        assertEquals("", tag(STEVE, NameTags.Place.TAB_LIST).subtitle());
        net.labySwitch(laby, ME, "Me", Connections.id("Bauteam"));
        assertEquals("", tag(STEVE, NameTags.Place.WORLD).subtitle(), "your own channel is not repeated");
    }

    // --- channels and groups

    private ChannelListView open() { var view = new ChannelListView(voice, host); host.open(view); draw(view); return view; }

    private void draw(View view) { g = new FakeGraphics(); view.render(g, 640, 400, -1, -1); }

    private static Optional<Control> find(Dialog view, String label) { return view.controls.stream().filter(c -> c.label().equals(label) || c.label().startsWith(label + " · ")).findFirst(); }

    private void click(Dialog view, String label) {
        var control = find(view, label).orElseThrow(() -> new AssertionError("no " + label + " in " + view.controls.stream().map(Control::label).toList()));
        assertTrue(view.mouseClicked(control.x() + 4, control.y() + 4, 0), label);
        draw(view);
    }

    @Test void oneServiceLooksAsBefore() throws Exception {
        net.laby("Bauteam");
        var view = open();
        assertTrue(g.drew("Sprachkanäle"));
        assertTrue(find(view, "Bauteam").isPresent());
        assertTrue(find(view, "Laby Voice").isEmpty(), "no tabs");
        assertEquals(44, view.controls.getFirst().y() - view.y);
        assertFalse(g.drew("Deine Stimme geht nur an"));
    }

    @Test void tabsSwitchBetweenTheServices() throws Exception {
        net.simple("Räuber"); net.laby("Bauteam");
        var view = open();
        assertTrue(g.drew("Gruppen"), "Simple Voice Chat first: " + g.texts);
        assertTrue(find(view, "Räuber").isPresent()); assertTrue(find(view, "Bauteam").isEmpty());
        assertTrue(find(view, "Verlassen").isPresent());
        click(view, "Laby Voice");
        assertTrue(g.drew("Sprachkanäle"));
        assertTrue(find(view, "Bauteam").isPresent()); assertTrue(find(view, "Räuber").isEmpty());
        assertTrue(find(view, "Aktualisieren").isPresent()); assertTrue(find(view, "Verlassen").isEmpty());
        // a prompt on top of the list, then back: still the same tab
        click(view, "Erstellen …");
        assertInstanceOf(ChannelPromptView.class, host.stack.peek());
        host.back();
        assertSame(view, host.stack.peek());
        draw(view);
        assertTrue(find(view, "Bauteam").isPresent());
        click(view, "Simple Voice Chat");
        click(view, "Erstellen …");
        assertInstanceOf(GroupPromptView.class, host.stack.peek());
    }

    @Test void threeServicesFitWithTheirShortNames() throws Exception {
        net.simple("Räuber"); net.plasmo("Gilde"); net.laby("Bauteam");
        var view = open();
        click(view, "PLASMO");
        assertTrue(find(view, "Gilde").isPresent()); assertTrue(g.drew("Gruppen"));
        click(view, "LABY");
        assertTrue(find(view, "Bauteam").isPresent());
        click(view, "SVC");
        assertTrue(find(view, "Räuber").isPresent());
    }

    @Test void opensWhereYouAreInAGroupAndStaysThere() throws Exception {
        net.simple("Räuber"); var laby = net.laby("Bauteam");
        net.labySwitch(laby, ME, "Me", Connections.id("Bauteam"));
        var view = open();
        assertTrue(find(view, "Bauteam").isPresent());
        assertTrue(g.drew("Deine Stimme geht nur an Laby Voice."), g.texts.toString());
        net.labySwitch(laby, ME, "Me", dev.lumora.voice.protocol.VoiceChannels.PROXIMITY);
        draw(view);
        assertTrue(find(view, "Bauteam").isPresent(), "leaving the channel does not switch the tab");
        assertFalse(g.drew("Deine Stimme geht nur an"));
        net.simpleState(ME, "Me", Connections.id("Räuber"));
        draw(view);
        assertTrue(g.drew("Deine Stimme geht nur an Simple Voice Chat."), "whichever tab is open");
    }

    @Test void aServiceThatDisappearsGivesWayToTheOther() throws Exception {
        net.simple("Räuber"); var laby = net.laby("Bauteam");
        var view = open();
        int withTabs = view.dialogHeight(), top = view.y;
        click(view, "Laby Voice");
        laby.connected = false;
        draw(view);
        assertTrue(find(view, "Räuber").isPresent()); assertTrue(find(view, "Simple Voice Chat").isEmpty(), "no tabs for one service");
        assertTrue(view.dialogHeight() < withTabs && view.y > top, "smaller and still centered");
        laby.connected = true;
        draw(view);
        assertTrue(find(view, "Laby Voice").isPresent(), "tabs again"); assertTrue(find(view, "Räuber").isPresent());
    }

    @Test void messagesBelongToTheirTab() throws Exception {
        net.simple("Räuber"); net.laby("Bauteam");
        voice.joinGroup(Connections.id("Räuber"), ""); // this server has no channel for it
        var view = open();
        assertTrue(g.drew("Der Server nimmt keine Gruppenbefehle an."));
        click(view, "Laby Voice");
        assertFalse(g.drew("Der Server nimmt keine Gruppenbefehle an."));
        click(view, "Simple Voice Chat");
        assertTrue(g.drew("Der Server nimmt keine Gruppenbefehle an."));
    }

    @Test void theDialogFitsWithTabsAtEverySize() throws Exception {
        net.simple("Räuber", "Gilde", "Wache", "Händler", "Bauern", "Krieger", "Magier"); net.plasmo("Bund"); net.laby("Bauteam");
        for (int[] size : new int[][] {{426, 266}, {640, 400}, {320, 240}}) {
            var view = new ChannelListView(voice, host);
            view.render(g, size[0], size[1], -1, -1);
            for (Control a : view.controls) {
                assertTrue(a.bottom() <= size[1] && a.y() >= 0 && a.right() <= size[0], a.label() + " on screen at " + size[0] + "x" + size[1]);
                for (Control b : view.controls)
                    assertTrue(a == b || a.right() <= b.x() || b.right() <= a.x() || a.bottom() <= b.y() || b.bottom() <= a.y(), a.label() + " over " + b.label());
            }
        }
    }

    // --- player window

    @Test void playerWindowNamesTheServices() {
        net.fake(Service.SIMPLE_VOICE_CHAT, STEVE); net.fake(Service.LABY, STEVE);
        draw(new PlayerVoiceView(voice, host, STEVE, "Steve"));
        assertTrue(g.drew("Verbunden über: Simple Voice Chat, Laby Voice"), g.texts.toString());
        net.fake(Service.PLASMO_VOICE, STEVE);
        g = new FakeGraphics();
        var small = new PlayerVoiceView(voice, host, STEVE, "Steve");
        small.render(g, 320, 240, -1, -1);
        assertTrue(g.drew("Verbunden über: SVC, PLASMO, LABY"), "short names instead of a cut text");
        for (Control control : small.controls) assertTrue(control.bottom() <= 240, control.label());
        draw(new PlayerVoiceView(voice, host, ALEX, "Alex"));
        assertFalse(g.drew("Verbunden über"));
    }

    // --- HUD

    private static VoicePlatform.Peer peer(UUID id, String name) { return new VoicePlatform.Peer(id, name, 0, 64, 5, false, true, OptionalInt.empty()); }

    @Test void speakersShowTheirBadgesAndOnlyChannelMembersStayWhileSilent() throws Exception {
        platform.server = Optional.of(new VoicePlatform.Server("play.example.net", "203.0.113.5"));
        platform.listener = Optional.of(new VoicePlatform.Listener(ME, 0, 64, 0, 0, 0, 1, false));
        platform.players = List.of(peer(STEVE, "Steve"), peer(ALEX, "Alex"));
        voice.tick(); // the server is known now: connections stay
        net.fake(Service.SIMPLE_VOICE_CHAT, STEVE, ALEX);
        var laby = net.laby("Bauteam"); laby.players.add(STEVE);
        voice.tick();
        assertEquals(List.of(), VoiceHudContent.build(voice, true, () -> "V").people(), "nobody talks");
        net.labySwitch(laby, ME, "Me", Connections.id("Bauteam")); net.labySwitch(laby, STEVE, "Steve", Connections.id("Bauteam"));
        voice.tick();
        var content = VoiceHudContent.build(voice, true, () -> "V");
        assertEquals(List.of("Steve"), content.people().stream().map(VoiceClient.Nearby::name).toList(), "Alex is nearby, but not in the channel");
        assertEquals(List.of(List.of(ServiceBadge.SIMPLE, ServiceBadge.LABY)), content.badges());
        config.hideInactive = false;
        assertEquals(2, VoiceHudContent.build(voice, true, () -> "V").people().size());
        VoiceHudContent.draw(g, config, content, id -> new float[7]);
        assertTrue(g.textures.containsAll(List.of(ServiceBadge.SIMPLE.texture(), ServiceBadge.LABY.texture())));
    }

    @Test void theHudIsWideEnoughForTheBadges() {
        config.showIndicatorText = false;
        var with = VoiceHudContent.preview(config, "V");
        assertEquals(List.of(List.of(ServiceBadge.SIMPLE, ServiceBadge.LABY), List.of(ServiceBadge.LABY)), with.badges(), "the sample shows them");
        int width = VoiceHudContent.width(g, config, with);
        config.showServiceTags = false;
        var without = VoiceHudContent.preview(config, "V");
        assertEquals(List.of(List.of(), List.of()), without.badges());
        // Steve's row is the widest one: his two badges with a gap before each
        assertEquals(VoiceHudContent.width(g, config, without) + 14 + 18 + 2 * VoiceHudContent.BADGE_GAP, width);
        VoiceHudContent.draw(g, config, without, id -> new float[7]);
        assertFalse(g.textures.contains(ServiceBadge.LABY.texture()));
    }

    // --- settings

    @Test void settingsForAllServicesAndTheirTags() {
        var settings = new SettingsGroup("lumoravoice.setting.");
        VoiceSettings.register(settings, config, () -> voice, host, () -> { });
        var keys = settings.all().stream().map(Setting::key).toList();
        assertEquals(keys.indexOf("service") + 1, keys.indexOf("all_services"));
        assertEquals(keys.indexOf("tab_icons") + 1, keys.indexOf("service_tags"));
        net.fake(Service.LABY);
        for (String key : List.of("all_services", "service_tags")) {
            @SuppressWarnings("unchecked") var setting = (Setting<Boolean>) settings.get(key).orElseThrow();
            assertTrue(setting.get(), key + " is on by default");
            setting.set(false);
        }
        assertFalse(config.allServices || config.showServiceTags);
        assertTrue(voice.connected(), "changing it does not drop the connection");
    }
}
