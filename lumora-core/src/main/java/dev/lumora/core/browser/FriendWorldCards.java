package dev.lumora.core.browser;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.social.Faces;
import dev.lumora.core.worlds.FriendWorlds;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.FriendWorld;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** The worlds of friends above the server list, side by side; the ones that do not fit are counted. */
final class FriendWorldCards {
    private static final int H = 30;
    private static final int GAP = 6;
    private static final int MIN_W = 150;

    private FriendWorldCards() {
    }

    /** Draws them from {@code top}; returns where the list begins. */
    static int draw(BrowserView view, HudGraphics g, int left, int right, int top, int mx, int my) {
        FriendWorlds worlds = FriendWorlds.get();
        if (worlds == null || !worlds.canJoin() || worlds.client().status() != SocialClient.Status.ONLINE) {
            return top;
        }
        List<Map.Entry<String, FriendWorld>> all = worlds.client().worlds().entrySet().stream()
                .sorted(Comparator.comparingInt(e -> e.getValue().invited() ? 0 : worlds.fits(e.getValue()) ? 1 : 2)).toList();
        if (all.isEmpty()) {
            return top;
        }
        int fit = Math.max(1, (right - left + GAP) / (MIN_W + GAP));
        int n = Math.min(all.size(), fit);
        String rest = all.size() > n ? "+" + (all.size() - n) : "";
        int room = right - left - (rest.isEmpty() ? 0 : g.textWidth(rest) + GAP);
        int w = Math.min(260, (room - GAP * (n - 1)) / n);
        int x = left;
        for (Map.Entry<String, FriendWorld> e : all.subList(0, n)) {
            card(view, worlds, g, e.getKey(), e.getValue(), x, top, w, mx, my);
            x += w + GAP;
        }
        if (!rest.isEmpty()) {
            g.text(rest, x, top + (H - 8) / 2, BrowserView.MUTED, false);
        }
        return top + H + GAP;
    }

    private static void card(BrowserView view, FriendWorlds worlds, HudGraphics g, String uuid, FriendWorld world, int x, int y, int w,
            int mx, int my) {
        boolean can = worlds.fits(world) && !world.full();
        boolean hover = mx >= x && mx < x + w && my >= y && my < y + H;
        g.card(x, y, w, H, 4, hover ? BrowserView.ROW_HOVER : BrowserView.ROW, world.invited() ? BrowserView.OK : BrowserView.BORDER);
        Faces.draw(g, uuid, worlds.client().nameOf(uuid), x + 5, y + 5, 20);
        int play = 18;
        view.playButton(g, x + w - 5 - play, y + (H - play) / 2, play, can, mx, my, () -> worlds.join(uuid));
        int tx = x + 31;
        int room = Math.max(10, x + w - 11 - play - tx);
        String title = world.name().isEmpty() ? worlds.label(uuid) : world.name() + " · " + worlds.client().nameOf(uuid);
        g.text(BrowserView.fit(g, title, room), tx, y + 6, BrowserView.TEXT, false);
        String players = world.players() + view.t(" im Spiel", " playing");
        String line = !worlds.fits(world) ? view.t("braucht Minecraft ", "needs Minecraft ") + world.version()
                : world.full() ? view.t("voll · ", "full · ") + players : world.invited() ? view.t("Du bist eingeladen · ", "You are invited · ") + players : players;
        g.text(BrowserView.fit(g, line, room), tx, y + 17, can ? BrowserView.MUTED : BrowserView.DIM, false);
    }
}
