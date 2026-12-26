package dev.lumora.core.social;

import dev.lumora.api.i18n.Translations;
import dev.lumora.social.SocialClient;
import dev.lumora.social.SocialText;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Texts of Lumora Social and the player menu from the language files ({@code lumora.social.*}). Codes of the server are
 * {@code lumora.social.server.<code>}, those of the {@link SocialClient} {@code lumora.social.client.<code>}.
 * <p>
 * Minecraft formats a text anew each time it is asked. {@link #get} therefore keeps the finished texts for views that
 * draw them in every frame; such a view has its own instance, or clears it when it opens, and calls {@link #frame()}
 * first, which notices another language. {@link #text} always asks Minecraft. Safe on any thread.
 */
public final class SocialTexts {
    private static final String KEY = "lumora.social.";
    /** Arguments of a server text; missing ones are shown empty instead of breaking the text. */
    private static final int ARGS = 8;
    /** Finished texts with an argument (player names, numbers) kept per key. */
    private static final int KEPT = 256;

    private final Translations translations;
    private final Map<String, String> plain = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> filled = new ConcurrentHashMap<>();
    private final Map<SocialText, String> messages = new ConcurrentHashMap<>();
    private volatile String language = "";

    public SocialTexts(Translations translations) {
        this.translations = translations;
    }

    /** The text of {@code lumora.social.<key>} with %s arguments. */
    public String text(String key, Object... args) {
        return translations.translate(KEY + key, args);
    }

    /** What the server or the client says; the plain text of the server for a code this version does not know. */
    public String text(SocialText t) {
        if (!t.code.isEmpty()) {
            String key = KEY + (t.code.startsWith("client.") ? "" : "server.") + t.code;
            if (t.fallback.isEmpty() || translations.has(key)) {
                List<String> given = t.args;
                Object[] args = new Object[ARGS];
                for (int i = 0; i < ARGS; i++) {
                    args[i] = i < given.size() ? given.get(i) : "";
                }
                return translations.translate(key, args);
            }
        }
        return t.fallback;
    }

    /** Why a call of the {@link SocialClient} failed, or "" if there is nothing to tell (e.g. a timeout). */
    public String reason(Throwable e) {
        SocialText t = SocialClient.SocialException.textOf(e);
        return t == null ? "" : text(t);
    }

    // ------------------------------------------------------------------ kept for drawing

    /** At the start of a frame: forgets the texts if the player chose another language; true if so. */
    public boolean frame() {
        String now = translations.language();
        if (now.equals(language)) {
            return false;
        }
        language = now;
        clear();
        return true;
    }

    void clear() {
        plain.clear();
        filled.clear();
        messages.clear();
    }

    /** Forgets the texts, e.g. when a view opens (the language files may have been loaded again). */
    public void opened() {
        language = translations.language();
        clear();
    }

    /** {@link #text(String, Object...)} without arguments. */
    public String get(String key) {
        String s = plain.get(key);
        if (s == null) {
            s = text(key);
            plain.put(key, s);
        }
        return s;
    }

    /** {@link #text(String, Object...)} with one argument. */
    public String get(String key, String arg) {
        Map<String, String> known = filled.get(key);
        if (known == null) {
            known = new ConcurrentHashMap<>();
            filled.put(key, known);
        }
        String s = known.get(arg);
        if (s == null) {
            if (known.size() >= KEPT) {
                known.clear();
            }
            s = text(key, arg);
            known.put(arg, s);
        }
        return s;
    }

    /** {@link #text(SocialText)}. */
    public String get(SocialText t) {
        String s = messages.get(t);
        if (s == null) {
            if (messages.size() >= KEPT) {
                messages.clear();
            }
            s = text(t);
            messages.put(t, s);
        }
        return s;
    }

    /** Day and month names follow the language of the texts. */
    Locale dates() {
        return translations.language().startsWith("de") ? Locale.GERMANY : Locale.ENGLISH;
    }
}
