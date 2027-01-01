package dev.lumora.core.browser;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.Platform;
import dev.lumora.core.social.Faces;
import dev.lumora.core.worlds.FriendWorlds;
import dev.lumora.core.worlds.ShareSettings;
import dev.lumora.core.worlds.WorldHostPlatform.GuestMode;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.Privacy;
import dev.lumora.social.model.Profile;
import dev.lumora.social.model.SharedWorld;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Sharing the own world with friends: first who may join and what guests can do, then, while it is shared, everybody who
 * is in it, who is invited, and the friends who could be.
 */
public final class WorldShareView extends BrowserView {
    private static final int LINE = 20;
    private static final int GAP = 6;
    private static final int FACE = 20;

    private enum Part { GUEST, INVITED, FRIEND }

    private record Row(Part part, Profile profile) {
    }

    private final FriendWorlds worlds;
    private final SocialClient client;
    private List<Row> rows = List.of();

    public WorldShareView(Platform platform, BrowserPlatform game, FriendWorlds worlds) {
        super(platform, game);
        this.worlds = worlds;
        this.client = worlds.client();
    }

    @Override
    String title() {
        return t("Mit Freunden spielen", "Play with friends");
    }

    @Override
    void content(HudGraphics g, int left, int right, int top, int bottom, int mx, int my) {
        int w = Math.min(right - left, 620);
        int x = left + (right - left - w) / 2;
        int y = settings(g, x, x + w, top, mx, my);
        if (worlds.sharing()) {
            super.content(g, x, x + w, y + 2, bottom, mx, my);
            return;
        }
        for (String line : wrap(g, t("Deine Freunde spielen in deiner Welt mit, solange du darin bist. Sie brauchen Lumora und dieselbe Minecraft-Version. "
                + "Alles läuft über den Lumora-Server: Niemand sieht deine Adresse, und du musst nichts am Router einstellen.",
                "Your friends play in your world as long as you are in it. They need Lumora and the same Minecraft version. "
                + "Everything runs through the Lumora server: nobody sees your address, and there is nothing to set up on your router."), w)) {
            g.text(line, x, y + 6, MUTED, false);
            y += 11;
        }
    }

    /** The choices, as many in a line as fit; returns where they end. */
    private int settings(HudGraphics g, int x, int right, int y, int mx, int my) {
        ShareSettings s = worlds.settings();
        int most = worlds.mostGuests();
        int max = Math.min(s.max(), most);
        List<Choice> all = new ArrayList<>();
        all.add(new Choice(t("Alle Freunde", "All friends"), s.friends(), () -> worlds.settings(s.withFriends(!s.friends()))));
        all.add(new Choice(t("Weltname sichtbar", "Show world name"), s.showName(), () -> worlds.settings(s.withName(!s.showName()))));
        all.add(new Choice(t("Höchstens ", "At most ") + max + (max == 1 ? t(" Gast", " guest") : t(" Gäste", " guests")), null,
                () -> worlds.settings(s.withMax(max % most + 1))));
        if (worlds.modesOpen()) {
            all.add(new Choice(t("Gäste: ", "Guests: ") + modeName(s.mode()), null,
                    () -> worlds.settings(s.withMode(GuestMode.values()[(s.mode().ordinal() + 1) % GuestMode.values().length]))));
        }
        if (worlds.rulesOpen()) {
            all.add(new Choice(t("Cheats für Gäste", "Cheats for guests"), s.cheats(), () -> worlds.settings(s.withCheats(!s.cheats()))));
        }
        int cx = x;
        for (Choice c : all) {
            int w = g.textWidth(c.label) + (c.on == null ? 16 : 34);
            if (cx > x && cx + w > right) {
                cx = x;
                y += LINE + GAP;
            }
            if (c.on == null) {
                button(g, cx, y, w, LINE, c.label, Style.SECONDARY, mx, my, c.action);
            } else {
                toggle(g, cx + w, y, LINE, c.label, c.on, mx, my, c.action);
            }
            cx += w + GAP;
        }
        y += LINE + GAP;
        String hidden = hidden(s);
        if (hidden != null) {
            for (String line : wrap(g, hidden, right - x)) {
                g.text(line, x, y, WARN, false);
                y += 11;
            }
            y += 3;
        }
        return y;
    }

    /** @param on null for a button that goes through several values */
    private record Choice(String label, Boolean on, Runnable action) {
    }

    private String modeName(GuestMode m) {
        return switch (m) {
            case SURVIVAL -> t("Überleben", "Survival");
            case CREATIVE -> t("Kreativ", "Creative");
            case ADVENTURE -> t("Abenteuer", "Adventure");
        };
    }

    /** Why friends do not see the world, or null. */
    private String hidden(ShareSettings s) {
        if ("invisible".equals(client.presenceMode())) {
            return t("Du bist unsichtbar: Niemand sieht deine Welt, und du kannst niemanden einladen.",
                    "You are invisible: nobody sees your world, and you cannot invite anybody.");
        }
        Privacy p = client.privacy();
        if (s.friends() && p != null && (p.level(Privacy.Key.SERVER) == Privacy.Level.NOBODY || p.level(Privacy.Key.ONLINE) == Privacy.Level.NOBODY)) {
            return t("Nach deinen Privatsphäre-Einstellungen sieht niemand, wo du spielst. Deshalb sehen nur Eingeladene die Welt.",
                    "Your privacy settings hide where you play. So only friends you invite see the world.");
        }
        return null;
    }

    // ------------------------------------------------------------------ friends, while it is shared

    @Override
    int toolbar(HudGraphics g, int left, int right, int y, int h, int mx, int my) {
        SharedWorld w = client.sharedWorld();
        String n = w == null ? t("Keine Verbindung", "No connection") : w.guests().size() + "/" + w.max() + t(" Gäste", " guests");
        int tw = g.textWidth(n);
        g.text(n, right - tw, y + (h - 8) / 2, w == null ? WARN : OK, false);
        return right - tw - 10;
    }

    @Override
    int rowCount() {
        SharedWorld w = client.sharedWorld();
        List<Row> now = new ArrayList<>();
        if (w != null) {
            Set<String> there = new HashSet<>();
            for (Profile p : w.guests()) {
                there.add(p.uuid);
                add(now, Part.GUEST, p);
            }
            for (Profile p : w.invited()) {
                if (there.add(p.uuid)) {
                    add(now, Part.INVITED, p);
                }
            }
            for (Friend f : client.friends()) {
                if (f.presence.online() && there.add(f.profile.uuid)) {
                    add(now, Part.FRIEND, f.profile);
                }
            }
        }
        rows = now;
        if (selected >= rows.size()) {
            selected = rows.size() - 1;
        }
        return rows.size();
    }

    private void add(List<Row> to, Part part, Profile p) {
        if (matches(p.name)) {
            to.add(new Row(part, p));
        }
    }

    @Override
    String emptyText() {
        return client.sharedWorld() == null ? t("Lumora verbindet sich neu …", "Lumora is reconnecting …")
                : t("Gerade ist kein Freund online", "No friend is online right now");
    }

    @Override
    int rowH() {
        return 30;
    }

    @Override
    void drawRow(HudGraphics g, int index, int x, int y, int w, int h, boolean hover, int mx, int my) {
        Row r = rows.get(index);
        Faces.draw(g, r.profile.uuid, r.profile.name, x + 6, y + (h - FACE) / 2, FACE);
        String label = switch (r.part) {
            case GUEST -> t("Entfernen", "Remove");
            case INVITED -> t("Zurücknehmen", "Take back");
            case FRIEND -> t("Einladen", "Invite");
        };
        int bw = g.textWidth(label) + 16;
        int bx = x + w - 6 - bw;
        button(g, bx, y + (h - 16) / 2, bw, 16, label, r.part == Part.FRIEND ? Style.PRIMARY : Style.SECONDARY, mx, my, () -> act(r));
        int tx = x + 12 + FACE;
        g.text(fit(g, r.profile.name, bx - tx - 6), tx, y + 6, TEXT, false);
        g.text(fit(g, switch (r.part) {
            case GUEST -> t("spielt mit", "is playing with you");
            case INVITED -> t("eingeladen", "invited");
            case FRIEND -> worlds.settings().friends() ? t("kann beitreten", "can join") : t("nicht eingeladen", "not invited");
        }, bx - tx - 6), tx, y + 17, r.part == Part.GUEST ? OK : MUTED, false);
    }

    private void act(Row r) {
        if (r.part == Part.FRIEND) {
            worlds.invite(r.profile.uuid);
        } else {
            worlds.remove(r.profile.uuid);
        }
    }

    /** Only the button acts: a double click or Enter must not send anybody away. */
    @Override
    void activate(int index) {
        if (index >= 0 && index < rows.size() && rows.get(index).part == Part.FRIEND) {
            act(rows.get(index));
        }
    }

    @Override
    void bottomButtons(HudGraphics g, int x, int y, int h, int maxX, int mx, int my) {
        if (worlds.sharing()) {
            buttonRow(g, List.of(new BarButton(t("Nicht mehr teilen", "Stop sharing"), t("Beenden", "Stop"), Style.DANGER, worlds::stopSharing)),
                    x, y, h, maxX, mx, my);
        } else if (worlds.canShare()) {
            buttonRow(g, List.of(new BarButton(t("Welt teilen", "Share world"), t("Teilen", "Share"), Style.PRIMARY, worlds::share)),
                    x, y, h, maxX, mx, my);
        } else {
            g.text(fit(g, t("Keine Verbindung zum Lumora-Server", "No connection to the Lumora server"), maxX - x), x, y + 6, WARN, false);
        }
    }
}
