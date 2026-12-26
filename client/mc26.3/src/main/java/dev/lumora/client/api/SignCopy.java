package dev.lumora.client.api;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.util.Unit;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The text of a sign on its way to the sign that replaces it ({@code Building#replace}, API 1.16). Since 26.3 the item
 * that places a sign can carry the text of both sides with colours and glow, and the wax, for every player in creative
 * mode. Only commands behind the text need operator rights; those travel as {@code block_entity_data}.
 */
final class SignCopy {
    /** How long the server may take to open the editor of the new sign. */
    private static final long WAIT_NANOS = 5_000_000_000L;
    /** Replaced signs whose editor the server is about to open. */
    private static final Map<BlockPos, SignCopy> EXPECTED = new HashMap<>();

    private final SignBlockEntity sign;
    private final List<String> lines;
    private long until;

    private SignCopy(SignBlockEntity sign) {
        this.sign = sign;
        this.lines = sign.getText(SignTextSlot.FRONT).getMessages(false).stream().map(Component::getString).toList();
    }

    /** The text to carry over, null if the block is no sign or the item places no sign of the same kind. */
    static SignCopy of(BlockEntity old, ItemStack with) {
        return old instanceof SignBlockEntity s && with.getItem() instanceof BlockItem item
                && s.getType().isValid(item.getBlock().defaultBlockState()) ? new SignCopy(s) : null;
    }

    /** Whether everything on the sign comes along: click commands only for operators. */
    static boolean complete(SignBlockEntity sign, LocalPlayer player) {
        return player.canUseGameMasterBlocks() || !sign.getText(SignTextSlot.FRONT).hasAnyClickCommands(false)
                && !sign.getText(SignTextSlot.BACK).hasAnyClickCommands(false);
    }

    /** Puts the sign's data on the item that places the new one. */
    void applyTo(ItemStack with, LocalPlayer player) {
        with.set(DataComponents.SIGN_TEXT_FRONT, sign.getText(SignTextSlot.FRONT));
        with.set(DataComponents.SIGN_TEXT_BACK, sign.getText(SignTextSlot.BACK));
        if (sign.isWaxed()) {
            with.set(DataComponents.WAXED, Unit.INSTANCE);
        }
        if (player.canUseGameMasterBlocks()) {
            with.set(DataComponents.BLOCK_ENTITY_DATA,
                    TypedEntityData.of(sign.getType(), sign.saveCustomOnly(player.registryAccess())));
        }
    }

    /** Whether the server opens the editor after placing the new sign: only when its front can be edited. */
    boolean opensEditor(LocalPlayer player) {
        return !sign.isWaxed() && sign.getText(SignTextSlot.FRONT).hasEditableText(false);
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
    static boolean answerEditor(LocalPlayer player, SignBlockEntity opened, SignTextSlot slot) {
        SignCopy copy = EXPECTED.remove(opened.getBlockPos());
        if (copy == null || !(slot == SignTextSlot.FRONT) || System.nanoTime() - copy.until > 0) {
            return false;
        }
        player.connection.send(new ServerboundSignUpdatePacket(opened.getBlockPos(), copy.lines, SignTextSlot.FRONT));
        return true;
    }
}
