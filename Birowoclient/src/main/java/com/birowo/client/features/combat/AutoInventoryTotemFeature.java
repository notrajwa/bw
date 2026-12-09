package com.birowo.client.features.combat;

import java.util.Random;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.DeathScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;

/**
 * Refills the off-hand with a totem, maintaining the configured reserve and reaction behaviour.
 */
public final class AutoInventoryTotemFeature extends Feature {
	private final ConfigValue<Boolean> legitMode = setting(ConfigValues.ofBoolean("legit_mode", false));
	private final ConfigValue<Boolean> keepReserve = setting(ConfigValues.ofBoolean("keep_reserve", true));
	private final ConfigValue<Integer> reserveSlot = setting(ConfigValues.ofInt("reserve_slot", 9, 1, 9));
	private final ConfigValue<Boolean> humanize = setting(ConfigValues.ofBoolean("humanize", true));
	private final ConfigValue<Integer> minimumReaction = setting(
			ConfigValues.ofInt("minimum_reaction_ms", 45, 20, 500));
	private final ConfigValue<Integer> maximumReaction = setting(
			ConfigValues.ofInt("maximum_reaction_ms", 300, 60, 900));
	private final ConfigValue<Integer> swapSpacing = setting(ConfigValues.ofInt("swap_spacing_ms", 100, 0, 1000));
	private final ConfigValue<Boolean> clicksOnlyWhenIdle = setting(
			ConfigValues.ofBoolean("clicks_only_when_idle", false));
	private final ConfigValue<Boolean> moveBypass = setting(ConfigValues.ofBoolean("move_bypass", true));
	private final ConfigValue<Boolean> closeAfterSwap = setting(ConfigValues.ofBoolean("close_after_swap", true));
	private final ConfigValue<Boolean> panicReequip = setting(ConfigValues.ofBoolean("panic_reequip", true));
	private final ConfigValue<Boolean> offhandViaHandSwap = setting(
			ConfigValues.ofBoolean("offhand_via_hand_swap", true));

	private final boolean[] totemSlotMemory = new boolean[PlayerInventory.HOTBAR_SIZE];
	private final Random random = new Random();
	private final AutoInventoryTotemDelay reactionHistory = new AutoInventoryTotemDelay(random);

	private ClientPlayerEntity lastPlayer;
	private Object lastWorld;
	private boolean reequipPending;
	private boolean offhandHasTotem;
	private boolean respawnPending;
	private boolean poppedWithoutMainHandTotem;
	private boolean reactionNotRecorded;
	private boolean offhandSwapInFlight;
	private boolean handSwapActive;
	private int tickCount;
	private int popStartTick;
	private int reequipAtTick;
	private int handSwapStage;
	private int handSwapTotemSlot = -1;
	private int originalSelectedSlot = -1;
	private int lastInteractAge = Integer.MIN_VALUE;
	private int idleTicks;
	private int legitScreenOpenedTick;
	private int legitScreenReadyTick;
	private int legitScreenCloseTick = -1;
	private int screenCooldownUntilTick = Integer.MIN_VALUE;
	private long nextActionTimeMs;
	private long lastPopMs;
	private long lastSwapSentMs;
	private long handSwapSentMs;
	private long lastRespawnMs = -1L;
	private long lastClickSentMs = -1L;
	private float lastTotalHealth;
	private TotemInventoryScreen legitScreen;
	private PendingSwap pendingSwap;

	public AutoInventoryTotemFeature() {
		super("autoinventorytotem", "AutoInventoryTotem",
				"Refills your off-hand with a totem and can maintain a hotbar reserve.",
				FeatureCategory.COMBAT);
		minimumReaction.format(value -> value + " ms");
		maximumReaction.format(value -> value + " ms");
		swapSpacing.format(value -> value + " ms");
	}

	@Override
	protected void onEnable() {
		resetState();
		lastPlayer = null;
		lastWorld = null;
		lastRespawnMs = -1L;
	}

	@Override
	protected void onDisable() {
		MinecraftClient client = MinecraftClient.getInstance();
		restoreSelectedSlot(client);
		closeLegitScreen(client);
		resetState();
	}

	@Override
	public void onTick() {
		tickCount++;
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.world == null || client.interactionManager == null) {
			clearTransientState(client);
			lastPlayer = null;
			lastWorld = null;
			return;
		}

		ClientPlayerEntity player = client.player;
		if (lastPlayer != null && (lastPlayer != player || lastWorld != client.world || player.age < lastPlayer.age)) {
			restoreSelectedSlot(client);
			closeLegitScreen(client);
			resetState();
			lastRespawnMs = System.currentTimeMillis();
		}
		lastPlayer = player;
		lastWorld = client.world;

		if (!player.isAlive() || client.currentScreen instanceof DeathScreen) {
			handleDeath(client);
			return;
		}
		if (respawnPending) {
			respawnPending = false;
			lastRespawnMs = System.currentTimeMillis();
		}

		if (legitScreen != null && client.currentScreen != legitScreen) {
			clearLegitScreen();
		}
		if (!canUseInventory(client)) {
			return;
		}

		PlayerInventory inventory = player.getInventory();
		long now = System.currentTimeMillis();
		updateSlotMemory(inventory);
		checkPendingSwap(client, now);
		tickLegitScreenClose(client);
		if (handSwapStage != 0) {
			advanceHandSwap(client, now);
			return;
		}

		boolean hasOffhandTotem = inventory.getStack(PlayerInventory.OFF_HAND_SLOT)
				.isOf(Items.TOTEM_OF_UNDYING);
		boolean previousOffhandHasTotem = offhandHasTotem;
		offhandHasTotem = hasOffhandTotem;
		if (hasOffhandTotem) {
			reequipPending = false;
			offhandSwapInFlight = false;
		} else if ((!offhandSwapInFlight || now - lastSwapSentMs >= 400L) && pendingTargetSlot() != 40) {
			offhandSwapInFlight = false;
			updateReequipState(client, now, previousOffhandHasTotem);
			if (tickCount >= reequipAtTick || isTakingFollowUpDamage(player)) {
				if (offhandViaHandSwap.value() && !isLegitModeActive(client)
						&& findHotbarTotemSlot(inventory) >= 0
						&& lastClickSentMs > 0L && now - lastClickSentMs < 150L) {
					return;
				}
				if (offhandViaHandSwap.value() && !isLegitModeActive(client)
						&& findHotbarTotemSlot(inventory) >= 0 && tryHandSwapToOffhand(client, now)) {
					recordReactionTicks();
					reequipPending = false;
					return;
				}
				int source = findTotemForOffhand(inventory);
				if (source >= 0 && tryScheduleSwap(client, source, PlayerInventory.OFF_HAND_SLOT, now)) {
					reequipPending = false;
					return;
				}
			}
		}

		if (now < nextActionTimeMs || !keepReserve.value()) {
			return;
		}

		int reserve = getReserveHotbarSlot();
		if (!inventory.getStack(reserve).isOf(Items.TOTEM_OF_UNDYING)) {
			int storage = findStorageTotemSlot(inventory);
			if (storage >= 0) {
				tryScheduleSwap(client, storage, reserve, now);
				return;
			}
		}

		for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
			if (slot != reserve && totemSlotMemory[slot] && inventory.getStack(slot).isEmpty()) {
				int storage = findStorageTotemSlot(inventory);
				if (storage >= 0) {
					tryScheduleSwap(client, storage, slot, now);
					return;
				}
			}
		}
	}

	private boolean canUseInventory(MinecraftClient client) {
		if (client.player.currentScreenHandler != client.player.playerScreenHandler
				|| !client.player.currentScreenHandler.getCursorStack().isEmpty()) {
			return false;
		}
		if (isLegitModeActive(client)) {
			return client.currentScreen == null || client.currentScreen == legitScreen
					|| client.currentScreen instanceof InventoryScreen;
		}
		return client.currentScreen == null;
	}

	private void updateReequipState(MinecraftClient client, long now, boolean previousOffhandHasTotem) {
		if (reequipPending) {
			return;
		}
		reequipPending = true;
		boolean rapidPop = panicReequip.value() && lastPopMs > 0L && now - lastPopMs < 600L;
		lastPopMs = now;
		popStartTick = tickCount;
		poppedWithoutMainHandTotem = previousOffhandHasTotem
				&& !client.player.getMainHandStack().isOf(Items.TOTEM_OF_UNDYING);
		reactionNotRecorded = poppedWithoutMainHandTotem;
		lastTotalHealth = client.player.getHealth() + client.player.getAbsorptionAmount();
		if (panicReequip.value() && rapidPop) {
			reequipAtTick = tickCount + reactionHistory.minimumExtraTicks();
		} else {
			reequipAtTick = tickCount + reactionDelayTicks();
		}
		if (isLegitModeActive(client) && findTotemForOffhand(client.player.getInventory()) >= 0) {
			openLegitInventoryScreen(client, rapidPop);
		}
	}

	private int reactionDelayTicks() {
		if (!humanize.value()) {
			return 1;
		}
		int minimum = AutoInventoryTotemDelay.minimumReactionTicks(minimumReaction.value());
		int maximum = AutoInventoryTotemDelay.maximumReactionTicks(maximumReaction.value(), minimum);
		return reactionHistory.pickVariedDelay(minimum, maximum);
	}

	private void recordReactionTicks() {
		if (reactionNotRecorded) {
			reactionNotRecorded = false;
			reactionHistory.recordDelay(tickCount - popStartTick);
		}
	}

	private boolean isTakingFollowUpDamage(ClientPlayerEntity player) {
		if (!panicReequip.value()) {
			return false;
		}
		float health = player.getHealth() + player.getAbsorptionAmount();
		if (health > lastTotalHealth) {
			lastTotalHealth = health;
			return false;
		}
		return AutoInventoryTotemDelay.hasHealthDropped(health, lastTotalHealth);
	}

	private boolean tryScheduleSwap(MinecraftClient client, int sourceInventorySlot, int targetSlot, long now) {
		if (pendingSwap != null || handSwapStage != 0 || isSwapBlocked(now) || now < nextActionTimeMs
				|| (targetSlot != PlayerInventory.OFF_HAND_SLOT && interactionBlockedByAction(client))
				|| !isLegitScreenReady(client)) {
			return false;
		}
		if (!clicksAllowedNow(client)) {
			return false;
		}

		PlayerInventory inventory = client.player.getInventory();
		if (sourceInventorySlot < 0 || sourceInventorySlot >= inventory.size()
				|| !inventory.getStack(sourceInventorySlot).isOf(Items.TOTEM_OF_UNDYING)
				|| inventory.getStack(targetSlot).isOf(Items.TOTEM_OF_UNDYING)) {
			return false;
		}

		int syncId = client.player.playerScreenHandler.syncId;
		int sourceHandlerSlot = toHandlerSlot(sourceInventorySlot);
		int actionButton = targetSlot == PlayerInventory.OFF_HAND_SLOT ? PlayerInventory.OFF_HAND_SLOT : targetSlot;
		ItemStack sourceBefore = inventory.getStack(sourceInventorySlot).copy();
		ItemStack targetBefore = inventory.getStack(targetSlot).copy();
		client.interactionManager.clickSlot(syncId, sourceHandlerSlot, actionButton, SlotActionType.SWAP,
				client.player);
		long sentAt = System.currentTimeMillis();
		pendingSwap = new PendingSwap(sentAt, tickCount, sourceInventorySlot, targetSlot,
				sourceBefore, targetBefore);
		nextActionTimeMs = sentAt + swapSpacingMs();
		if (targetSlot == PlayerInventory.OFF_HAND_SLOT) {
			offhandSwapInFlight = true;
			lastSwapSentMs = sentAt;
		}
		lastClickSentMs = sentAt;
		if (closeAfterSwap.value() && client.getNetworkHandler() != null
				&& !(client.currentScreen instanceof HandledScreen<?>)) {
			client.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(syncId));
		}
		return true;
	}

	private boolean clicksAllowedNow(MinecraftClient client) {
		boolean requireIdle = clicksOnlyWhenIdle.value() || moveBypass.value();
		if (!requireIdle) {
			idleTicks = 0;
			return true;
		}
		boolean keysIdle = !client.options.forwardKey.isPressed() && !client.options.backKey.isPressed()
				&& !client.options.leftKey.isPressed() && !client.options.rightKey.isPressed()
				&& !client.options.jumpKey.isPressed() && !client.options.sneakKey.isPressed()
				&& !client.options.sprintKey.isPressed();
		double horizontalSpeed = client.player.getVelocity().horizontalLength();
		if (keysIdle && horizontalSpeed < 0.04D) {
			idleTicks++;
		} else {
			idleTicks = 0;
		}
		return idleTicks >= 4;
	}

	private boolean interactionBlockedByAction(MinecraftClient client) {
		return lastInteractAge == client.player.age;
	}

	private void checkPendingSwap(MinecraftClient client, long now) {
		PendingSwap pending = pendingSwap;
		if (pending == null) {
			return;
		}
		PlayerInventory inventory = client.player.getInventory();
		boolean targetHasTotem = inventory.getStack(pending.targetInventorySlot())
				.isOf(Items.TOTEM_OF_UNDYING);
		boolean sourceChanged = !ItemStack.areEqual(pending.sourceBefore(),
				inventory.getStack(pending.sourceInventorySlot()));
		if (targetHasTotem && sourceChanged && tickCount > pending.sentTick()) {
			if (pending.targetInventorySlot() == PlayerInventory.OFF_HAND_SLOT) {
				offhandSwapInFlight = false;
			}
			pendingSwap = null;
			return;
		}
		if (now - pending.sentAt() > 500L) {
			if (pending.targetInventorySlot() == PlayerInventory.OFF_HAND_SLOT) {
				offhandSwapInFlight = false;
				nextActionTimeMs = Math.max(nextActionTimeMs, now + 150L);
			}
			pendingSwap = null;
		}
	}

	private boolean isSwapBlocked(long now) {
		return lastRespawnMs > 0L && now - lastRespawnMs < 1500L;
	}

	private boolean isLegitModeActive(MinecraftClient client) {
		return legitMode.value() && client.player != null && !client.player.isInCreativeMode();
	}

	private boolean isLegitScreenReady(MinecraftClient client) {
		if (!isLegitModeActive(client)) {
			return true;
		}
		if (legitScreen == null) {
			if (client.currentScreen instanceof InventoryScreen) {
				return true;
			}
			openLegitInventoryScreen(client, false);
			return false;
		}
		return client.currentScreen == legitScreen && tickCount >= legitScreenReadyTick;
	}

	private void openLegitInventoryScreen(MinecraftClient client, boolean rapidPop) {
		if (legitScreen != null || client.currentScreen != null
				|| tickCount < screenCooldownUntilTick || isSwapBlocked(System.currentTimeMillis())) {
			return;
		}
		legitScreen = new TotemInventoryScreen(client.player);
		client.setScreen(legitScreen);
		if (client.currentScreen != legitScreen) {
			legitScreen = null;
			return;
		}
		legitScreenOpenedTick = tickCount;
		legitScreenReadyTick = tickCount + (rapidPop ? 1 : 2) + random.nextInt(2);
		legitScreenCloseTick = -1;
	}

	private void tickLegitScreenClose(MinecraftClient client) {
		if (legitScreen == null) {
			return;
		}
		if (pendingSwap == null && !needsTotemMove(client.player.getInventory())) {
			if (legitScreenCloseTick < 0) {
				legitScreenCloseTick = tickCount + 1 + random.nextInt(3);
			} else if (tickCount >= legitScreenCloseTick) {
				closeLegitScreen(client);
			}
		} else {
			legitScreenCloseTick = -1;
		}
		if (legitScreen != null && tickCount - legitScreenOpenedTick > 40) {
			screenCooldownUntilTick = tickCount + 10;
			closeLegitScreen(client);
		}
	}

	private void closeLegitScreen(MinecraftClient client) {
		TotemInventoryScreen screen = legitScreen;
		clearLegitScreen();
		if (screen != null && client.player != null && client.currentScreen == screen
				&& client.player.currentScreenHandler.getCursorStack().isEmpty()) {
			client.player.closeHandledScreen();
		}
	}

	private void clearLegitScreen() {
		legitScreen = null;
		legitScreenCloseTick = -1;
	}

	private boolean needsTotemMove(PlayerInventory inventory) {
		if (!inventory.getStack(PlayerInventory.OFF_HAND_SLOT).isOf(Items.TOTEM_OF_UNDYING)
				&& findTotemForOffhand(inventory) != -1) {
			return true;
		}
		if (!keepReserve.value() || findStorageTotemSlot(inventory) == -1) {
			return false;
		}
		int reserve = getReserveHotbarSlot();
		if (!inventory.getStack(reserve).isOf(Items.TOTEM_OF_UNDYING)) {
			return true;
		}
		for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
			if (totemSlotMemory[slot] && inventory.getStack(slot).isEmpty()) {
				return true;
			}
		}
		return false;
	}

	private boolean tryHandSwapToOffhand(MinecraftClient client, long now) {
		if (client.currentScreen != null || client.getNetworkHandler() == null
				|| interactionBlockedByAction(client) || isSwapBlocked(now)) {
			return false;
		}
		int slot = findHotbarTotemSlot(client.player.getInventory());
		if (slot < 0) {
			return false;
		}
		originalSelectedSlot = client.player.getInventory().getSelectedSlot();
		handSwapTotemSlot = slot;
		handSwapStage = 1;
		handSwapSentMs = now;
		handSwapActive = true;
		setSelectedSlot(client, slot);
		client.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
				PlayerActionC2SPacket.Action.SWAP_ITEM_WITH_OFFHAND, BlockPos.ORIGIN, Direction.DOWN));
		lastInteractAge = client.player.age;
		return true;
	}

	private void advanceHandSwap(MinecraftClient client, long now) {
		if (handSwapStage == 1) {
			if (originalSelectedSlot >= 0 && originalSelectedSlot != handSwapTotemSlot) {
				setSelectedSlot(client, originalSelectedSlot);
			}
			handSwapActive = false;
			handSwapStage = 2;
		}
		if (client.player.getInventory().getStack(PlayerInventory.OFF_HAND_SLOT)
				.isOf(Items.TOTEM_OF_UNDYING)) {
			finishHandSwap(now, true, client);
		} else if (now - handSwapSentMs > 600L) {
			finishHandSwap(now, false, client);
		}
	}

	private void finishHandSwap(long now, boolean succeeded, MinecraftClient client) {
		restoreSelectedSlot(client);
		if (succeeded) {
			nextActionTimeMs = now + swapSpacingMs();
		} else {
			int source = findTotemForOffhand(client.player.getInventory());
			if (source >= 0 && !client.player.getInventory().getStack(PlayerInventory.OFF_HAND_SLOT)
					.isOf(Items.TOTEM_OF_UNDYING)) {
				tryScheduleSwap(client, source, PlayerInventory.OFF_HAND_SLOT, now);
			}
		}
	}

	private void setSelectedSlot(MinecraftClient client, int slot) {
		if (slot < 0 || slot >= PlayerInventory.HOTBAR_SIZE
				|| client.player.getInventory().getSelectedSlot() == slot) {
			return;
		}
		client.player.getInventory().setSelectedSlot(slot);
		if (client.getNetworkHandler() != null) {
			client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(slot));
		}
	}

	private void restoreSelectedSlot(MinecraftClient client) {
		if (handSwapStage == 1 && originalSelectedSlot >= 0
				&& originalSelectedSlot != handSwapTotemSlot && client.player != null) {
			setSelectedSlot(client, originalSelectedSlot);
		}
		handSwapStage = 0;
		handSwapActive = false;
		originalSelectedSlot = -1;
		handSwapTotemSlot = -1;
	}

	private void updateSlotMemory(PlayerInventory inventory) {
		for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
			ItemStack stack = inventory.getStack(slot);
			if (stack.isOf(Items.TOTEM_OF_UNDYING)) {
				totemSlotMemory[slot] = true;
			} else if (!stack.isEmpty()) {
				totemSlotMemory[slot] = false;
			}
		}
	}

	private int findTotemForOffhand(PlayerInventory inventory) {
		int storage = findStorageTotemSlot(inventory);
		if (storage >= 0) {
			return storage;
		}
		int reserve = getReserveHotbarSlot();
		for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
			if (slot != reserve && !isPendingSlot(slot)
					&& inventory.getStack(slot).isOf(Items.TOTEM_OF_UNDYING)) {
				return slot;
			}
		}
		return !isPendingSlot(reserve) && inventory.getStack(reserve).isOf(Items.TOTEM_OF_UNDYING)
				? reserve : -1;
	}

	private int findHotbarTotemSlot(PlayerInventory inventory) {
		int reserve = getReserveHotbarSlot();
		if (!isPendingSlot(reserve) && inventory.getStack(reserve).isOf(Items.TOTEM_OF_UNDYING)) {
			return reserve;
		}
		for (int slot = 0; slot < PlayerInventory.HOTBAR_SIZE; slot++) {
			if (!isPendingSlot(slot) && inventory.getStack(slot).isOf(Items.TOTEM_OF_UNDYING)) {
				return slot;
			}
		}
		return -1;
	}

	private int findStorageTotemSlot(PlayerInventory inventory) {
		for (int slot = 9; slot < 36; slot++) {
			if (!isPendingSlot(slot) && inventory.getStack(slot).isOf(Items.TOTEM_OF_UNDYING)) {
				return slot;
			}
		}
		return -1;
	}

	private boolean isPendingSlot(int inventorySlot) {
		return pendingSwap != null && (pendingSwap.sourceInventorySlot() == inventorySlot
				|| pendingSwap.targetInventorySlot() == inventorySlot);
	}

	private int pendingTargetSlot() {
		return pendingSwap == null ? -1 : pendingSwap.targetInventorySlot();
	}

	private int getReserveHotbarSlot() {
		return Math.max(0, Math.min(PlayerInventory.HOTBAR_SIZE - 1, reserveSlot.value() - 1));
	}

	private long swapSpacingMs() {
		return Math.max(0, Math.min(1000, swapSpacing.value()));
	}

	private void handleDeath(MinecraftClient client) {
		pendingSwap = null;
		closeLegitScreen(client);
		restoreSelectedSlot(client);
		reequipPending = false;
		offhandSwapInFlight = false;
		reactionNotRecorded = false;
		offhandHasTotem = false;
		respawnPending = true;
	}

	private void clearTransientState(MinecraftClient client) {
		restoreSelectedSlot(client);
		closeLegitScreen(client);
		pendingSwap = null;
		reequipPending = false;
		offhandSwapInFlight = false;
	}

	private void resetState() {
		reequipPending = false;
		offhandHasTotem = false;
		respawnPending = false;
		poppedWithoutMainHandTotem = false;
		reactionNotRecorded = false;
		offhandSwapInFlight = false;
		handSwapActive = false;
		handSwapStage = 0;
		handSwapTotemSlot = -1;
		originalSelectedSlot = -1;
		idleTicks = 0;
		legitScreenCloseTick = -1;
		nextActionTimeMs = 0L;
		lastPopMs = 0L;
		lastSwapSentMs = 0L;
		handSwapSentMs = 0L;
		lastClickSentMs = -1L;
		lastTotalHealth = 0.0F;
		pendingSwap = null;
		reactionHistory.reset();
		java.util.Arrays.fill(totemSlotMemory, false);
	}

	static int toHandlerSlot(int inventorySlot) {
		return AutoInventoryTotemDelay.toHandlerSlot(inventorySlot);
	}

	static boolean hasHealthDropped(float currentHealth, float previousHealth) {
		return AutoInventoryTotemDelay.hasHealthDropped(currentHealth, previousHealth);
	}

	private static final class PendingSwap {
		private final long sentAt;
		private final int sentTick;
		private final int sourceInventorySlot;
		private final int targetInventorySlot;
		private final ItemStack sourceBefore;
		@SuppressWarnings("unused")
		private final ItemStack targetBefore;

		private PendingSwap(long sentAt, int sentTick, int sourceInventorySlot, int targetInventorySlot,
				ItemStack sourceBefore, ItemStack targetBefore) {
			this.sentAt = sentAt;
			this.sentTick = sentTick;
			this.sourceInventorySlot = sourceInventorySlot;
			this.targetInventorySlot = targetInventorySlot;
			this.sourceBefore = sourceBefore;
			this.targetBefore = targetBefore;
		}

		long sentAt() {
			return sentAt;
		}

		int sentTick() {
			return sentTick;
		}

		int sourceInventorySlot() {
			return sourceInventorySlot;
		}

		int targetInventorySlot() {
			return targetInventorySlot;
		}

		ItemStack sourceBefore() {
			return sourceBefore;
		}
	}
}
