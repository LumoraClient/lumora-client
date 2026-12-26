package dev.lumora.social;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * The official Minecraft session join ({@code POST sessionserver.mojang.com/session/minecraft/join}), the same call the
 * game makes before joining an online-mode server. The access token goes only to Mojang; the Lumora Social server
 * then asks Mojang with {@code hasJoined} whether this player joined the random server id it handed out. The token is
 * never logged and never sent anywhere else.
 */
public final class MojangSession {
    public static final URI JOIN = URI.create("https://sessionserver.mojang.com/session/minecraft/join");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private MojangSession() {
    }

    /** The join did not work; {@link #text} is for the player, the message only its code. */
    public static final class SessionException extends IOException {
        private static final long serialVersionUID = 1L;

        public final transient SocialText text;
        /** Mojang could not be reached or is busy: trying again later helps. False: there is no valid session. */
        public final boolean temporary;

        SessionException(SocialText text, boolean temporary, Throwable cause) {
            super(text.fallback, cause);
            this.text = text;
            this.temporary = temporary;
        }
    }

    /**
     * @param uuid profile UUID without dashes
     * @throws SessionException when Mojang rejects the session (expired token, no license) or cannot answer right now
     */
    public static void join(String accessToken, String uuid, String serverId) throws IOException {
        if (accessToken == null || accessToken.isBlank()) {
            throw new SessionException(SocialText.client("no_session"), false, null);
        }
        String body = Js.obj().put("accessToken", accessToken).put("selectedProfile", uuid).put("serverId", serverId).toString();
        HttpRequest req = HttpRequest.newBuilder(JOIN).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json").header("User-Agent", "LumoraSocial/" + Rules.PROTOCOL)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<Void> res;
        try {
            res = HTTP.send(req, HttpResponse.BodyHandlers.discarding());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SessionException(SocialText.client("cancelled"), true, e);
        } catch (IOException e) {
            throw new SessionException(SocialText.client("mojang_unreachable"), true, e);
        }
        if (res.statusCode() == 204 || res.statusCode() == 200) {
            return;
        }
        if (res.statusCode() == 403 || res.statusCode() == 401) {
            throw new SessionException(SocialText.client("session_invalid"), false, null);
        }
        if (res.statusCode() == 429) {
            throw new SessionException(SocialText.client("mojang_busy"), true, null);
        }
        throw new SessionException(SocialText.client("mojang_http", String.valueOf(res.statusCode())), true, null);
    }
}
