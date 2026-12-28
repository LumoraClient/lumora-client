package dev.lumora.core.interaction;

import dev.lumora.core.LumoraCore;
import dev.lumora.core.social.LumoraSocial;
import dev.lumora.core.social.SocialFixture;
import dev.lumora.social.model.Friend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The entries of the category "Lumora" in the player menu. */
class LumoraEntriesTest {
    private static final UUID ALEX = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @TempDir
    Path dir;
    private SocialFixture f;

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        f = new SocialFixture(dir);
        Field social = LumoraCore.class.getDeclaredField("social");
        social.setAccessible(true);
        social.set(f.core, f.social);
        assertEquals(LumoraSocial.class, f.core.social().getClass());
    }

    @AfterEach
    void tearDown() {
        f.close();
    }

    private PlayerMenuRegistry registry() {
        return f.core.interaction().registry();
    }

    private PlayerInteraction.Target target(UUID id) {
        PlayerInteraction.Target t = new PlayerInteraction.Target(id, "Alex", true, 0);
        t.owner = f.core.interaction();
        return t;
    }

    private List<String> lumora(PlayerInteraction.Target t) {
        return registry().visible(t).stream().filter(o -> "Lumora".equals(o.entry().category())).map(o -> o.entry().id()).toList();
    }

    @Test
    void onlyForRealPlayersWithAConnection() {
        assertEquals(List.of(), lumora(target(ALEX)), "not connected");
        f.receive(SocialFixture.welcome(List.of(new Friend(SocialFixture.ALEX, SocialFixture.MENU, 1))));
        assertEquals(List.of("profile", "block", "report", "remove"), lumora(target(ALEX)));
        assertEquals(List.of(), lumora(target(new UUID(0x1111111111112111L, 0x8111111111111111L))), "an NPC of the server");
    }

    @Test
    void blockingAndRemovingAskFirst() {
        f.receive(SocialFixture.welcome(List.of(new Friend(SocialFixture.ALEX, SocialFixture.MENU, 1))));
        PlayerInteraction.Target t = target(ALEX);
        for (String id : List.of("block", "remove")) {
            PlayerMenuRegistry.Owned o = registry().visible(t).stream().filter(x -> x.entry().id().equals(id)).findFirst().orElseThrow();
            assertTrue(o.entry().keepsMenuOpen());
            String before = registry().label(o, t);
            registry().select(o, t);
            assertEquals("Really " + id + " Alex?", registry().label(o, t));
            assertTrue(!before.equals(registry().label(o, t)));
        }
    }
}
