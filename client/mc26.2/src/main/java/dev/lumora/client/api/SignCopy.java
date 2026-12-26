package dev.lumora.client.api;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;

import java.util.HashMap;
import java.util.Map;

/**
 * The text of a sign on its way to the sign that replaces it ({@code Building#replace}, API 1.16). Minecraft takes the
 * whole sign (both sides, colours, glow, wax) as {@code block_entity_data} of the item, but only from operators in
 * creative mode. Without those rights the player could only type the text again: that is what happens then, for the
 * front, by answering the editor the server opens after placing a sign.
 */
final class SignCopy {
    /** How long the server may take to open the editor of the new sign. */
    private static final long WAIT_NANOS = 5_000_000_000L;
    /** Replaced signs whose editor the server is about to open. */
    private static final Map<BlockPos, SignCopy> EXPECTED = new HashMap<>();

    private final SignBlockEntity sign;
    private final String[] lines;
    private long until;

    private SignCopy(SignBlockEntity sign) {
        this.sign = sign;
        this.lines = front(sign);
    }

    /** The text to carry over, null if the block is no sign or the item places no sign of the same kind. */
    static SignCopy of(BlockEntity old, ItemStack with) {
        return old instanceof SignBlockEntity s && with.getItem() instanceof BlockItem item
                && s.getType().isValid(item.getBlock().defaultBlockState()) ? new SignCopy(s) : null;
    }

    private static String[] front(SignBlockEntity sign) {
        String[] out = new String[SignText.LINES];
        for (int i = 0; i < out.length; i++) {
            out[i] = sign.getFrontText().getMessage(i, false).getString();
        }
        return out;
    }

    /** Whether everything on the sign comes along: always for operators, otherwise plain text on the front only. */
    static boolean complete(SignBlockEntity sign, LocalPlayer player) {
        if (player.canUseGameMasterBlocks()) {
            return true;
        }
        SignText front = sign.getFrontText();
        if (sign.isWaxed() || !blank(sign.getBackText())) {
            return false;
        }
        if (blank(front)) {
            return true;
        }
        for (Component line : front.getMessages(false)) {
            if (!line.equals(Component.literal(line.getString()))) {
                return false;
            }
        }
        return front.getColor() == DyeColor.BLACK && !front.hasGlowingText();
    }

    private static boolean blank(SignText text) {
        for (Component line : text.getMessages(false)) {
            if (!line.getString().isEmpty()) {
                return false;
            }
        }
        return true;
    }

    /** Puts the sign's data on the item that places the new one. */
    void applyTo(ItemStack with, LocalPlayer player) {
        if (player.canUseGameMasterBlocks()) {
            with.set(DataComponents.BLOCK_ENTITY_DATA,
                    TypedEntityData.of(sign.getType(), sign.saveCustomOnly(player.registryAccess())));
        }
    }

    /** Whether the server opens the editor after placing the new sign: not when the item brought a text along. */
    boolean opensEditor(LocalPlayer player) {
        return !player.canUseGameMasterBlocks() || !sign.isWaxed() && blank(sign.getFrontText()) && blank(sign.getBackText());
    }

    /** The next editor the server opens for this sign is answered with the old text instead of being shown. */
    void expectEditor() {
        long now = System.nanoTime();
        EXPECTED.values().removeIf(c -> now - c.until > 0);
        until = now + WAIT_NANOS;
        EXPECTED.put(sign.getBlockPos().immutable(), this);
    }

    /** Minecraft refused the new sign: no editor will come. */
    void forget() {
        EXPECTED.remove(sign.getBlockPos());
    }

    /**
     * Called when Minecraft is about to open the sign editor.
     *
     * @return true if the sign was just replaced: the server got the old text, as if the editor had been closed at once
     */
    static boolean answerEditor(LocalPlayer player, SignBlockEntity opened, boolean front) {
        SignCopy copy = EXPECTED.remove(opened.getBlockPos());
        if (copy == null || !front || System.nanoTime() - copy.until > 0) {
            return false;
        }
        player.connection.send(new ServerboundSignUpdatePacket(opened.getBlockPos(), true,
                copy.lines[0], copy.lines[1], copy.lines[2], copy.lines[3]));
        return true;
    }
}
