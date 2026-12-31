package dev.lumora.core.social;

import dev.lumora.api.render.HudGraphics;
import dev.lumora.core.chat.preview.PageWords;
import dev.lumora.core.theme.LumoraTheme;
import dev.lumora.core.ui.PopupMenu;
import dev.lumora.social.SocialClient;
import dev.lumora.social.e2ee.ChatFiles;
import dev.lumora.social.e2ee.Chats;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * What goes along with the text that is being written: screenshots, and the card of a link when the player asks for one.
 * The rows stand above the field; the disk and the network are left to other threads.
 */
final class Attachments {
    private static final int SHOWN = 12;

    /** Files on their way, with everything that comes back into the field when it fails. */
    private record Upload(String chat, List<Path> files, String text, CompletableFuture<Void> done) {
    }

    private record Looked(URI address, Chats.Card card) {
    }

    private final SocialUi ui;
    private final AtomicReference<String> returned;
    private String chat = "";
    private List<Path> files = List.of();
    private volatile Upload upload;
    private final AtomicReference<Upload> lost = new AtomicReference<>();
    /** The newest screenshots, for the menu that is to be opened. */
    private final AtomicReference<List<Path>> found = new AtomicReference<>();

    private String seen = "";
    private URI address;
    private String host;
    private Chats.Card card;
    /** A link the player wants no card for. */
    private URI unwanted;
    private volatile boolean looking;
    private final AtomicReference<Looked> looked = new AtomicReference<>();

    /** @param returned a text that could not be sent goes there */
    Attachments(SocialUi ui, AtomicReference<String> returned) {
        this.ui = ui;
        this.returned = returned;
    }

    /** Another chat is shown; what is being sent goes on. */
    void show(String uuid) {
        chat = uuid;
        clear();
    }

    private void clear() {
        files = List.of();
        seen = "";
        address = null;
        card = null;
        unwanted = null;
        looked.set(null);
    }

    boolean isEmpty() {
        return files.isEmpty();
    }

    static boolean possible(SocialClient c) {
        return c.files() != null && c.status() == SocialClient.Status.ONLINE && c.can(ChatFiles.CAP) && c.limits().fileSize() > 0;
    }

    /** The card for a text, null without one or if its link is gone. */
    Chats.Card card(String text) {
        URI now = card == null ? null : PageWords.address(text);
        return now != null && now.toString().equals(card.url()) ? card : null;
    }

    // ------------------------------------------------------------------ choosing

    /** Looks for the newest screenshots; {@link #menu} opens the menu when they are found. */
    void choose() {
        if (upload != null) {
            ui.toast(ui.t("chat.file.busy"));
            return;
        }
        Path folder = ui.social.screenshots();
        ui.social.later(() -> found.set(newest(folder)));
    }

    static List<Path> newest(Path folder) {
        record Shot(Path file, long at) {
        }
        if (folder == null) {
            return List.of();
        }
        try (Stream<Path> all = Files.list(folder)) {
            List<Shot> shots = new ArrayList<>();
            for (Path p : (Iterable<Path>) all::iterator) {
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if ((n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")) && Files.isRegularFile(p)) {
                    shots.add(new Shot(p, Files.getLastModifiedTime(p).toMillis()));
                }
            }
            return shots.stream().sorted(Comparator.comparingLong(Shot::at).reversed()).limit(SHOWN).map(Shot::file).toList();
        } catch (IOException | RuntimeException e) {
            return List.of(); // there is no such folder before the first one
        }
    }

    /** The menu with the screenshots as soon as they are found. */
    void menu(FriendActions actions) {
        List<Path> l = found.getAndSet(null);
        if (l == null || ui.covered()) {
            return;
        }
        if (l.isEmpty()) {
            ui.toast(ui.t("chat.file.no_screenshots"));
            return;
        }
        PopupMenu menu = actions.open();
        menu.add(PopupMenu.Item.header(ui.t("chat.file.screenshots")));
        for (Path p : l) {
            menu.add(PopupMenu.Item.choice(p.getFileName().toString(), files.contains(p), 0, () -> toggle(p)));
        }
    }

    private void toggle(Path p) {
        List<Path> l = new ArrayList<>(files);
        if (!l.remove(p)) {
            if (l.size() >= ChatFiles.MAX) {
                ui.toast(ui.t("chat.file.too_many", Integer.toString(ChatFiles.MAX)));
                return;
            }
            l.add(p);
        }
        files = List.copyOf(l);
    }

    // ------------------------------------------------------------------ sending

    /** False if something is being sent already; then nothing happens. */
    boolean send(SocialClient c, String text, String quote, List<String> mentions) {
        if (upload != null) {
            ui.toast(ui.t("chat.file.busy"));
            return false;
        }
        CompletableFuture<Void> done = c.files().send(chat, files, c.limits().fileSize(), text, quote, mentions, card(text));
        Upload u = new Upload(chat, files, text, done);
        upload = u;
        done.whenComplete((r, e) -> {
            upload = null;
            if (e != null) {
                lost.set(u);
                if (done.isCancelled()) {
                    ui.toast(ui.t("chat.file.stopped"));
                } else {
                    ui.toastFailure(e);
                }
            }
        });
        clear();
        return true;
    }

    /** The text is on its way without files. */
    void sent() {
        clear();
    }

    // ------------------------------------------------------------------ drawing

    /** Draws the rows above {@code top}; returns where they start. */
    int render(HudGraphics g, int x, int top, int w, String text) {
        Upload back = lost.getAndSet(null);
        if (back != null && back.chat.equals(chat) && files.isEmpty()) {
            files = back.files;
            if (!back.text.isEmpty()) {
                returned.set(back.text);
            }
        }
        Upload now = upload;
        if (now != null) {
            top -= 13;
            row(g, ui.t("chat.file.sending", Integer.toString(now.files.size())), x, top, w, SocialUi.MUTED, null, () -> now.done.cancel(true));
        }
        if (!files.isEmpty()) {
            top -= 14;
            int each = Math.min(110, (w + 2) / files.size());
            for (int i = 0; i < files.size(); i++) {
                Path p = files.get(i);
                ui.button(g, x + i * each, top, each - 2, 12, "✕ " + p.getFileName(), SocialUi.SURFACE_2, SocialUi.TEXT, () -> toggle(p));
            }
        }
        link(text);
        if (card != null) {
            top -= 13;
            row(g, card.title() + " · " + host, x, top, w, SocialUi.TEXT, null, this::without);
        } else if (address != null) {
            top -= 13;
            row(g, looking ? ui.t("chat.file.loading") : ui.t("chat.card.add", host), x, top, w, SocialUi.MUTED, looking ? null : this::look, this::without);
        }
        return top;
    }

    private void row(HudGraphics g, String s, int x, int y, int w, int color, Runnable click, Runnable away) {
        g.fill(x, y, x + 2, y + 11, LumoraTheme.accent());
        ui.small(g, s, x + 6, y + 3, w - 28, click != null && ui.over(x, y, w - 20, 11) ? LumoraTheme.accentHover() : color);
        if (click != null) {
            ui.hit(x, y, x + w - 20, y + 11, click);
        }
        ui.button(g, x + w - 17, y, 17, 11, "✕", SocialUi.SURFACE_2, SocialUi.MUTED, away);
    }

    // ------------------------------------------------------------------ the card of a link

    private void without() {
        unwanted = address;
        address = null;
        card = null;
    }

    private void link(String text) {
        Looked l = looked.getAndSet(null);
        if (l != null && l.address.equals(address)) {
            card = l.card;
            if (card == null) {
                without();
            }
        }
        if (text.equals(seen)) {
            return;
        }
        seen = text;
        URI now = PageWords.address(text);
        if (card != null && (now == null || !now.toString().equals(card.url()))) {
            card = null;
        }
        address = now == null || now.equals(unwanted) ? null : now;
        host = now == null ? null : now.getHost();
    }

    /** Asks the site for its title, because the player wants it. */
    private void look() {
        URI asked = address;
        String site = host;
        looking = true;
        Thread t = new Thread(() -> {
            Chats.Card c = null;
            try {
                PageWords.Words words = PageWords.look(asked);
                c = new Chats.Card(asked.toString(), line(words.title().isBlank() ? site : words.title(), Chats.Card.TITLE_MAX),
                        line(words.description(), Chats.Card.DESCRIPTION_MAX));
            } catch (IOException | InterruptedException | RuntimeException e) {
                ui.toast(ui.t("chat.card.none"));
            } finally {
                looked.set(new Looked(asked, c));
                looking = false;
            }
        }, "lumora-social-card");
        t.setDaemon(true);
        t.start();
    }

    /** One line without control characters, at most so long. */
    static String line(String s, int max) {
        String one = s.replaceAll("[\\p{Cntrl}\\p{Cf}\\s]+", " ").strip();
        return one.codePointCount(0, one.length()) <= max ? one : one.substring(0, one.offsetByCodePoints(0, max - 1)).strip() + "…";
    }
}
