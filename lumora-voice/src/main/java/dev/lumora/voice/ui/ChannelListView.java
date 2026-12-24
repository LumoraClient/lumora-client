package dev.lumora.voice.ui;

import dev.lumora.voice.VoiceClient;
import dev.lumora.voice.VoiceConfig.Service;
import dev.lumora.voice.protocol.VoiceChannels;
import dev.lumora.voice.protocol.VoicePackets;
import dev.lumora.voice.protocol.VoiceProtocol;
import dev.lumora.voice.svc.SvcGroups;
import dev.lumora.voice.platform.VoicePlatform;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * "Voice channels" (key B, or the button in the settings card): the Laby voice channels the server announces, or the
 * groups of Simple Voice Chat or Plasmo Voice; tabs switch between them when you are connected to several. A click joins
 * one (password dialog if needed); create one, reload the Laby list or leave the group.
 */
public final class ChannelListView extends ListDialog {
    /** Member lines per channel or group before "+ n more". */
    static final int MAX_MEMBERS = 8;
    /** Narrower tabs show the short name of the service. */
    private static final int FULL_NAME_TAB = 122;
    private final VoiceClient voice;
    /** The service whose list is shown; it stays until the player chooses another tab or the service is gone. */
    private Service selected;

    public ChannelListView(VoiceClient voice, ViewHost host) {
        super(host, host.text("lumoravoice.channel.title"));
        this.voice = voice;
    }

    /** Connected services with channels or groups, best first; Plasmo groups that only work by command come last. */
    private List<Service> available() {
        var out = new ArrayList<Service>();
        for (var service : voice.connectedServices()) {
            if (service == Service.LABY ? voice.channels() != null : service == Service.PLASMO_VOICE ? voice.plasmoGroups() != null : voice.groups() != null) out.add(service);
        }
        if (voice.plasmoGroupsByCommand()) out.add(Service.PLASMO_VOICE);
        if (out.isEmpty() && voice.channels() != null) out.add(Service.LABY); // still connecting
        return out;
    }

    /** The service shown: the chosen one, else the one you are in a group or channel of, else the best; {@code null} without any. */
    private Service selected() {
        var available = available();
        if (selected == null || !available.contains(selected)) {
            var next = available.stream().filter(this::joined).findFirst().orElse(available.isEmpty() ? null : available.getFirst());
            if (next != selected) select(next);
        }
        return selected;
    }

    private void select(Service service) {
        selected = service;
        info = error = ""; // messages of the other list
        startAt(0);
    }

    /** You are in a group of this service, or in a Laby channel other than the surroundings. */
    private boolean joined(Service service) {
        var channels = voice.channels(); var plasmo = voice.plasmoGroups();
        return switch (service) {
            case LABY -> channels != null && !channels.currentId().equals(VoiceChannels.PROXIMITY);
            case PLASMO_VOICE -> plasmo != null && plasmo.current() != null;
            default -> voice.ownGroup() != null;
        };
    }

    @Override
    protected boolean tabbed() { return available().size() > 1; }

    @Override
    protected List<Control> tabs() {
        var available = available(); boolean full = tabWidth(Math.max(1, available.size())) >= FULL_NAME_TAB;
        return available.stream().map(service -> new Control(full ? service.label() : voice.shortName(service), "", () -> "", () -> { select(service); refresh(); })
                .compact().toggle(() -> service == selected)).toList();
    }

    /** While you are in a private group, the people nearby in the other voice chats do not hear you. */
    @Override
    protected String note() {
        var reach = voice.talkingTo();
        if (reach.isEmpty() || reach.size() >= voice.connectedServices().size()) return "";
        return t("lumoravoice.channel.only_here", String.join(", ", reach.stream().map(Service::label).toList()));
    }

    @Override
    protected String title() { var service = selected(); return service == null || service == Service.LABY ? super.title() : t("lumoravoice.group.title"); }

    @Override
    protected Object state() {
        var service = selected();
        if (service == null) return voice.connected();
        var available = available();
        var state = voice.channels(); var groups = voice.groups(); var plasmo = voice.plasmoGroups();
        if (service == Service.LABY && state != null) return List.of(available, service, state.channels(), state.currentId(), state.users(), state.alert());
        if (service == Service.SIMPLE_VOICE_CHAT && groups != null) {
            var list = groups.list();
            return List.of(available, service, list, Objects.toString(voice.ownGroup()), list.stream().map(g -> voice.groupMemberList(g.id())).toList(), groups.alert());
        }
        if (service == Service.PLASMO_VOICE && plasmo != null) return List.of(available, service, plasmo.groups(), Objects.toString(plasmo.current()), plasmo.members(), plasmo.alert());
        return List.of(available, service);
    }

    @Override
    protected List<Control> entries() {
        var service = selected();
        if (service == null) return List.of();
        return switch (service) { case LABY -> channelEntries(); case PLASMO_VOICE -> plasmoEntries(); default -> groupEntries(); };
    }

    /** Laby voice channels. */
    private List<Control> channelEntries() {
        var state = voice.channels();
        if (state == null) return List.of();
        UUID current = state.currentId();
        var users = state.users();
        List<Control> out = new ArrayList<>();
        for (var channel : state.channels()) {
            long members = users.stream().filter(u -> u.channelId().equals(channel.id())).count();
            boolean joined = current.equals(channel.id());
            String label = voice.channelName(channel) + (members > 0 ? " · " + members : "");
            String description = t(channel.proximity() ? "lumoravoice.channel.with_proximity" : "lumoravoice.channel.without_proximity");
            out.add(new Control(label, description, () -> action(joined, channel.password()), () -> join(channel, joined))
                    .toggle(() -> joined));
            members(out, users.stream().filter(u -> u.channelId().equals(channel.id()) && !voice.blocked(u.id()))
                    .map(u -> new VoicePlatform.Named(u.id(), u.name())).sorted(Comparator.comparing(VoicePlatform.Named::name, String.CASE_INSENSITIVE_ORDER)).toList());
        }
        return out;
    }

    /** Simple Voice Chat groups. */
    private List<Control> groupEntries() {
        var groups = voice.groups();
        if (groups == null) return List.of();
        UUID own = voice.ownGroup();
        List<Control> out = new ArrayList<>();
        for (var group : groups.list()) {
            int members = voice.groupMembers(group.id());
            boolean joined = group.id().equals(own);
            String label = group.name() + (members > 0 ? " · " + members : "");
            String description = t(group.type().labelKey()) + ": " + t(group.type().descriptionKey()) + withPassword(group.password());
            out.add(new Control(label, description, () -> action(joined, group.password()), () -> joinGroup(group, joined))
                    .toggle(() -> joined));
            members(out, voice.groupMemberList(group.id()));
        }
        return out;
    }

    /** Groups of Plasmo Voice (pv-addon-groups): members are known for the own group only. */
    private List<Control> plasmoEntries() {
        var plasmo = voice.plasmoGroups();
        if (plasmo == null) return List.of();
        var current = plasmo.current();
        List<Control> out = new ArrayList<>();
        var list = new ArrayList<>(plasmo.groups());
        if (current != null && list.stream().noneMatch(g -> g.id().equals(current.id()))) list.addFirst(current);
        for (var group : list) {
            boolean joined = current != null && group.id().equals(current.id());
            int members = joined ? plasmo.members().size() : group.online();
            String label = group.name() + (members > 0 ? " · " + members : "");
            String description = switch (group.joinState()) {
                case "BANNED" -> t("lumoravoice.group.banned");
                case "NO_PERMISSION" -> t("lumoravoice.group.join_not_allowed");
                default -> t("lumoravoice.group.without_proximity") + withPassword(group.password());
            };
            boolean closed = group.joinState().equals("BANNED") || group.joinState().equals("NO_PERMISSION");
            var row = new Control(label, description, () -> closed && !joined ? "" : action(joined, group.password()), () -> joinPlasmo(group, joined))
                    .toggle(() -> joined);
            if (closed && !joined) row.inactive();
            out.add(row);
            if (joined) members(out, plasmo.members().stream().filter(m -> m.online() && !voice.blocked(m.id())).map(m -> new VoicePlatform.Named(m.id(), m.name())).toList());
        }
        return out;
    }

    private void joinPlasmo(dev.lumora.voice.plasmo.PlasmoGroups.Group group, boolean joined) {
        if (joined) return;
        if (group.password()) { host.open(PlasmoGroupPromptView.join(voice, host, group)); return; }
        var plasmo = voice.plasmoGroups();
        if (plasmo == null) return;
        plasmo.join(group.id(), "");
        info = t("lumoravoice.channel.joining", group.name()); error = "";
    }

    /** Member lines under a channel or group: head and name, highlighted while talking; long lists end with "+ n more". */
    private void members(List<Control> out, List<VoicePlatform.Named> members) {
        UUID self = voice.platform().profile().map(p -> p.id()).orElse(null);
        for (int i = 0; i < Math.min(members.size(), MAX_MEMBERS); i++) {
            var member = members.get(i);
            out.add(Control.member(member.id(), member.name(), () -> voice.talking(member.id()), () -> member.id().equals(self) ? t("lumoravoice.channel.you") : ""));
        }
        if (members.size() > MAX_MEMBERS) out.add(Control.member(null, t("lumoravoice.channel.more", members.size() - MAX_MEMBERS), () -> false, () -> ""));
    }

    private void join(VoiceChannels.Channel channel, boolean joined) {
        UUID self = voice.platform().profile().map(p -> p.id()).orElse(null);
        if (joined || self == null) return;
        if (channel.password()) { host.open(ChannelPromptView.join(voice, host, channel.id(), voice.channelName(channel))); return; }
        voice.control(VoicePackets.MOVE_USER, out -> { VoiceProtocol.uuid(out, self); VoiceProtocol.uuid(out, channel.id()); VoiceProtocol.string(out, ""); });
        info = t("lumoravoice.channel.joining", voice.channelName(channel)); error = "";
    }

    private void joinGroup(SvcGroups.Group group, boolean joined) {
        if (joined) return;
        if (group.password()) { host.open(GroupPromptView.join(voice, host, group)); return; }
        voice.joinGroup(group.id(), "");
        info = t("lumoravoice.channel.joining", group.name()); error = "";
    }

    @Override
    protected String emptyText() {
        if (!voice.config().enabled) return t("lumoravoice.channel.voice_off");
        if (!voice.connected()) return t("lumoravoice.channel.not_connected", voice.status());
        var service = selected();
        if (service == null) return t("lumoravoice.group.not_supported", voice.serviceName());
        if (service == Service.LABY) return t("lumoravoice.channel.none");
        return t(service == Service.PLASMO_VOICE && voice.plasmoGroupsByCommand() ? "lumoravoice.group.by_command" : "lumoravoice.group.none");
    }

    /** Without a microphone or speaker, or while a blocked player pauses the microphone, being connected is not enough. */
    @Override
    protected String problem() { return voice.config().enabled ? voice.problemLine() : ""; }

    /** What a click on a channel or group does. */
    private String action(boolean joined, boolean password) {
        return joined ? t("lumoravoice.channel.joined") : t(password ? "lumoravoice.channel.password" : "lumoravoice.channel.join") + "  ›";
    }

    private String withPassword(boolean password) { return password ? " · " + t("lumoravoice.channel.with_password") : ""; }

    @Override
    protected List<Control> buttons() {
        var service = selected(); var plasmo = voice.plasmoGroups();
        if (service == Service.PLASMO_VOICE && plasmo != null) {
            var create = new Control(t("lumoravoice.channel.create"), t("lumoravoice.group.create.description"), () -> "", () -> host.open(PlasmoGroupPromptView.create(voice, host))).primary();
            var leave = new Control(t("lumoravoice.group.leave"), t("lumoravoice.group.leave.description"), () -> "", () -> {
                plasmo.leave();
                info = t("lumoravoice.group.leaving"); error = "";
            }).compact();
            create.active = plasmo.capabilities().create();
            leave.active = plasmo.current() != null && plasmo.capabilities().leave();
            return List.of(create, leave);
        }
        if (service == Service.SIMPLE_VOICE_CHAT) {
            var create = new Control(t("lumoravoice.channel.create"), t("lumoravoice.group.create.description"), () -> "", () -> host.open(GroupPromptView.create(voice, host))).primary();
            var leave = new Control(t("lumoravoice.group.leave"), t("lumoravoice.group.leave.description"), () -> "", () -> {
                voice.leaveGroup();
                info = t("lumoravoice.group.leaving"); error = "";
            }).compact();
            leave.active = voice.ownGroup() != null;
            return List.of(create, leave);
        }
        var create = new Control(t("lumoravoice.channel.create"), t("lumoravoice.channel.create.description"), () -> "",
                () -> host.open(ChannelPromptView.create(voice, host))).primary();
        var reload = new Control(t("lumoravoice.channel.reload"), t("lumoravoice.channel.reload.description"), () -> "", () -> {
            voice.control(VoicePackets.RESET_CHANNEL_REQUEST, out -> { });
            info = t("lumoravoice.channel.loading"); error = "";
        }).compact();
        create.active = reload.active = service == Service.LABY;
        return List.of(create, reload);
    }

    @Override
    protected void drawContent(dev.lumora.api.render.HudGraphics g) {
        var service = selected();
        var state = voice.channels(); var groups = voice.groups(); var plasmo = voice.plasmoGroups();
        if (service == Service.LABY && state != null && !state.alert().isEmpty() && error.isEmpty()) error = state.alert();
        if (service == Service.SIMPLE_VOICE_CHAT && groups != null && !groups.alert().isEmpty()) { error = groups.alert().in(voice.platform()); info = ""; }
        if (service == Service.PLASMO_VOICE && plasmo != null && !plasmo.alert().isEmpty()) { error = plasmo.alert().in(voice.platform()); info = ""; }
        super.drawContent(g);
    }
}
