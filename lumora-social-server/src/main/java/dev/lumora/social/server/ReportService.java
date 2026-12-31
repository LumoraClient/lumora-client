package dev.lumora.social.server;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;

import java.util.ArrayList;
import java.util.List;

/**
 * What players tell the moderation about others. The reported player never hears of it, and neither does anybody else;
 * {@link SocialAdmin} shows it to the moderators.
 */
final class ReportService {
    static final long DAY = 24L * 3600 * 1000;
    static final int MESSAGES_MAX = 20;

    private final Hub hub;
    private final State state;

    ReportService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        // also while muted: somebody who may not write can still be insulted
        hub.on("report", LimitService.Limit.RATE_CHANGES, this::report);
    }

    private Js.Obj report(Hub.Request r) {
        String me = r.me();
        String target = Hub.uuidArg(r.body());
        String reason = Js.str(r.body(), "reason", "");
        // room for a space and one character more, so that a longer one is noticed and not cut
        String text = Rules.clean(Js.str(r.body(), "text", ""), Rules.REPORT_TEXT_MAX + 2, true);
        if (target.equals(me)) {
            throw new Hub.Refusal("report.self");
        }
        if (!Rules.REPORT_REASONS.contains(reason) || text.codePointCount(0, text.length()) > Rules.REPORT_TEXT_MAX) {
            throw new Hub.Refusal("report.invalid", String.valueOf(Rules.REPORT_TEXT_MAX));
        }
        if (!state.users.containsKey(target)) {
            throw new Hub.Refusal("player.unknown");
        }
        List<Persistence.Said> messages = messages(r, target);
        long now = System.currentTimeMillis();
        List<Persistence.Report> own = state.reports.values().stream().filter(x -> me.equals(x.reporter())).toList();
        if (own.stream().anyMatch(x -> x.open() && target.equals(x.target()))) {
            throw new Hub.Refusal("report.already_open");
        }
        List<Long> today = own.stream().map(Persistence.Report::created).filter(at -> now - at < DAY).sorted().toList();
        long max = hub.limits.get(LimitService.Limit.REPORTS);
        if (today.size() >= max) {
            // the limit may have been lowered since: then more than one has to be a day old first
            throw new Hub.Refusal("report.too_many", String.valueOf(max)).retryAfter(today.get((int) (today.size() - max)) + DAY - now);
        }
        Persistence.Report x = new Persistence.Report(state.nextReportId++, me, target, reason, text, now, 0, null, null, messages);
        state.reports.put(x.id(), x);
        hub.store.addReport(x);
        messages.forEach(s -> hub.files.hold(s.files()));
        hub.audit(me, "report", target, reason);
        return r.ok().put("id", x.id());
    }

    /**
     * Messages of an encrypted chat, written by one of the two. The player saw before that the moderation gets them. What this
     * server did not see like this is refused: nobody can put words into the mouth of somebody else. Who wrote it, when and what
     * it says comes from what was checked and not from the report.
     */
    private List<Persistence.Said> messages(Hub.Request r, String target) {
        JsonElement a = r.body().get("messages");
        if (a == null || a.isJsonNull()) {
            return List.of();
        }
        List<JsonObject> l = Js.list(r.body(), "messages", x -> x);
        if (!a.isJsonArray() || a.getAsJsonArray().size() > MESSAGES_MAX || l.size() != a.getAsJsonArray().size()) {
            throw new Hub.Refusal("report.invalid", String.valueOf(Rules.REPORT_TEXT_MAX));
        }
        String group = Js.str(r.body(), "chat", null);
        if (group != null && !Conv.isEncryptedGroup(Conv.group(group))) {
            throw new Hub.Refusal("group.not_found");
        }
        String conv = group == null ? Conv.dm(r.me(), target) : Conv.group(group);
        List<Persistence.Said> out = new ArrayList<>();
        for (JsonObject m : l) {
            byte[] content = KeyFormat.bytes(Js.str(m, "content", null), 1, Franking.CONTENT_MAX);
            byte[] stamp = KeyFormat.bytes(Js.str(m, "stamp", null), Franking.VALUE, Franking.VALUE);
            long at = Js.num(m, "at", 0);
            boolean mine = content != null && stamp != null && hub.franking.proven(content, stamp, conv, r.me(), at);
            Persistence.Said said = mine || content != null && stamp != null && hub.franking.proven(content, stamp, conv, target, at)
                    ? Franking.read(content, mine, at) : null;
            if (said == null) {
                throw new Hub.Refusal("report.not_proven");
            }
            out.add(said);
        }
        return out;
    }

    /** Whether this one is still needed: it is open or counts for the day. */
    static boolean kept(Persistence.Report r) {
        return r.open() || System.currentTimeMillis() - r.created() < DAY;
    }

    void prune() {
        state.reports.values().removeIf(r -> !kept(r));
    }
}
