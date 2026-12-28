package dev.lumora.core.social;

import dev.lumora.api.i18n.Translations;
import dev.lumora.api.render.HudGraphics;
import dev.lumora.social.Conv;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMetas;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

/**
 * What the friends widget shows. {@link #refresh} asks for nothing and builds the rows again only after a change (the
 * {@link SocialClient#revision}, who is on this server, the settings, the language), at most twice a second, and
 * every half minute for the times in the texts.
 */
public final class HudFriends {
    /** @param count most rows */
    public record Options(int count, boolean onlyOnline, boolean onlyFavorites, boolean hereFirst, boolean activity) {
    }

    /** @param color of the name, 0 for the usual one */
    public record Row(String uuid, String name, String line, int color, int dot) {
    }

    /** Color of the second text of a row. */
    public static final int MUTED = SocialUi.MUTED;
    private static final long BUILD_MS = 500;
    private static final long TIMES_MS = 30_000;

    private final Supplier<LumoraSocial> social;
    private SocialUi ui;
    private LumoraSocial from;
    private Options options;
    private Set<String> here;
    private long revision;
    private long builtAt;
    private int builds;
    private int online;
    private int total;
    private List<Row> rows = List.of();

    public HudFriends(Supplier<LumoraSocial> social) {
        this.social = social;
    }

    /** Client thread, every tick; true if the rows are new. */
    public boolean refresh(Options o, long now) {
        LumoraSocial s = social.get();
        SocialClient c = s == null ? null : s.client();
        if (c == null) {
            boolean had = !rows.isEmpty() || total != 0;
            rows = List.of();
            online = total = 0;
            from = null;
            return had;
        }
        if (s != from) {
            from = s;
            ui = new SocialUi(s);
            options = null;
        }
        boolean chosen = !o.equals(options);
        if (!chosen && now - builtAt < BUILD_MS && now >= builtAt) {
            return false;
        }
        boolean language = ui.texts.frame();
        Set<String> onServer = s.serverPlayers().uuids();
        if (!chosen && !language && c.revision() == revision && onServer == here && now - builtAt < TIMES_MS && now >= builtAt) {
            return false;
        }
        options = o;
        here = onServer;
        revision = c.revision();
        builtAt = now;
        builds++;
        build(c.friends(), c.metas());
        return true;
    }

    private void build(List<Friend> friends, FriendMetas metas) {
        List<Friend> wanted = new ArrayList<>();
        int on = 0;
        for (Friend f : friends) {
            on += f.presence.online() ? 1 : 0;
            if ((f.presence.online() || !options.onlyOnline) && (!options.onlyFavorites || metas.of(f.profile.uuid).favorite)) {
                wanted.add(f);
            }
        }
        Comparator<Friend> order = FriendRows.order(metas);
        wanted.sort(options.hereFirst ? Comparator.<Friend>comparingInt(f -> here.contains(f.profile.uuid) ? 0 : 1).thenComparing(order)
                : order);
        List<Row> next = new ArrayList<>();
        for (Friend f : wanted.subList(0, Math.min(options.count, wanted.size()))) {
            next.add(new Row(f.profile.uuid, f.profile.name, options.activity ? ui.friendLine(f) : "", metas.of(f.profile.uuid).color,
                    SocialUi.presenceColor(f.presence)));
        }
        rows = next;
        online = on;
        total = friends.size();
    }

    public List<Row> rows() {
        return rows;
    }

    /** "4/12": friends online and all. */
    public String count() {
        return online + "/" + total;
    }

    /** Rows for the HUD editor without friends to show. */
    public static List<Row> sample(Translations t, Options o) {
        List<Row> all = List.of(
                new Row("", "Steve", o.activity ? t.translate("lumora.social.presence.multiplayer") : "", 0, SocialUi.OK),
                new Row("", "Alex", o.activity ? t.translate("lumora.social.presence.afk") : "", 0, SocialUi.WARN),
                new Row("", "Notch", o.activity ? t.translate("lumora.social.presence.launcher") : "", 0, SocialUi.OK));
        return all.subList(0, Math.min(o.count, all.size()));
    }

    /** {@code text}, cut to {@code max} pixels. */
    public static String fit(HudGraphics g, String text, int max) {
        return SocialUi.fit(g, text, max, false);
    }

    /** Opens the chat with a friend. */
    public void open(Row row) {
        LumoraSocial s = social.get();
        SocialClient c = s == null ? null : s.client();
        if (c != null && c.self() != null && c.friend(row.uuid) != null) {
            s.openConversation(Conv.dm(c.self().uuid, row.uuid));
        }
    }

    /** How often the rows were built (tests). */
    int builds() {
        return builds;
    }
}
