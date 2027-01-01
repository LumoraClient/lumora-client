package dev.lumora.core.account;

import java.util.UUID;

/** What switching the Minecraft account needs from the running version. */
public interface AccountPlatform {
    /**
     * Prepares everything Minecraft keeps for an account (may ask Mojang's services, so never on the client thread).
     *
     * @return puts the account in place; run on the client thread and only while no world is open
     */
    Runnable prepare(String name, UUID uuid, String accessToken) throws Exception;
}
