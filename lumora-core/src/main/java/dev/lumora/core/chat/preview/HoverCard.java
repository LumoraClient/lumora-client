package dev.lumora.core.chat.preview;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.text.ClickInfo;
import dev.lumora.core.theme.LumoraTheme;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * The card next to the mouse over clickable chat text: what a click does (the whole link or command) and the picture
 * behind a link. With shift the picture fills the screen.
 */
public final class HoverCard {
    private static final int BG = 0xF0121A20;
    private static final int TEXT = 0xFFE8EEFA;
    private static final int MUTED = 0xFF9AA6BC;
    static final int MAX_W = 200;
    static final int MAX_H = 112;
    static final int TEXT_W = 230;
    static final int MAX_LINES = 4;
    /** The mouse has to rest on a link for this long before anything is loaded. */
    static final long DELAY_MS = 250;

    /** The chat module's settings and texts. */
    public interface Host {
        boolean showAction();

        boolean showPreview();

        boolean allSites();

        LinkPreviews previews();

        String tr(String key, Object... args);
    }

    private final Host host;
    private String key;
    private long since;

    public HoverCard(Host host) {
        this.host = host;
    }

    /**
     * Draws the card.
     *
     * @param info      what the text under the mouse does
     * @param clickable whether a click runs it (false: a link that is only text)
     * @param tooltip   Minecraft shows a hover text at the mouse as well
     */
    public void render(HudGraphics g, int sw, int sh, int mx, int my, ClickInfo info, boolean clickable, boolean tooltip, boolean shift,
                       long now) {
        if (info == null) {
            key = null;
            return;
        }
        String k = info.kind() + info.value();
        if (!k.equals(key)) {
            key = k;
            since = now;
        }
        LinkPreviews.Preview p = null;
        boolean file = info.kind() == ClickInfo.Kind.OPEN_FILE;
        if (host.showPreview() && (file || info.kind() == ClickInfo.Kind.OPEN_URL) && now - since >= DELAY_MS) {
            p = file ? host.previews().screenshot(info.value()) : host.previews().link(info.value(), host.allSites());
        }
        boolean picture = p != null && p.state() == LinkPreviews.State.READY && p.width() > 0;
        if (picture && shift) {
            full(g, sw, sh, p);
            return;
        }
        List<String> lines = new ArrayList<>();
        int muted = Integer.MAX_VALUE;
        if (host.showAction() && clickable) {
            String action = action(info);
            if (action != null) {
                lines.addAll(wrap(action, Math.min(TEXT_W, sw - 24), (s, w) -> g.textWidth(s) <= w));
            }
        }
        if (p != null) {
            muted = lines.size();
            if (picture) {
                if (p.title() != null && !p.title().isBlank()) {
                    lines.add(trim(g, p.title(), MAX_W));
                }
                lines.add(host.tr("preview.shift"));
            } else if (p.state() == LinkPreviews.State.LOADING) {
                lines.add(host.tr("preview.loading"));
            } else if (p.state() == LinkPreviews.State.UNKNOWN_SITE) {
                lines.add(host.tr("preview.unknown_site"));
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        int[] size = picture ? fit(p.width(), p.height(), Math.min(MAX_W, sw - 24), Math.min(MAX_H, sh / 2)) : new int[] {0, 0};
        int w = size[0];
        for (String l : lines) {
            w = Math.max(w, g.textWidth(l));
        }
        w += 8;
        int h = lines.size() * 10 + 5 + (picture ? size[1] + 3 : 0);
        int[] at = place(sw, sh, mx, my, w, h, tooltip);
        g.card(at[0], at[1], w, h, 3, BG, LumoraTheme.alpha(LumoraTheme.accent(), 0x90));
        int y = at[1] + 4;
        if (picture) {
            g.texture(p.texture(), at[0] + (w - size[0]) / 2, y, size[0], size[1], p.width(), p.height());
            y += size[1] + 3;
        }
        for (int i = 0; i < lines.size(); i++) {
            g.text(lines.get(i), at[0] + 4, y, i >= muted ? MUTED : TEXT, false);
            y += 10;
        }
    }

    private void full(HudGraphics g, int sw, int sh, LinkPreviews.Preview p) {
        int[] s = fit(p.width(), p.height(), sw - 16, sh - 16);
        int x = (sw - s[0]) / 2;
        int y = (sh - s[1]) / 2;
        g.fill(0, 0, sw, sh, 0xB0000000);
        g.card(x - 2, y - 2, s[0] + 4, s[1] + 4, 2, BG, LumoraTheme.alpha(LumoraTheme.accent(), 0xB0));
        g.texture(p.texture(), x, y, s[0], s[1], p.width(), p.height());
    }

    /** What a click does as a sentence, or null when there is nothing useful to say. */
    String action(ClickInfo info) {
        if (info.value().isBlank()) {
            return null;
        }
        String v = info.value().replaceAll("[\\p{Cntrl}§\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069]", " ").strip();
        return switch (info.kind()) {
            case OPEN_URL -> host.tr("action.open_url", v);
            case OPEN_FILE -> host.tr("action.open_file", v.replaceFirst("^.*[/\\\\](?=[^/\\\\])", "")); // the name is enough
            case RUN_COMMAND -> host.tr("action.run_command", v);
            case SUGGEST_COMMAND -> host.tr("action.suggest_command", v);
            case COPY -> host.tr("action.copy", v);
            case OTHER -> null;
        };
    }

    /** Above the mouse and the hover text if there is room, else below; always inside the screen. */
    static int[] place(int sw, int sh, int mx, int my, int w, int h, boolean tooltip) {
        int x = Math.max(2, Math.min(sw - w - 2, mx + 8));
        int above = my - h - (tooltip ? 20 : 6);
        int y = above >= 2 ? above : Math.min(sh - h - 2, my + 14);
        return new int[] {x, Math.max(2, y)};
    }

    /** Largest size with the same shape inside {@code maxW} x {@code maxH}, never larger than the picture itself. */
    static int[] fit(int w, int h, int maxW, int maxH) {
        double f = Math.min(1, Math.min((double) maxW / w, (double) maxH / h));
        return new int[] {Math.max(1, (int) Math.round(w * f)), Math.max(1, (int) Math.round(h * f))};
    }

    /** Breaks a text at spaces and, for long links, anywhere; at most {@link #MAX_LINES} lines, the end shortened. */
    static List<String> wrap(String text, int width, BiFunction<String, Integer, Boolean> fits) {
        List<String> out = new ArrayList<>();
        String rest = text;
        while (!rest.isEmpty()) {
            if (fits.apply(rest, width)) {
                out.add(rest);
                break;
            }
            int n = 1;
            int hi = Math.min(rest.length(), 600);
            int lo = 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (fits.apply(rest.substring(0, mid), width)) {
                    n = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            if (out.size() == MAX_LINES - 1) {
                out.add(rest.substring(0, Math.max(1, n - 1)) + "…");
                break;
            }
            int space = rest.lastIndexOf(' ', n);
            int cut = space > n / 2 ? space : n;
            out.add(rest.substring(0, cut).stripTrailing());
            rest = rest.substring(cut).stripLeading();
        }
        return out;
    }

    private static String trim(HudGraphics g, String s, int max) {
        if (g.textWidth(s) <= max) {
            return s;
        }
        String t = s;
        while (!t.isEmpty() && g.textWidth(t + "…") > max) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }
}
