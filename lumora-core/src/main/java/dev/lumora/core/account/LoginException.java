package dev.lumora.core.account;

/** Signing in or switching failed; both texts are meant for the player and never contain a token. */
final class LoginException extends Exception {
    private static final long serialVersionUID = 1L;

    final String german;

    LoginException(String german, String english) {
        super(english);
        this.german = german;
    }
}
