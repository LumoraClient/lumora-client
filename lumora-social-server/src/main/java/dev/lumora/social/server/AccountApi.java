package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.sun.net.httpserver.HttpExchange;
import dev.lumora.social.Rules;
import dev.lumora.social.server.RateLimits.Limit;
import dev.lumora.social.server.RestApi.Refused;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dev.lumora.social.server.RestApi.found;

/**
 * The own account ({@code /api/v1/me}) and the moderation ({@code /api/v1/admin/social}), see docs/SOCIAL_API.md. This
 * class checks who is asking, how often and the form of the request; {@link SocialApi} does the rest. Answers are
 * {@code {"data": ...}} or {@code {"error": {"code", "args"}}}.
 */
final class AccountApi implements RestApi.Area {
    static final String MODERATE = "lumora.social.moderate";
    static final String SETTINGS = "lumora.social.settings";
    static final int MAX_BODY = 16 << 10;

    private static final Limit VIEW = new Limit("view", 60, 60_000);
    private static final Limit EXPORT = new Limit("export", 5, 3_600_000);
    private static final Limit DELETION = new Limit("deletion", 10, 3_600_000);
    private static final Limit DEVICES = new Limit("devices", 30, 3_600_000);
    private static final Limit MODERATION = new Limit("moderation", 60, 60_000);

    private static final int REASON_MAX = 500;
    private static final int NOTE_MAX = 500;
    private static final Pattern REPORTS_QUERY = Pattern.compile("status=(open|closed)(?:&before=([1-9][0-9]{0,17}))?");
    private static final Set<String> KINDS = Set.of("warning", "mute", "ban");
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]{0,18})");

    /** A question to the social server. */
    @FunctionalInterface
    private interface Question<T> {
        T ask() throws IOException;
    }

    private final RestApi http;
    private final SocialApi api;
    private final RateLimits limits = new RateLimits();
    private final long start = System.nanoTime();

    AccountApi(RestApi http, SocialApi api) {
        this.http = http;
        this.api = api;
    }

    @Override
    public void route(HttpExchange x, String[] p) throws IOException {
        int status = 200;
        JsonObject o = new JsonObject();
        try {
            o.add("data", p[0].equals("me") ? me(x, p) : admin(x, p));
        } catch (Refused e) {
            status = e.status;
            o.add("error", error(e.getMessage(), e.args));
        } catch (SQLException e) {
            Log.warn("Social API: database: " + e.getMessage());
            status = 503;
            o.add("error", error("store_unavailable"));
        } catch (RuntimeException e) {
            // not its message: that can hold what somebody wrote
            StackTraceElement[] at = e.getStackTrace();
            Log.warn("Social API: " + x.getRequestMethod() + " failed: " + e.getClass().getName() + (at.length > 0 ? " at " + at[0] : ""));
            status = 500;
            o.add("error", error("internal"));
        }
        x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        if (status == 200 && p.length == 2 && p[1].equals("export")) {
            x.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"lumora-social-export.json\"");
        }
        RestApi.json(x, status, o);
    }

    private static JsonObject error(String code, String... args) {
        JsonObject o = new JsonObject();
        o.addProperty("code", code);
        JsonArray a = new JsonArray();
        for (String s : args) {
            a.add(s);
        }
        o.add("args", a);
        return o;
    }

    // ---------------------------------------------------------------- the own account

    /** Also for banned accounts: everybody may see, take along and delete what is stored about them. */
    private JsonObject me(HttpExchange x, String[] p) throws IOException, SQLException, Refused {
        boolean one = p.length == 3 && (p[1].equals("devices") || p[1].equals("sessions"));
        String route = x.getRequestMethod() + " " + (one ? "me/" + p[1] + "/{id}" : String.join("/", p));
        Limit limit = switch (route) {
            case "GET me", "GET me/devices", "GET me/sessions" -> VIEW;
            case "DELETE me/devices/{id}", "DELETE me/sessions/{id}" -> DEVICES;
            case "GET me/export" -> EXPORT;
            case "DELETE me", "POST me/restore" -> DELETION;
            default -> throw new Refused(404, "not_found");
        };
        checkSize(x);
        String uuid = account(x, limit);
        JsonObject me = found(ask(() -> api.me(uuid)));
        return switch (route) {
            case "GET me/export" -> found(ask(() -> api.export(uuid)));
            case "GET me/devices" -> ask(() -> api.devices(uuid));
            case "DELETE me/devices/{id}" -> {
                ask(() -> {
                    api.revokeDevice(uuid, p[2]);
                    return null;
                });
                yield value("revoked", new JsonPrimitive(true));
            }
            case "GET me/sessions" -> ask(() -> api.sessions(uuid));
            case "DELETE me/sessions/{id}" -> {
                if (!ask(() -> api.endSession(uuid, p[2]))) {
                    throw new Refused(404, "not_found");
                }
                yield value("ended", new JsonPrimitive(true));
            }
            case "DELETE me" -> value("due", new JsonPrimitive(ask(() -> api.requestDeletion(uuid))));
            case "POST me/restore" -> value("restored", new JsonPrimitive(ask(() -> api.cancelDeletion(uuid))));
            default -> me;
        };
    }

    // ---------------------------------------------------------------- moderation

    private JsonObject admin(HttpExchange x, String[] p) throws IOException, SQLException, Refused {
        String route = x.getRequestMethod() + " " + switch (p.length) {
            case 3 -> p[2];
            case 4 -> p[2] + "/{id}";
            case 5 -> p[2] + "/{uuid}/" + p[4];
            case 6 -> p[2] + "/{id}/" + p[4] + "/{file}";
            default -> "";
        };
        String permission = switch (route) {
            case "GET users/{uuid}/sanctions", "POST users/{uuid}/sanctions", "DELETE sanctions/{id}", "GET reports",
                 "GET users/{uuid}/profile", "DELETE users/{uuid}/profile",
                 "PATCH reports/{id}", "POST reports/{id}/files/{file}" -> MODERATE;
            case "GET settings", "PATCH settings" -> SETTINGS;
            default -> throw new Refused(404, "not_found");
        };
        checkSize(x);
        String by = account(x, MODERATION);
        if (!http.permissions(by).contains(permission)) {
            throw new Refused(403, "not_allowed");
        }
        return switch (route) {
            case "GET users/{uuid}/sanctions" -> sanctions(uuid(p[3]));
            case "POST users/{uuid}/sanctions" -> sanction(x, by, uuid(p[3]));
            case "GET users/{uuid}/profile" -> {
                String uuid = uuid(p[3]);
                yield found(ask(() -> api.profile(by, uuid)));
            }
            case "DELETE users/{uuid}/profile" -> {
                String uuid = uuid(p[3]);
                if (!ask(() -> api.clearProfile(by, uuid))) {
                    throw new Refused(404, "not_found");
                }
                yield value("cleared", new JsonPrimitive(true));
            }
            case "DELETE sanctions/{id}" -> {
                long id = id(p[3]);
                if (!ask(() -> api.lift(by, id))) {
                    throw new Refused(404, "not_found");
                }
                yield value("lifted", new JsonPrimitive(true));
            }
            case "GET reports" -> {
                Matcher q = REPORTS_QUERY.matcher(String.valueOf(x.getRequestURI().getRawQuery()));
                if (!q.matches()) {
                    throw invalid();
                }
                long before = q.group(2) == null ? Long.MAX_VALUE : Long.parseLong(q.group(2));
                yield ask(() -> api.reports(by, q.group(1).equals("open"), before));
            }
            case "PATCH reports/{id}" -> closeReport(x, by, id(p[3]));
            case "POST reports/{id}/files/{file}" -> {
                long id = id(p[3]);
                if (!KeyFormat.isId(p[5])) {
                    throw invalid();
                }
                yield found(ask(() -> api.reportedFile(by, id, p[5])));
            }
            case "PATCH settings" -> {
                JsonObject b = body(x, Set.of("key", "value"));
                String key = string(b, "key");
                long value = number(b, "value");
                if (!KEY.matcher(key).matches()) {
                    throw invalid();
                }
                ask(() -> {
                    api.changeSetting(by, key, value);
                    return null;
                });
                yield ask(api::settings);
            }
            default -> ask(api::settings);
        };
    }

    /** A deleted account is unknown, but what is left of its punishments can still be seen. */
    private JsonObject sanctions(String uuid) throws Refused {
        JsonObject o = found(ask(() -> api.sanctions(uuid)));
        if (o.getAsJsonArray("sanctions").isEmpty()) {
            found(ask(() -> api.me(uuid)));
        }
        return o;
    }

    private JsonObject sanction(HttpExchange x, String by, String uuid) throws IOException, Refused {
        JsonObject b = body(x, Set.of("kind", "reason", "expires"));
        String kind = string(b, "kind");
        // room for a space and one character more, so that a longer one is noticed and not cut
        String reason = Rules.clean(string(b, "reason"), REASON_MAX + 2, false);
        long expires = number(b, "expires");
        if (!KINDS.contains(kind) || reason.isEmpty() || reason.codePointCount(0, reason.length()) > REASON_MAX
                || expires != 0 && expires <= System.currentTimeMillis()) {
            throw invalid();
        }
        found(ask(() -> api.me(uuid)));
        return ask(() -> api.sanction(by, uuid, kind, reason, expires));
    }

    private JsonObject closeReport(HttpExchange x, String by, long id) throws IOException, Refused {
        JsonObject b = body(x, Set.of("status", "note"));
        String note = Rules.clean(string(b, "note"), NOTE_MAX + 2, true); // see the reason above
        if (!string(b, "status").equals("closed") || note.codePointCount(0, note.length()) > NOTE_MAX) {
            throw invalid();
        }
        return found(ask(() -> api.closeReport(by, id, note)));
    }

    // ---------------------------------------------------------------- helpers

    private static long id(String s) throws Refused {
        long id = number(s);
        if (id < 1) {
            throw invalid();
        }
        return id;
    }

    /** The signed-in account, if it has not asked too often. */
    private String account(HttpExchange x, Limit limit) throws SQLException, Refused {
        String uuid = http.account(x);
        long wait = limits.take(uuid, limit, (System.nanoTime() - start) / 1_000_000);
        if (wait > 0) {
            x.getResponseHeaders().set("Retry-After", Long.toString(wait));
            throw new Refused(429, "rate_limited", Long.toString(wait));
        }
        return uuid;
    }

    private static <T> T ask(Question<T> q) throws Refused {
        try {
            return q.ask();
        } catch (Hub.Refusal e) {
            throw switch (e.getMessage()) {
                case "not_found", "player.unknown", "device.unknown" -> new Refused(404, "not_found");
                case "not_allowed" -> new Refused(403, "not_allowed");
                default -> new Refused(400, e.getMessage(), e.args);
            };
        } catch (IOException e) {
            Log.warn("Social API: store: " + e.getMessage());
            throw new Refused(503, "store_unavailable");
        }
    }

    private static Refused invalid() {
        return new Refused(400, "invalid_request");
    }

    private static JsonObject value(String key, JsonPrimitive value) {
        JsonObject o = new JsonObject();
        o.add(key, value);
        return o;
    }

    private static String uuid(String s) throws Refused {
        String uuid = Rules.uuid(s);
        if (uuid == null) {
            throw invalid();
        }
        return uuid;
    }

    /** Before anything is read; a body without a length is counted while reading. */
    private static void checkSize(HttpExchange x) throws Refused {
        String length = x.getRequestHeaders().getFirst("Content-Length");
        if (length != null && number(length) > MAX_BODY) {
            throw new Refused(413, "too_large");
        }
    }

    /** A JSON object with exactly these fields. */
    private static JsonObject body(HttpExchange x, Set<String> fields) throws IOException, Refused {
        byte[] b = x.getRequestBody().readNBytes(MAX_BODY + 1);
        if (b.length > MAX_BODY) {
            throw new Refused(413, "too_large");
        }
        JsonObject o;
        try {
            JsonReader in = new JsonReader(new StringReader(new String(b, StandardCharsets.UTF_8)));
            in.setStrictness(Strictness.STRICT);
            o = JsonParser.parseReader(in).getAsJsonObject();
            if (in.peek() != JsonToken.END_DOCUMENT) {
                throw invalid();
            }
        } catch (IOException | RuntimeException e) {
            throw invalid();
        }
        if (!o.keySet().equals(fields)) {
            throw invalid();
        }
        return o;
    }

    private static String string(JsonObject o, String key) throws Refused {
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) {
            throw invalid();
        }
        return e.getAsString();
    }

    private static long number(JsonObject o, String key) throws Refused {
        JsonElement e = o.get(key);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) {
            throw invalid();
        }
        return number(e.getAsString());
    }

    /** Only whole numbers in their normal form: never lets a huge exponent be calculated. */
    private static long number(String s) throws Refused {
        try {
            if (NUMBER.matcher(s).matches()) {
                return Long.parseLong(s);
            }
        } catch (NumberFormatException e) {
            // out of range
        }
        throw invalid();
    }
}
