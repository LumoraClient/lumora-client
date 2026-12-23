package dev.lumora.voice.protocol;

import dev.lumora.voice.platform.VoiceText;
import java.io.IOException;

/** A connection failure with an explanation for the player. Every other exception carries a technical message in English. */
public final class VoiceException extends IOException {
    private static final int MAX_DETAIL = 220;
    private final transient VoiceText text;

    public VoiceException(String key, Object... args) { super(key); text = new VoiceText(key, args); }

    public VoiceText text() { return text; }

    /** "Error: …" for the status: the explanation, or {@code fallback} (a key) with the technical message, if there is one. */
    public static VoiceText status(Exception failure, String fallback) {
        VoiceText reason;
        String detail = failure.getMessage();
        if (failure instanceof VoiceException known) reason = known.text();
        else if (detail == null || detail.isBlank() || detail.length() > MAX_DETAIL) reason = new VoiceText(fallback);
        else reason = new VoiceText("lumoravoice.status.with_detail", new VoiceText(fallback), detail.replaceAll("\\p{Cntrl}", " "));
        return new VoiceText("lumoravoice.status.error", reason);
    }
}
