package dev.lumora.voice.platform;

/**
 * A text of the language files that is not translated yet: key and arguments. Network and audio threads create it, the
 * UI translates it when it is shown, so it always has the language the game uses now. Arguments may be texts themselves.
 */
public record VoiceText(String key, Object... args) {
    /** No text. */
    public static final VoiceText NONE = new VoiceText("");

    public boolean isEmpty() { return key.isEmpty(); }

    /** The translated text; empty for {@link #NONE}. */
    public String in(VoicePlatform platform) {
        if (isEmpty()) return "";
        Object[] values = args.clone();
        for (int i = 0; i < values.length; i++) if (values[i] instanceof VoiceText text) values[i] = text.in(platform);
        return platform.text(key, values);
    }

    @Override public String toString() { return key + (args.length == 0 ? "" : java.util.Arrays.toString(args)); }
}
