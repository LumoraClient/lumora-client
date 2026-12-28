package dev.lumora.core.social;

import dev.lumora.api.addon.AddonContext;
import dev.lumora.api.addon.LumoraAddon;
import dev.lumora.api.config.BooleanSetting;
import dev.lumora.api.config.SettingsGroup;
import dev.lumora.api.event.client.ClientTickEvent;
import dev.lumora.api.event.client.WorldLeaveEvent;
import dev.lumora.social.SocialClient;
import dev.lumora.social.model.Friend;
import dev.lumora.social.model.FriendMetas;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Built-in module "Friend Marks": a heart in the color of the friend before the names of friends on this server, above
 * their heads and in the tab list. Which friends are here comes from the game's own tab list; the mark says nothing about
 * whether a friend uses Lumora now. The list is compared with the friends at most once a second and only after a change.
 */
public final class FriendMarksModule implements LumoraAddon {
    public static final String ID = "lumora-friend-marks";
    static final String K = "lumora.friendmarks.";

    private final Supplier<LumoraSocial> social;
    private final LeadingMarks marks;
    BooleanSetting aboveHead;
    BooleanSetting tabList;
    BooleanSetting colors;
    private long revision = -1;
    private Set<String> here = Set.of();
    private Map<UUID, Integer> friends = Map.of();
    private boolean withColors;
    private int ticks;

    public FriendMarksModule(Supplier<LumoraSocial> social, LeadingMarks marks) {
        this.social = social;
        this.marks = marks;
    }

    @Override
    public void onInitialize(AddonContext context) {
        settings(context.configuration().settings());
    }

    void settings(SettingsGroup s) {
        aboveHead = s.toggle("above_head", true).name(K + "setting.above_head").description(K + "setting.above_head.description");
        tabList = s.toggle("tab_list", true).name(K + "setting.tab_list").description(K + "setting.tab_list.description");
        colors = s.toggle("colors", true).name(K + "setting.colors").description(K + "setting.colors.description");
    }

    @Override
    public void onEnable(AddonContext context) {
        context.events().subscribe(ClientTickEvent.class, e -> tick());
        context.events().subscribe(WorldLeaveEvent.class, e -> clear());
    }

    @Override
    public void onDisable(AddonContext context) {
        clear();
    }

    private void clear() {
        revision = -1;
        here = Set.of();
        friends = Map.of();
        marks.friends(friends, false, false);
    }

    void tick() {
        if (++ticks < 20) {
            return;
        }
        ticks = 0;
        LumoraSocial s = social.get();
        SocialClient c = s == null ? null : s.client();
        if (c == null) {
            return;
        }
        Set<String> now = s.serverPlayers().uuids();
        if (c.revision() != revision || now != here || colors.get() != withColors) {
            revision = c.revision();
            here = now;
            withColors = colors.get();
            friends = marked(c, now, withColors);
        }
        marks.friends(friends, aboveHead.get(), tabList.get());
    }

    /** The friends among the players of the tab list with the color of their mark. */
    static Map<UUID, Integer> marked(SocialClient c, Set<String> here, boolean colors) {
        Map<UUID, Integer> out = new HashMap<>();
        if (!here.isEmpty()) {
            FriendMetas metas = c.metas();
            for (Friend f : c.friends()) {
                if (here.contains(f.profile.uuid)) {
                    out.put(SocialInfoImpl.uuid(f.profile.uuid), colors ? metas.of(f.profile.uuid).color : LeadingMarks.NO_COLOR);
                }
            }
        }
        return out;
    }
}
