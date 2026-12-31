package dev.lumora.social.server;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.lumora.social.Conv;
import dev.lumora.social.Js;
import dev.lumora.social.Rules;
import dev.lumora.social.model.ChatMessage;
import dev.lumora.social.model.ConversationInfo;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Conversations: messages, read positions, muting.
 *
 * <p>A message becomes part of its conversation only once it is stored. Until then nobody sees it, also not with its
 * history or as the last message: after a crash its id may be given to another message, and an id somebody has seen must
 * never mean something else.
 */
final class ConversationService {
    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{1,40}");

    private final Hub hub;
    private final State state;

    ConversationService(Hub hub) {
        this.hub = hub;
        this.state = hub.state;
        hub.on("conv.mute", LimitService.Limit.RATE_CHANGES, this::mute);
        hub.onFor("conv.archive", ChatService.CAP, LimitService.Limit.RATE_CHANGES, this::archive);
        hub.on("msg.send", null, this::sendMessage); // counts what is new and checks a mute itself, a repeated one is stored already
        hub.onUnlessMuted("msg.edit", LimitService.Limit.RATE_MESSAGE_CHANGES, this::edit);
        hub.on("msg.delete", LimitService.Limit.RATE_MESSAGE_CHANGES, this::deleteMessage);
        hub.on("msg.search", LimitService.Limit.RATE_SEARCH, this::search);
        hub.on("msg.history", LimitService.Limit.RATE_HISTORY, this::history);
        hub.on("msg.read", LimitService.Limit.RATE_READ, this::read);
    }

    // ------------------------------------------------------------------ access

    private List<String> participants(String conv) {
        if (Conv.isDm(conv)) {
            return List.of(conv.substring(3, 35), conv.substring(36));
        }
        State.GroupRec g = state.groups.get(Conv.groupId(conv));
        return g == null ? List.of() : new ArrayList<>(g.members.keySet());
    }

    private boolean canRead(String uuid, String conv) {
        if (Conv.isDm(conv)) {
            return Conv.involves(conv, uuid);
        }
        State.GroupRec g = state.groups.get(Conv.groupId(conv));
        return g != null && g.members.containsKey(uuid) || hub.circles.member(conv, uuid);
    }

    /** Members of a group read what was written since they joined; {@code canRead} is checked before. */
    private long readableSince(String uuid, String conv) {
        State.GroupRec g = state.groups.get(Conv.groupId(conv));
        State.MemberRec m = g == null ? null : g.members.get(uuid);
        return m == null ? 0 : m.joined;
    }

    /** A conversation the player may use now: a group of theirs, or a direct one with a friend or with messages. */
    private String convArg(Hub.Request r) {
        String conv = Js.str(r.body(), "conv", "");
        if (!canRead(r.me(), conv) || Conv.isDm(conv) && !state.messages.containsKey(conv)
                && !hub.privacy.friends(r.me(), Conv.other(conv, r.me()))) {
            throw new Hub.Refusal("conv.not_found");
        }
        return conv;
    }

    // ------------------------------------------------------------------ messages

    private Js.Obj sendMessage(Hub.Request r) {
        Hub.Client c = r.client();
        long rid = r.rid();
        String me = r.me();
        String conv = Js.str(r.body(), "conv", "");
        String sent = Js.str(r.body(), "nonce", "");
        String nonce = NONCE.matcher(sent).matches() ? sent : "";
        if (Conv.isDm(conv)) {
            String other = Conv.other(conv, me);
            if (other == null) {
                throw new Hub.Refusal("conv.not_found");
            }
            checkPlain();
            checkMessages(me, other);
        } else if (!canRead(me, conv) || hub.circles.has(conv)) {
            throw new Hub.Refusal("conv.not_found"); // nobody can write into an encrypted group like this, not even by mistake
        } else {
            checkPlainGroup();
        }
        Long dup = nonce.isEmpty() ? null : state.byNonce(me, conv, nonce);
        if (dup != null) {
            // repeated after a reconnect: confirm the stored message again
            Runnable refused = () -> c.conn.send(Hub.error(rid, new Hub.Refusal("server.internal")));
            hub.whenStored(dup, () -> {
                if (!dup.equals(state.byNonce(me, conv, nonce))) {
                    refused.run(); // the store did not take the first one
                    return;
                }
                for (ChatMessage m : state.messages.getOrDefault(conv, new ArrayDeque<>())) {
                    if (m.id == dup) {
                        c.conn.send(Js.op("msg").put("message", m.json()).put("nonce", nonce).toString());
                    }
                }
                ok(c, rid);
            }, refused);
            return Hub.ANSWERED;
        }
        hub.accounts.checkMuted(me);
        hub.limits.take(me, LimitService.Limit.RATE_MESSAGES);
        String text = textArg(r.body());
        ChatMessage m = new ChatMessage(state.nextMessageId++, conv, me, text, System.currentTimeMillis());
        try {
            hub.store.append(m, nonce.isEmpty() ? null : nonce);
        } catch (IOException e) {
            throw new UncheckedIOException(e); // nothing was sent, the client may try again
        }
        if (!nonce.isEmpty()) {
            state.nonce(me, conv, nonce, m.id);
        }
        hub.whenStored(m.id, () -> {
            stored(m, nonce);
            ok(c, rid);
        }, () -> {
            state.forgetNonce(me, conv, nonce);
            c.conn.send(Hub.error(rid, new Hub.Refusal("server.internal")));
        });
        return Hub.ANSWERED;
    }

    /** Adds a stored message to its conversation and delivers it. */
    private void stored(ChatMessage m, String nonce) {
        List<String> with = participants(m.conv);
        if (!state.users.containsKey(m.sender) || with.isEmpty() || Conv.isDm(m.conv) && !state.users.keySet().containsAll(with)) {
            return; // the group or an account was deleted meanwhile, and the message with it
        }
        ArrayDeque<ChatMessage> q = state.messages.computeIfAbsent(m.conv, k -> new ArrayDeque<>());
        q.addLast(m);
        while (q.size() > Rules.HISTORY_KEPT) {
            q.removeFirst();
        }
        if (canRead(m.sender, m.conv)) { // may have left the group meanwhile
            state.read(m.sender, m.conv, m.id);
        }
        state.thawRead(m.sender, m.conv); // whoever writes shows that they read
        String withNonce = Js.op("msg").put("message", m.json()).put("nonce", nonce.isEmpty() ? null : nonce).toString();
        String plain = Js.op("msg").put("message", m.json()).toString();
        Marks marks = marks(m.conv);
        for (String p : with) {
            if (m.at >= readableSince(p, m.conv)) { // may have joined meanwhile
                hub.sendTo(p, p.equals(m.sender) ? withNonce : plain);
                send(p, m.conv, marks);
            }
        }
    }

    private static void ok(Hub.Client c, long rid) {
        if (rid >= 0) {
            c.conn.send(Js.op("ok").put("rid", rid).toString());
        }
    }

    private String textArg(JsonObject o) {
        String text = Rules.clean(Js.str(o, "text", ""), Rules.MESSAGE_MAX, true);
        if (text.isEmpty()) {
            throw new Hub.Refusal("msg.empty");
        }
        if (text.codePointCount(0, text.length()) > hub.limits.get(LimitService.Limit.MESSAGE_LENGTH)) {
            throw new Hub.Refusal("msg.too_long", hub.limits.text(LimitService.Limit.MESSAGE_LENGTH)); // never cut unnoticed
        }
        return text;
    }

    /** Direct messages everybody who runs the server can read, for clients that know no others. Old ones stay readable. */
    private void checkPlain() {
        if (hub.limits.get(LimitService.Limit.PLAIN_DM) == 0) {
            throw new Hub.Refusal("chat.plain_off");
        }
    }

    /** The same for the old groups. */
    void checkPlainGroup() {
        if (hub.limits.get(LimitService.Limit.PLAIN_GROUP) == 0) {
            throw new Hub.Refusal("chat.plain_group_off");
        }
    }

    void checkMessages(String from, String to) {
        String refusal = hub.privacy.messageRefusal(from, to);
        if (refusal != null) {
            throw refusal.equals("msg.friends_only") ? new Hub.Refusal(refusal) : new Hub.Refusal(refusal, hub.accounts.profile(to).name);
        }
    }

    private Js.Obj edit(Hub.Request r) {
        String conv = convArg(r);
        if (Conv.isDm(conv)) {
            checkPlain();
            checkMessages(r.me(), Conv.other(conv, r.me())); // a new text is as good as a new message
        } else {
            checkPlainGroup();
        }
        String text = textArg(r.body());
        return change(r, conv, old -> {
            if (!old.sender.equals(r.me()) || old.deleted) {
                throw new Hub.Refusal("msg.edit_own_only");
            }
            return old.edited(text, System.currentTimeMillis());
        });
    }

    private Js.Obj deleteMessage(Hub.Request r) {
        return change(r, convArg(r), old -> {
            if (!old.sender.equals(r.me())) {
                throw new Hub.Refusal("msg.delete_own_only");
            }
            return old.deleted ? old : old.removed(System.currentTimeMillis());
        });
    }

    /** Changes a message in the kept history. Everybody who sees it hears of it once it is stored. */
    private Js.Obj change(Hub.Request r, String conv, UnaryOperator<ChatMessage> change) {
        ArrayDeque<ChatMessage> q = state.messages.get(conv);
        long id = Js.num(r.body(), "id", -1);
        ChatMessage old = q == null ? null : q.stream().filter(m -> m.id == id).findFirst().orElse(null);
        if (old == null || old.at < readableSince(r.me(), conv)) {
            throw new Hub.Refusal("msg.not_found");
        }
        ChatMessage m = change.apply(old);
        List<ChatMessage> l = new ArrayList<>(q);
        l.set(l.indexOf(old), m);
        q.clear();
        q.addAll(l);
        try {
            hub.store.update(m, q);
        } catch (IOException e) {
            Log.warn("Writing message change failed: " + e);
        }
        hub.changed();
        Runnable then = () -> {
            if (!state.users.containsKey(m.sender)) {
                return; // the account was deleted meanwhile
            }
            String msg = Js.op("msg.update").put("message", m.json()).toString();
            for (String p : participants(conv)) {
                if (m.at >= readableSince(p, conv)) {
                    hub.sendTo(p, msg);
                }
            }
            ok(r.client(), r.rid());
        };
        hub.whenStored(0, then, then);
        return Hub.ANSWERED;
    }

    private Js.Obj search(Hub.Request r) {
        String q = Rules.clean(Js.str(r.body(), "q", ""), 64, false).toLowerCase(Locale.ROOT);
        if (q.length() < 2) {
            throw new Hub.Refusal("msg.search_short");
        }
        String only = Js.str(r.body(), "conv", "");
        List<ChatMessage> hits = new ArrayList<>();
        for (Map.Entry<String, ArrayDeque<ChatMessage>> e : state.messages.entrySet()) {
            if ((!only.isEmpty() && !only.equals(e.getKey())) || !canRead(r.me(), e.getKey())) {
                continue;
            }
            long since = readableSince(r.me(), e.getKey());
            for (ChatMessage m : e.getValue()) {
                if (!m.deleted && m.at >= since && m.text.toLowerCase(Locale.ROOT).contains(q)) {
                    hits.add(m);
                }
            }
        }
        hits.sort(Comparator.comparingLong((ChatMessage m) -> m.id).reversed());
        return r.ok().put("messages", Js.array(hits.subList(0, Math.min(50, hits.size())), ChatMessage::json));
    }

    private Js.Obj history(Hub.Request r) {
        String conv = convArg(r);
        long since = readableSince(r.me(), conv);
        long before = Js.num(r.body(), "before", 0);
        int max = (int) Math.max(1, Math.min(100, Js.num(r.body(), "limit", Rules.HISTORY_PAGE)));
        ArrayDeque<ChatMessage> page = new ArrayDeque<>();
        boolean more = false;
        for (Iterator<ChatMessage> it = state.messages.getOrDefault(conv, new ArrayDeque<>()).descendingIterator(); it.hasNext(); ) {
            ChatMessage m = it.next();
            if (before > 0 && m.id >= before) {
                continue;
            }
            if (m.at < since) {
                break;
            }
            if (page.size() >= max) {
                more = true;
                break;
            }
            page.addFirst(m);
        }
        r.client().conn.send(Js.op("history").put("conv", conv).put("messages", Js.array(new ArrayList<>(page), ChatMessage::json))
                .put("complete", !more).toString());
        return null;
    }

    // ------------------------------------------------------------------ read positions, muting

    private Js.Obj read(Hub.Request r) {
        String me = r.me();
        String conv = Js.str(r.body(), "conv", "");
        if (!canRead(me, conv)) {
            return Hub.ANSWERED;
        }
        long id = Math.min(Js.num(r.body(), "id", 0), newest(conv));
        long before = state.reads.getOrDefault(me, Map.of()).getOrDefault(conv, 0L);
        if (id <= before) {
            send(me, conv);
            return Hub.ANSWERED;
        }
        List<String> told = new ArrayList<>(List.of(me)); // for the others even a message that says nothing new would tell
        if (hub.privacy.invisible(me)) {
            state.freezeRead(me, conv);
        } else {
            for (String p : participants(conv)) {
                if (p.equals(me)) {
                    continue;
                }
                if (hub.privacy.seesReads(p, me, conv)) {
                    told.add(p);
                } else {
                    state.freezeRead(me, conv, p, before);
                }
            }
        }
        state.read(me, conv, id);
        send(told, conv);
        return Hub.ANSWERED;
    }

    private long newest(String conv) {
        ArrayDeque<ChatMessage> q = state.messages.get(conv);
        return q == null || q.isEmpty() ? 0 : q.peekLast().id;
    }

    /** Whoever may see again that the player is there also sees how far the player read meanwhile. */
    void showReads(String uuid) {
        if (hub.privacy.invisible(uuid)) {
            return; // to nobody
        }
        for (String conv : state.frozenReads(uuid)) {
            List<String> still = new ArrayList<>();
            List<String> now = new ArrayList<>();
            long real = state.reads.getOrDefault(uuid, Map.of()).getOrDefault(conv, 0L);
            for (String p : participants(conv)) {
                if (p.equals(uuid)) {
                    continue;
                }
                if (!hub.privacy.seesReads(p, uuid, conv)) {
                    still.add(p);
                } else if (state.shownRead(p, uuid, conv) != real) {
                    now.add(p);
                }
            }
            state.thawRead(uuid, conv, still);
            send(now, conv);
        }
    }

    private Js.Obj mute(Hub.Request r) {
        String conv = convArg(r);
        state.mute(r.me(), conv, Js.bool(r.body(), "muted", false));
        send(r.me(), conv);
        return null;
    }

    private Js.Obj archive(Hub.Request r) {
        String conv = Js.str(r.body(), "conv", "");
        boolean on = Js.bool(r.body(), "on", false);
        if (on && !hub.chat.has(conv)) { // one that is gone can always be taken back
            conv = convArg(r);
        }
        if (on && !canRead(r.me(), conv)) {
            throw new Hub.Refusal("conv.not_found");
        }
        state.archive(r.me(), conv, on);
        hub.sendTo(r.me(), ChatService.CAP, Js.op("conv.archived").put("conv", conv).put("on", on).toString());
        return null;
    }

    JsonArray archived(String uuid) {
        return Js.array(state.archived.getOrDefault(uuid, Set.of()).stream().sorted().toList(), Js::prim);
    }

    /** New members only count messages after joining as unread, and see no newer read marks than others who may not see a player. */
    void joined(String uuid, String conv) {
        state.read(uuid, conv, newest(conv));
        for (String p : participants(conv)) {
            Map<String, Long> shown = state.shownTo(p, conv);
            if (!shown.isEmpty() && !p.equals(uuid) && !hub.privacy.invisible(p) && !hub.privacy.seesReads(uuid, p, conv)) {
                state.freezeRead(p, conv, uuid, Collections.min(shown.values()));
            }
        }
    }

    /** Deletes a conversation with everything in it. */
    void delete(String conv) {
        state.forget(conv);
        try {
            hub.store.deleteConversation(conv);
        } catch (IOException e) {
            Log.warn("Deleting a conversation failed: " + e);
        }
        hub.changed();
    }

    /**
     * An account is deleted: its direct conversations end, and what it wrote in groups goes too. The clients of the others
     * hear of the new state; texts they already show stay there until they connect again.
     */
    void forgetAccount(String uuid) {
        Set<String> direct = new HashSet<>();
        for (Set<String> convs : List.of(state.messages.keySet(), state.reads.getOrDefault(uuid, Map.of()).keySet(),
                state.muted.getOrDefault(uuid, Set.of()), state.archived.getOrDefault(uuid, Set.of()))) {
            convs.stream().filter(conv -> Conv.involves(conv, uuid)).forEach(direct::add);
        }
        for (String other : state.users.keySet()) {
            String conv = other.equals(uuid) ? "" : Conv.dm(uuid, other);
            if (state.reads.getOrDefault(other, Map.of()).containsKey(conv) || state.muted.getOrDefault(other, Set.of()).contains(conv)
                    || state.archived.getOrDefault(other, Set.of()).contains(conv)) {
                direct.add(conv);
            }
        }
        for (String conv : direct) {
            delete(conv);
            send(Conv.other(conv, uuid), conv);
        }
        for (Map.Entry<String, ArrayDeque<ChatMessage>> e : List.copyOf(state.messages.entrySet())) {
            if (e.getValue().removeIf(m -> m.sender.equals(uuid))) {
                if (e.getValue().isEmpty()) {
                    state.messages.remove(e.getKey());
                }
                send(participants(e.getKey()), e.getKey());
            }
        }
    }

    // ------------------------------------------------------------------ views

    /**
     * How far the participants read, for everybody at once: a message to a large group must not cost members times members.
     *
     * @param furthest who read furthest, up to {@code first}; the others read up to {@code second}
     * @param single those of whom single viewers see an old mark
     */
    private record Marks(String furthest, long first, long second, List<String> single) {
    }

    private Marks marks(String conv) {
        String furthest = "";
        long first = 0;
        long second = 0;
        List<String> single = new ArrayList<>();
        for (String p : participants(conv)) {
            long read = state.shownRead(p, conv);
            if (!state.shownTo(p, conv).isEmpty()) {
                single.add(p);
            } else if (read > first) {
                second = first;
                first = read;
                furthest = p;
            } else {
                second = Math.max(second, read);
            }
        }
        return new Marks(furthest, first, second, single);
    }

    ConversationInfo info(String uuid, String conv) {
        return info(uuid, conv, marks(conv));
    }

    private ConversationInfo info(String uuid, String conv, Marks marks) {
        ArrayDeque<ChatMessage> q = state.messages.get(conv);
        long lastRead = state.reads.getOrDefault(uuid, Map.of()).getOrDefault(conv, 0L);
        int unread = 0;
        ChatMessage last = null;
        if (q != null) {
            long since = readableSince(uuid, conv);
            for (Iterator<ChatMessage> it = q.descendingIterator(); it.hasNext(); ) {
                ChatMessage m = it.next();
                if (m.at < since || last != null && m.id <= lastRead) {
                    break;
                }
                if (last == null) {
                    last = m;
                }
                if (m.id > lastRead && !m.sender.equals(uuid)) {
                    unread++;
                }
            }
        }
        long others = uuid.equals(marks.furthest) ? marks.second : marks.first;
        for (String p : marks.single) {
            if (!p.equals(uuid)) {
                others = Math.max(others, state.shownRead(uuid, p, conv));
            }
        }
        boolean muted = state.muted.getOrDefault(uuid, Set.of()).contains(conv);
        return new ConversationInfo(conv, unread, lastRead, others, last, muted);
    }

    /** The direct conversations of a player: those with messages and those with friends. */
    void welcome(String uuid, List<ConversationInfo> convs) {
        for (String conv : state.messages.keySet()) {
            if (Conv.isDm(conv) && Conv.involves(conv, uuid)) {
                convs.add(info(uuid, conv));
            }
        }
        for (String f : hub.friends.of(uuid)) {
            String conv = Conv.dm(uuid, f);
            if (!state.messages.containsKey(conv)) {
                convs.add(info(uuid, conv));
            }
        }
    }

    void send(String uuid, String conv) {
        send(List.of(uuid), conv);
    }

    private void send(List<String> to, String conv) {
        if (!to.isEmpty()) {
            Marks marks = marks(conv);
            to.forEach(p -> send(p, conv, marks));
        }
    }

    private void send(String uuid, String conv, Marks marks) {
        String msg = Js.op("conv").put("info", info(uuid, conv, marks).json()).toString();
        if (hub.circles.has(conv)) {
            hub.sendTo(uuid, CircleService.CAP, msg);
        } else {
            hub.sendTo(uuid, msg);
        }
    }
}
