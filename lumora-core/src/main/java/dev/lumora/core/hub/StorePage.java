package dev.lumora.core.hub;

import dev.lumora.api.addon.AddonDependency;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.api.render.TextureRef;
import dev.lumora.core.Platform;
import dev.lumora.core.addon.AddonManager;
import dev.lumora.core.addon.AddonStore;
import dev.lumora.core.addon.StoreCatalog;
import dev.lumora.core.addon.StoreTexts;
import dev.lumora.core.addon.VersionSupport;
import dev.lumora.core.theme.LumoraTheme;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The hub's page "Addon-Store": the addons of Lumora's server as cards with install, update and remove buttons. Draws
 * the finished {@link AddonStore.Snapshot}; downloads and files are the store's own business.
 */
final class StorePage {
    static final int CARD_H = 76;
    private static final int GAP = 8;
    private static final int BUTTON_H = 14;
    /** The question "really remove?" goes away after this time. */
    static final long CONFIRM_MS = 4000;
    /** A double click on the bin is no answer to the question. */
    static final long CONFIRM_DELAY_MS = 350;
    private static final int UPLOADS_PER_FRAME = 3;

    private final HubView hub;
    private final AddonStore store;
    private final StoreTexts texts;
    private final Platform platform;
    /** Uploaded icons by hash; false if this Minecraft version cannot show them. */
    private final Map<String, Boolean> uploaded = new HashMap<>();
    private int uploads;
    private String confirm;
    private long confirmSince;

    StorePage(HubView hub, AddonStore store, Platform platform) {
        this.hub = hub;
        this.store = store;
        this.texts = store.texts();
        this.platform = platform;
    }

    /** Number in the sidebar: the updates (yellow) or else all addons of the store, none until it is loaded. */
    String badge() {
        AddonStore.Snapshot s = store.snapshot();
        return s.updates() > 0 ? "§e" + s.updates() : s.loaded() ? String.valueOf(s.items().size()) : null;
    }

    String title() {
        return texts.text("title", "Addon store");
    }

    String count(int shown) {
        return shown == 1 ? texts.text("count.one", "1 addon") : texts.text("count.many", "%s addons", shown);
    }

    String searchHint() {
        return texts.text("search", "Search addons…");
    }

    /** The addons matching the search (name, description, author or id). */
    List<AddonStore.Item> shown(String search) {
        String q = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        List<AddonStore.Item> all = store.snapshot().items();
        if (q.isEmpty()) {
            return all;
        }
        return all.stream().filter(i -> i.id().contains(q) || i.addon().name().toLowerCase(Locale.ROOT).contains(q)
                || i.addon().description().toLowerCase(Locale.ROOT).contains(q)
                || String.join(" ", i.addon().authors()).toLowerCase(Locale.ROOT).contains(q)).toList();
    }

    /** Draws the page; returns the height used. */
    int render(HudGraphics g, int x, int y, int w, List<AddonStore.Item> items, int mx, int my) {
        store.viewed();
        uploads = 0;
        if (confirm != null && Math.abs(System.currentTimeMillis() - confirmSince) > CONFIRM_MS) {
            confirm = null;
        }
        int y0 = y;
        AddonStore.Snapshot s = store.snapshot();
        y = header(g, x, y, w, s, mx, my);
        if (items.isEmpty()) {
            String text = !s.loaded() ? s.offline() ? null : texts.text("loading", "Loading the addon store…")
                    : s.items().isEmpty() ? texts.text("empty", "There are no addons in the store yet.")
                    : texts.text("nothing_found", "No addon found.");
            return (text == null ? y : lines(g, text, x, y, w, HubView.MUTED)) - y0;
        }
        int cols = w >= 2 * 180 + GAP ? 2 : 1;
        int cw = (w - (cols - 1) * GAP) / cols;
        for (int i = 0; i < items.size(); i++) {
            int cx = x + (i % cols) * (cw + GAP);
            int cy = y + (i / cols) * (CARD_H + GAP);
            if (cy + CARD_H >= hub.contentTop - 4 && cy <= hub.contentBottom + 4) {
                card(g, items.get(i), cx, cy, cw, mx, my);
            }
        }
        y += (items.size() + cols - 1) / cols * (CARD_H + GAP);
        y = lines(g, texts.text("restart_hint", "New addons and updates are active after restarting the game."), x, y, w, HubView.DIM);
        return y + 2 - y0;
    }

    private static int lines(HudGraphics g, String text, int x, int y, int w, int color) {
        for (String l : HubView.wrap(g, text, w)) {
            g.text(l, x, y, color, false);
            y += 10;
        }
        return y;
    }

    /** Connection note, the switch for the notifications and "update all". */
    private int header(HudGraphics g, int x, int y, int w, AddonStore.Snapshot s, int mx, int my) {
        if (s.offline()) {
            y = lines(g, s.loaded() ? texts.text("offline", "Store not reachable, showing the last known list.")
                    : texts.text("offline_empty", "Store not reachable. It is tried again automatically."), x, y, w, HubView.WARN) + 4;
        }
        boolean on = store.notifications();
        String label = HubView.trim(g, texts.text("notifications", "Notifications"), w - 30);
        int lw = g.textWidth(label) + 28;
        boolean hover = hub.visible(my) && HubView.in(mx, my, x, y, lw, 14);
        g.text(label, x, y + 3, hover ? HubView.TEXT : HubView.MUTED, false);
        HubView.switchControl(g, x + lw, y, on);
        hub.hit(x, y, lw, 14, () -> store.setNotifications(!on));
        if (hover) {
            hub.offerTip("store-notifications", () -> new HubView.Tip(texts.text("notifications", "Notifications"),
                    HubView.wrap(g, texts.text("notifications.hint", "Tells you about new addons and updates while you play."), 170)));
        }
        if (s.updates() > 1) {
            String all = texts.text("update_all", "Update all");
            int bw = Math.min(w, g.textWidth(all) + 16);
            if (lw + 8 + bw > w) {
                y += 18; // narrow window: below the switch
            }
            hub.button(g, x + w - bw, y, bw, BUTTON_H, all, true, mx, my, store::updateAll);
        }
        return y + 20;
    }

    private void card(HudGraphics g, AddonStore.Item item, int x, int y, int w, int mx, int my) {
        int h = CARD_H;
        AddonStore.State state = store.state(item);
        boolean hover = hub.visible(my) && HubView.in(mx, my, x, y, w, h);
        g.roundedRect(x, y, w, h, 5, hover ? 0xFF344150 : HubView.BORDER);
        g.roundedRect(x + 1, y + 1, w - 2, h - 2, 4, hover ? HubView.CARD_HOVER : HubView.CARD);
        icon(g, item, x + 8, y + 8);
        int tx = x + 48;
        int tw = w - 56;

        String badge = state == AddonStore.State.UPDATE ? texts.text("badge.update", "UPDATE")
                : item.fresh() && state != AddonStore.State.INCOMPATIBLE ? texts.text("badge.new", "NEW") : null;
        int nameW = tw;
        if (badge != null) {
            int bw = HubView.spacedWidth(g, badge) + 8;
            g.roundedRect(x + w - 8 - bw, y + 5, bw, 11, 5, LumoraTheme.alpha(LumoraTheme.accent(), 0x70));
            HubView.spaced(g, badge, x + w - 8 - bw + 4, y + 7, HubView.TEXT);
            nameW -= bw + 4;
        }
        g.text(HubView.trim(g, "§l" + item.addon().name(), nameW), tx, y + 7, HubView.TEXT, false);

        boolean failed = item.failure() != null && state != AddonStore.State.INSTALLING;
        List<String> lines = HubView.wrap(g, failed ? texts.error(item.failure()) : item.addon().description().replace('\n', ' '), tw);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            String l = i == 1 && lines.size() > 2 ? lines.get(1) + " …" : lines.get(i);
            g.text(HubView.trim(g, l, tw), tx, y + 19 + i * 9, failed ? HubView.WARN : HubView.MUTED, false);
        }
        g.text(HubView.trim(g, version(item, state), tw), tx, y + 41, HubView.DIM, false);

        int by = y + h - 7 - BUTTON_H;
        int left = bottom(g, item, state, x + 8, by, x + w - 8, mx, my);
        String facts = texts.size(item.release().size()) + " · " + (item.addon().downloads() == 1
                ? texts.text("downloads.one", "1 download") : texts.text("downloads.many", "%s downloads", item.addon().downloads()));
        if (state != AddonStore.State.INSTALLING && left - 6 - (x + 8) > 24) {
            g.text(HubView.trim(g, facts, left - 6 - (x + 8)), x + 8, by + 3, HubView.DIM, false);
        }
        if (hover && my < by) {
            // not over the buttons: on a small screen the window would cover them
            hub.offerTip("store:" + item.id(), () -> tip(g, item, state));
        }
    }

    /** "v1.0 → v1.2 · Lumora", or what happens to a removed addon. */
    private String version(AddonStore.Item item, AddonStore.State state) {
        if (item.leaving()) {
            return texts.text("leaving", "Removed, runs until the restart");
        }
        String v = "v" + item.release().version();
        if (state == AddonStore.State.UPDATE) {
            v = "v" + item.installed() + " → " + v;
        } else if (item.installed() != null) {
            v = "v" + item.installed();
        }
        return v + (item.addon().authors().isEmpty() ? "" : " · " + String.join(", ", item.addon().authors()));
    }

    /** Buttons, state or progress at the bottom of a card, from the right; returns where they begin. */
    private int bottom(HudGraphics g, AddonStore.Item item, AddonStore.State state, int left, int y, int right, int mx, int my) {
        String id = item.id();
        if (state == AddonStore.State.INSTALLING) {
            float p = store.progress(id);
            String label = texts.text("state.installing", "Installing… %s%%", Math.round(p * 100));
            int lw = g.textWidth(label);
            g.text(HubView.trim(g, label, right - left), left, y + 3, HubView.TEXT, false);
            int bx = left + lw + 8;
            if (right - bx > 20) {
                g.roundedRect(bx, y + 5, right - bx, 4, 2, 0xFF242C38);
                g.roundedRect(bx, y + 5, Math.max(4, Math.round((right - bx) * p)), 4, 2, LumoraTheme.accent());
            }
            return left;
        }
        if (id.equals(confirm)) {
            // second click: really remove
            String ask = HubView.trim(g, texts.text("remove.confirm", "Really remove?"), right - left - 16);
            int bw = g.textWidth(ask) + 16;
            int bx = right - bw;
            boolean over = hub.visible(my) && HubView.in(mx, my, bx, y, bw, BUTTON_H);
            g.roundedRect(bx, y, bw, BUTTON_H, 4, over ? HubView.OFF_HOVER : HubView.OFF);
            g.centeredText(ask, bx + bw / 2 + 1, y + 3, HubView.TEXT, false);
            hub.hit(bx, y, bw, BUTTON_H, () -> {
                if (System.currentTimeMillis() - confirmSince >= CONFIRM_DELAY_MS) {
                    confirm = null;
                    store.remove(id);
                }
            });
            return bx;
        }
        int end = right;
        if (item.removable()) {
            int bx = end - BUTTON_H;
            boolean over = hub.visible(my) && HubView.in(mx, my, bx, y, BUTTON_H, BUTTON_H);
            g.roundedRect(bx, y, BUTTON_H, BUTTON_H, 4, over ? HubView.OFF : 0xFF242C38);
            HubGlyphs.draw(g, "trash", bx + 3, y + 2, over ? HubView.TEXT : HubView.MUTED);
            hub.hit(bx, y, BUTTON_H, BUTTON_H, () -> {
                confirm = id;
                confirmSince = System.currentTimeMillis();
                if (!item.requiredBy().isEmpty()) {
                    hub.toast(texts.text("remove.needed", "Needed by: %s", String.join(", ", item.requiredBy())));
                }
            });
            end = bx - 4;
        }
        boolean action = state == AddonStore.State.AVAILABLE || state == AddonStore.State.UPDATE;
        String label = switch (state) {
            case AVAILABLE -> item.failure() != null ? texts.text("action.retry", "Try again") : texts.text("action.install", "Install");
            case UPDATE -> item.failure() != null ? texts.text("action.retry", "Try again") : texts.text("action.update", "Update");
            case RESTART -> texts.text("state.restart", "Active after restart");
            case BUILT_IN -> texts.text("state.built_in", "Built in");
            case INCOMPATIBLE -> texts.text("state.incompatible", "Not compatible");
            default -> texts.text("state.installed", "Installed");
        };
        label = HubView.trim(g, label, end - left - 16);
        int bw = g.textWidth(label) + 16;
        int bx = end - bw;
        if (action) {
            hub.button(g, bx, y, bw, BUTTON_H, label, true, mx, my, () -> store.install(id));
        } else {
            g.roundedRect(bx, y, bw, BUTTON_H, 4, 0xFF242C38);
            g.centeredText(label, bx + bw / 2 + 1, y + 3, state == AddonStore.State.INCOMPATIBLE ? HubView.WARN
                    : state == AddonStore.State.RESTART ? HubView.MUTED : HubView.OK, false);
        }
        return bx;
    }

    // --- hover window

    private HubView.Tip tip(HudGraphics g, AddonStore.Item item, AddonStore.State state) {
        int max = Math.min(210, hub.screenWidth - 24);
        String name = item.addon().name();
        StoreCatalog.Release r = item.release();
        List<String> fixed = new ArrayList<>();
        if (item.failure() != null && state != AddonStore.State.INSTALLING) {
            add(fixed, g, "§6", texts.error(item.failure()), max);
        }
        if (item.unfit() != null) {
            add(fixed, g, "§6", texts.reason(item.unfit(), name), max);
        }
        List<String> rights = r.permissions().stream().map(texts::permission).toList();
        add(fixed, g, "", rights.isEmpty() ? texts.text("tip.permissions.none", "Needs no special permissions.")
                : texts.text("tip.permissions", "May: %s", String.join(", ", rights)), max);
        List<String> mc = r.descriptor().minecraftVersions();
        add(fixed, g, "", texts.text("tip.minecraft", "Minecraft: %s", mc.contains("*") ? texts.text("tip.minecraft.all", "all versions")
                : String.join(", ", mc)), max);
        List<String> needs = r.descriptor().dependencies().stream().filter(d -> !d.id().equals(AddonManager.API_ID))
                .map(AddonDependency::id).map(this::nameOf).toList();
        if (!needs.isEmpty()) {
            add(fixed, g, "", texts.text("tip.needs", "Also needs: %s", String.join(", ", needs)), max);
        }
        if (VersionSupport.thirdParty(r.descriptor())) {
            add(fixed, g, "§7", item.addon().authors().isEmpty() ? texts.text("tip.third_party.unknown", "Not made by Lumora.")
                    : texts.text("tip.third_party", "Made by %s, not by Lumora.", String.join(", ", item.addon().authors())), max);
        }
        // description and notes share the lines the screen has left
        int room = Math.max(2, (hub.screenHeight - 8 - 18) / 10 - fixed.size());
        List<String> notes = new ArrayList<>();
        if (!r.notes().isBlank()) {
            notes.add("§f" + texts.text("tip.notes", "New in %s:", r.version()));
            add(notes, g, "", r.notes(), max);
        }
        List<String> description = new ArrayList<>();
        add(description, g, "", item.addon().description(), max);
        int forNotes = notes.isEmpty() ? 0 : Math.max(room - description.size(), Math.min(notes.size(), room / 2));
        List<String> out = new ArrayList<>(limit(description, room - Math.min(forNotes, notes.size())));
        out.addAll(limit(notes, forNotes));
        out.addAll(fixed);
        return new HubView.Tip(name + " " + r.version(), out);
    }

    private static void add(List<String> out, HudGraphics g, String color, String text, int max) {
        if (text.isBlank()) {
            return;
        }
        for (String l : HubView.wrap(g, text, max)) {
            out.add(color + HubView.trim(g, l, max));
        }
    }

    /** At most {@code max} lines; the last one shows that there is more. */
    static List<String> limit(List<String> lines, int max) {
        if (lines.size() <= max) {
            return lines;
        }
        List<String> out = new ArrayList<>(lines.subList(0, Math.max(0, max)));
        if (!out.isEmpty()) {
            out.set(out.size() - 1, out.get(out.size() - 1) + " …");
        }
        return out;
    }

    private String nameOf(String id) {
        return store.snapshot().items().stream().filter(i -> i.id().equals(id)).map(i -> i.addon().name()).findFirst().orElse(id);
    }

    // --- icons

    private void icon(HudGraphics g, AddonStore.Item item, int x, int y) {
        String sha = item.addon().icon();
        Boolean there = sha == null ? null : uploaded.get(sha);
        if (sha != null && there == null && uploads < UPLOADS_PER_FRAME) {
            int[] pixels = store.icon(sha);
            if (pixels != null) {
                uploads++;
                there = platform.uploadTexture(path(sha), AddonStore.ICON_SIZE, AddonStore.ICON_SIZE, pixels);
                uploaded.put(sha, there);
            }
        }
        if (Boolean.TRUE.equals(there)) {
            g.texture(new TextureRef("lumora", path(sha)), x, y, 32, 32, AddonStore.ICON_SIZE, AddonStore.ICON_SIZE);
        } else {
            HubIcons.draw(g, HubIcons.forAddon(item.id()), x, y, 32);
        }
    }

    private static String path(String sha) {
        return "addon-store/" + sha.substring(0, 32);
    }

    /** The hub is closed: frees the icons. */
    void removed() {
        uploaded.forEach((sha, there) -> {
            if (there) {
                platform.releaseTexture(path(sha));
            }
        });
        uploaded.clear();
        confirm = null;
    }
}
