package dev.lumora.core.account;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Microsoft sign-in for Minecraft, the same chain with the same Azure app as the launcher ({@code auth/mod.rs}): the
 * player signs in on Microsoft's own page in the browser (authorization code with PKCE), then Xbox Live, XSTS and the
 * Minecraft services with licence and profile. Passwords never come near Lumora, tokens are never logged.
 */
final class MicrosoftLogin {
    /** One HTTP request; replaced in tests. */
    interface Http {
        record Answer(int status, String body) {
        }

        /** @param body null: GET */
        Answer send(String url, Map<String, String> headers, String body) throws IOException, InterruptedException;
    }

    /** Lumora's Azure app, a public identifier ({@code MICROSOFT_CLIENT_ID} of the launcher). */
    private static final String CLIENT_ID = "54473e32-df8f-42e9-a649-9419b0dab9d3";
    private static final String SCOPE = "XboxLive.signin offline_access";
    static final String MICROSOFT = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
    static final String XBOX = "https://user.auth.xboxlive.com/user/authenticate";
    static final String XSTS = "https://xsts.auth.xboxlive.com/xsts/authorize";
    static final String MINECRAFT = "https://api.minecraftservices.com/";
    private static final long BROWSER_SECONDS = 600;
    private static final Pattern MS_CODE = Pattern.compile("AADSTS\\d+");

    private final Http http;
    private final boolean german;

    MicrosoftLogin(boolean german) {
        this(MicrosoftLogin::request, german);
    }

    MicrosoftLogin(Http http, boolean german) {
        this.http = http;
        this.german = german;
    }

    private static final class Client {
        static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    private static Http.Answer request(String url, Map<String, String> headers, String body) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("User-Agent", "Lumora-Client").header("Accept", "application/json");
        headers.forEach(b::header);
        if (body != null) {
            b.POST(HttpRequest.BodyPublishers.ofString(body));
        }
        HttpResponse<String> r = Client.HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Http.Answer(r.statusCode(), r.body());
    }

    /**
     * Signs in with the browser.
     *
     * @param receiving gets the receiver, closing it ends the sign-in
     * @param page      gets the address of Microsoft's page
     * @return the session, or null when the receiver was closed
     */
    StoredSession signIn(Consumer<RedirectReceiver> receiving, Consumer<String> page) throws LoginException, InterruptedException {
        String verifier = random(48);
        String state = random(24);
        try (RedirectReceiver r = new RedirectReceiver(state, german)) {
            receiving.accept(r);
            Map<String, String> q = new LinkedHashMap<>();
            q.put("client_id", CLIENT_ID);
            q.put("response_type", "code");
            q.put("redirect_uri", r.address());
            q.put("response_mode", "query");
            q.put("scope", SCOPE);
            q.put("state", state);
            q.put("code_challenge", challenge(verifier));
            q.put("code_challenge_method", "S256");
            q.put("prompt", "select_account");
            page.accept(MICROSOFT + "authorize?" + form(q));
            Map<String, String> answer = r.await(BROWSER_SECONDS);
            if (answer == null) {
                return null;
            }
            String error = answer.get("error");
            if (error != null) {
                throw error.equals("access_denied") || error.equals("consent_required")
                        ? new LoginException("Die Anmeldung wurde im Browser abgebrochen.", "The sign-in was cancelled in the browser.")
                        : microsoft(error, answer.getOrDefault("error_description", ""));
            }
            return complete(token(Map.of("grant_type", "authorization_code", "client_id", CLIENT_ID, "code", answer.getOrDefault("code", ""),
                    "redirect_uri", r.address(), "code_verifier", verifier, "scope", SCOPE)), null);
        } catch (IOException e) {
            throw new LoginException("Die Anmeldung konnte nicht gestartet werden.", "The sign-in could not be started.");
        }
    }

    /** A new access token without the player. */
    StoredSession refresh(StoredSession s) throws LoginException, InterruptedException {
        if (s.refreshToken() == null) {
            throw expired();
        }
        return complete(token(Map.of("grant_type", "refresh_token", "client_id", CLIENT_ID, "refresh_token", s.refreshToken(),
                "scope", SCOPE)), s.refreshToken());
    }

    static LoginException expired() {
        return new LoginException("Die Anmeldung ist abgelaufen. Füge das Konto bitte noch einmal hinzu.",
                "The sign-in has expired. Please add the account again.");
    }

    private JsonObject token(Map<String, String> form) throws LoginException, InterruptedException {
        Http.Answer a = send(MICROSOFT + "token", Map.of("Content-Type", "application/x-www-form-urlencoded"), form(form));
        JsonObject o = json(a);
        String error = Js.str(o, "error", null);
        if ("invalid_grant".equals(error) || "interaction_required".equals(error)) {
            throw expired();
        }
        if (error != null) {
            throw microsoft(error, Js.str(o, "error_description", ""));
        }
        if (a.status() != 200) {
            throw failed("Microsoft", a.status());
        }
        return o;
    }

    private StoredSession complete(JsonObject token, String oldRefresh) throws LoginException, InterruptedException {
        JsonObject xbox = post(XBOX, "Xbox Live", Js.obj().put("Properties", Js.obj().put("AuthMethod", "RPS")
                .put("SiteName", "user.auth.xboxlive.com").put("RpsTicket", "d=" + text(token, "access_token")).json())
                .put("RelyingParty", "http://auth.xboxlive.com").put("TokenType", "JWT"));
        JsonArray users = new JsonArray();
        users.add(Js.prim(text(xbox, "Token")));
        JsonObject xsts = post(XSTS, "XSTS", Js.obj().put("Properties", Js.obj().put("SandboxId", "RETAIL").put("UserTokens", users).json())
                .put("RelyingParty", "rp://api.minecraftservices.com/").put("TokenType", "JWT"));
        String hash = Js.list(Js.obj(xbox, "DisplayClaims"), "xui", x -> Js.str(x, "uhs", null)).stream().findFirst()
                .orElseThrow(() -> failed("Xbox Live", 200));
        JsonObject minecraft = post(MINECRAFT + "authentication/login_with_xbox", "Minecraft",
                Js.obj().put("identityToken", "XBL3.0 x=" + hash + ";" + text(xsts, "Token")));
        String access = text(minecraft, "access_token");
        long expires = System.currentTimeMillis() / 1000 + Js.num(minecraft, "expires_in", 86400);

        Map<String, String> bearer = Map.of("Authorization", "Bearer " + access);
        Http.Answer licence = send(MINECRAFT + "entitlements/mcstore", bearer, null);
        if (licence.status() != 200) {
            throw failed("Minecraft", licence.status());
        }
        if (Js.list(json(licence), "items", i -> Js.str(i, "name", "")).stream()
                .noneMatch(n -> n.equals("game_minecraft") || n.equals("product_minecraft"))) {
            throw new LoginException("Dieses Microsoft-Konto hat keine Lizenz für Minecraft: Java Edition.",
                    "This Microsoft account has no licence for Minecraft: Java Edition.");
        }
        Http.Answer profile = send(MINECRAFT + "minecraft/profile", bearer, null);
        if (profile.status() == 404) {
            throw new LoginException("Dieses Konto hat noch keinen Spielernamen. Lege ihn zuerst auf minecraft.net fest.",
                    "This account has no player name yet. Choose one on minecraft.net first.");
        }
        if (profile.status() != 200) {
            throw failed("Minecraft", profile.status());
        }
        JsonObject p = json(profile);
        String uuid = Rules.uuid(text(p, "id"));
        if (uuid == null) {
            throw failed("Minecraft", 200);
        }
        return new StoredSession(text(p, "name"), uuid, xuid(access), access, expires, Js.str(token, "refresh_token", oldRefresh));
    }

    private JsonObject post(String url, String step, Js.Obj body) throws LoginException, InterruptedException {
        Http.Answer a = send(url, Map.of("Content-Type", "application/json"), body.toString());
        if (a.status() == 401 && url.equals(XSTS)) {
            throw xbox(Js.num(json(a), "XErr", 0));
        }
        if (a.status() != 200) {
            throw failed(step, a.status());
        }
        return json(a);
    }

    private Http.Answer send(String url, Map<String, String> headers, String body) throws LoginException, InterruptedException {
        try {
            return http.send(url, headers, body);
        } catch (IOException e) {
            throw new LoginException("Die Anmeldedienste sind nicht erreichbar. Prüfe deine Internetverbindung.",
                    "The sign-in services cannot be reached. Check your internet connection.");
        }
    }

    private static JsonObject json(Http.Answer a) {
        try {
            return Js.object(a.body());
        } catch (RuntimeException e) {
            return new JsonObject();
        }
    }

    private static String text(JsonObject o, String key) throws LoginException {
        String s = Js.str(o, key, null);
        if (s == null) {
            throw new LoginException("Der Anmeldedienst hat ungültig geantwortet.", "The sign-in service sent an invalid answer.");
        }
        return s;
    }

    private static LoginException failed(String step, int status) {
        return new LoginException("Anmeldung bei " + step + " fehlgeschlagen (HTTP " + status + ").",
                "Signing in to " + step + " failed (HTTP " + status + ").");
    }

    private static LoginException microsoft(String error, String description) {
        Matcher m = MS_CODE.matcher(description);
        String code = m.find() ? m.group() : error.replaceAll("[^A-Za-z0-9_]", "");
        return new LoginException("Microsoft-Anmeldung fehlgeschlagen (" + code + ").", "Microsoft sign-in failed (" + code + ").");
    }

    private static LoginException xbox(long code) {
        if (code == 2148916233L) {
            return new LoginException("Dieses Microsoft-Konto hat kein Xbox-Profil. Lege auf xbox.com eines an.",
                    "This Microsoft account has no Xbox profile. Create one on xbox.com.");
        }
        if (code == 2148916235L) {
            return new LoginException("Xbox Live ist in deinem Land nicht verfügbar.", "Xbox Live is not available in your country.");
        }
        if (code == 2148916236L || code == 2148916237L) {
            return new LoginException("Dieses Konto braucht eine Altersbestätigung auf xbox.com.", "This account needs an age check on xbox.com.");
        }
        if (code == 2148916238L) {
            return new LoginException("Kinderkonto: Ein Erwachsener muss es einer Microsoft-Familie hinzufügen.",
                    "Child account: an adult has to add it to a Microsoft family.");
        }
        return new LoginException("Xbox hat die Anmeldung abgelehnt (" + code + ").", "Xbox refused the sign-in (" + code + ").");
    }

    /** The {@code xuid} in Minecraft's token; the launcher passes it to the game. */
    static String xuid(String token) {
        try {
            return Js.str(Js.object(new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8)), "xuid", "0");
        } catch (RuntimeException e) {
            return "0";
        }
    }

    private static String random(int bytes) {
        byte[] b = new byte[bytes];
        new SecureRandom().nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has it
        }
    }

    static String form(Map<String, String> form) {
        StringBuilder b = new StringBuilder();
        form.forEach((k, v) -> b.append(b.isEmpty() ? "" : "&").append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=')
                .append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return b.toString();
    }
}
