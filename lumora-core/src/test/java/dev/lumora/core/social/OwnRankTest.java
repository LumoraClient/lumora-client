package dev.lumora.core.social;

import dev.lumora.social.model.Profile;
import dev.lumora.social.model.Rank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The Lumora rank of the account in the game, for the account card of the server and world lists. */
class OwnRankTest {
    @Test
    void comesFromTheServerAndOnlyForTheAccountThatIsSignedIn(@TempDir Path dir) throws Exception {
        try (SocialFixture f = new SocialFixture(dir)) {
            Profile me = f.social.client().self();
            assertEquals(Rank.USER, f.social.ownRank(me.uuid), "the server has not answered yet");
            f.receive(SocialFixture.settings("welcome", "online").put("self", new Profile(me.uuid, me.name, Rank.TEAM).json()));
            assertEquals(Rank.TEAM, f.social.ownRank(me.uuid));
            String dashed = me.uuid.replaceFirst("(.{8})(.{4})(.{4})(.{4})(.{12})", "$1-$2-$3-$4-$5");
            assertEquals(Rank.TEAM, f.social.ownRank(dashed));
            assertEquals(Rank.USER, f.social.ownRank(SocialFixture.ALEX.uuid), "another account");
            assertEquals(Rank.USER, f.social.ownRank(""));
            assertEquals(Rank.USER, f.social.ownRank(null));
        }
    }
}
