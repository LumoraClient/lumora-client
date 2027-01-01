package dev.lumora.social;

import dev.lumora.social.model.FriendWorld;
import dev.lumora.social.model.Profile;

/** What happens with shared worlds right now, on the worker thread of the {@link SocialClient}. */
public interface WorldListener {
    /** A friend joins the own world: the host opens its side of the tunnel with the ticket, which is good for a few seconds. */
    void guest(Profile guest, String ticket);

    /** A friend invites this player into the own world. */
    void invited(String uuid, FriendWorld world);
}
