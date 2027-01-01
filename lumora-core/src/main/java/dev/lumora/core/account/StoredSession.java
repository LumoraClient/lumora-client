package dev.lumora.core.account;

/**
 * A signed-in Minecraft account as launcher and game store it. {@link #toString()} leaves the tokens out.
 *
 * @param uuid         without dashes
 * @param expiresAt    when the access token ends (epoch seconds), 0: unknown
 * @param refreshToken Microsoft's token for a new access token without signing in again
 */
record StoredSession(String name, String uuid, String xuid, String accessToken, long expiresAt, String refreshToken) {
    /** Still good for at least five minutes. */
    boolean valid(long nowSeconds) {
        return accessToken != null && nowSeconds + 300 < expiresAt;
    }

    @Override
    public String toString() {
        return "StoredSession[" + name + "]";
    }
}
