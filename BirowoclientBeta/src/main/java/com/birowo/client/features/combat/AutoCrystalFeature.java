package com.birowo.client.features.combat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.platform.combat.DeathLootDetector;
import com.birowo.client.platform.combat.ExplosionDamageCalculator;

/**
 * CorzClient CrystalAura's manual and automatic crystal placement modes.
 */
public final class AutoCrystalFeature extends Feature {
	private enum Mode {
		MANUAL,
		AUTO
	}

	private final ConfigValue<Mode> mode = setting(ConfigValues.ofEnum("mode", Mode.MANUAL));
	private final ConfigValue<Double> range = setting(ConfigValues.ofDouble("range", 4.5D, 3.0D, 6.0D, 0.1D));
	private final ConfigValue<Double> aimSpeed = setting(ConfigValues.ofDouble("aim_speed", 4.5D, 1.0D, 10.0D, 0.5D));
	private final ConfigValue<Integer> minEfficiency = setting(ConfigValues.ofInt("min_efficiency", 50, 0, 100, 5));
	private final ConfigValue<Boolean> antiSuicide = setting(ConfigValues.ofBoolean("anti_suicide", true));
	private final ConfigValue<Integer> maxSelfDamage = setting(ConfigValues.ofInt("max_self_damage", 16, 0, 20));
	private final ConfigValue<Boolean> autoObsidian = setting(ConfigValues.ofBoolean("auto_obsidian", false));
	private final ConfigValue<Boolean> stopOnLoot = setting(ConfigValues.ofBoolean("stop_on_loot", false));
	private final ConfigValue<Boolean> showTarget = setting(ConfigValues.ofBoolean("show_target", true));
	private final ConfigValue<Boolean> centerScreen = setting(ConfigValues.ofBoolean("center_screen", true));

	private long nextActionAt;
	private int previousSlot = -1;

	public AutoCrystalFeature() {
		super("autocrystal", "AutoCrystal", "Places and breaks end crystals manually or against nearby targets.",
				FeatureCategory.COMBAT);
		mode.format(value -> value == Mode.MANUAL ? "Manual" : "Auto");
		range.format(value -> String.format("%.1f blocks", value));
		aimSpeed.format(value -> String.format("%.1f", value));
		minEfficiency.format(value -> value + "%");
		maxSelfDamage.format(value -> value + " HP");
	}

	@Override
	protected void onEnable() {
		nextActionAt = 0L;
		previousSlot = -1;
	}

	@Override
	protected void onDisable() {
		restoreSlot();
		nextActionAt = 0L;
	}

	@Override
	public void onTick() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.world == null || client.interactionManager == null
				|| client.currentScreen != null || !client.isWindowFocused() || client.player.isUsingItem()) {
			return;
		}

		if (mode.value() == Mode.MANUAL) {
			runManual(client);
		} else {
			runAuto(client);
		}
	}

	private void runManual(MinecraftClient client) {
		if (!client.options.useKey.isPressed() || System.currentTimeMillis() < nextActionAt
				|| stopOnLoot.value() && isLootNearby(client)) {
			return;
		}

		HitResult target = client.crosshairTarget;
		if (target instanceof EntityHitResult entityHit && entityHit.getEntity() instanceof EndCrystalEntity crystal) {
			if (safeToBreak(client, crystal, null)) {
				breakCrystal(client, crystal);
			}
			return;
		}
		if (!(target instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
			return;
		}

		BlockPos pos = hit.getBlockPos();
		if (isCrystalBase(client, pos)) {
			if (client.player.getMainHandStack().isOf(Items.END_CRYSTAL) && canPlaceAt(client, pos)) {
				placeCrystal(client, hit);
			}
		} else if (autoObsidian.value() && client.player.getMainHandStack().isOf(Items.OBSIDIAN)) {
			BlockPos placePos = pos.offset(hit.getSide());
			if (isReplaceable(client, placePos) && !hasEntity(client, placePos)) {
				interact(client, hit);
			}
		}
	}

	private void runAuto(MinecraftClient client) {
		long now = System.currentTimeMillis();
		if (now < nextActionAt || stopOnLoot.value() && isLootNearby(client)) {
			return;
		}

		PlayerEntity target = nearestTarget(client);
		if (target == null) {
			restoreSlot();
			return;
		}

		List<Candidate> candidates = findCrystalCandidates(client, target);
		double highestDamage = candidates.stream().mapToDouble(Candidate::targetDamage).max().orElse(0.0D);
		double minimumDamage = highestDamage * minEfficiency.value() / 100.0D;
		Candidate best = candidates.stream()
				.filter(candidate -> candidate.targetDamage() >= minimumDamage)
				.max(Comparator.comparingDouble(candidate -> candidate.targetDamage()
						- candidate.selfDamage() * 0.35D))
				.orElse(null);

		if (best != null && best.crystal() != null) {
			aimAt(client, best.crystal().getBoundingBox().getCenter());
			if (aimReady(client, best.crystal().getBoundingBox().getCenter())) {
				breakCrystal(client, best.crystal());
			}
			return;
		}
		if (best != null && best.basePos() != null && hasHotbarItem(client, Items.END_CRYSTAL)) {
			BlockHitResult hit = new BlockHitResult(new Vec3d(best.basePos().getX() + 0.5D,
					best.basePos().getY() + 1.0D, best.basePos().getZ() + 0.5D), Direction.UP, best.basePos(), false);
			aimAt(client, hit.getPos());
			if (aimReady(client, hit.getPos())) {
				int slot = findHotbarItem(client, Items.END_CRYSTAL);
				if (selectSlot(client, slot)) {
					placeCrystal(client, hit);
				}
			}
			return;
		}
		if (autoObsidian.value() && hasHotbarItem(client, Items.OBSIDIAN)) {
			ObsidianPlacement placement = findObsidianPlacement(client, target);
			if (placement != null) {
				aimAt(client, placement.hit().getPos());
				if (aimReady(client, placement.hit().getPos())) {
					int slot = findHotbarItem(client, Items.OBSIDIAN);
					if (selectSlot(client, slot)) {
						interact(client, placement.hit());
					}
				}
				return;
			}
		}
		restoreSlot();
	}

	private List<Candidate> findCrystalCandidates(MinecraftClient client, PlayerEntity target) {
		List<Candidate> candidates = new ArrayList<>();
		BlockPos targetPos = target.getBlockPos();
		for (int x = -4; x <= 4; x++) {
			for (int y = -1; y <= 1; y++) {
				for (int z = -4; z <= 4; z++) {
					BlockPos base = targetPos.add(x, y, z);
					Vec3d explosionPos = base.up().toCenterPos();
					if (client.player.squaredDistanceTo(explosionPos) > 6.0D * 6.0D
							|| target.squaredDistanceTo(explosionPos) > 12.0D * 12.0D) {
						continue;
					}
					EndCrystalEntity crystal = findCrystal(client, base);
					if (crystal != null) {
						Vec3d crystalPos = crystal.getPos();
						double targetDamage = ExplosionDamageCalculator.crystalDamage(target, crystalPos, base);
						double selfDamage = ExplosionDamageCalculator.crystalDamage(client.player, crystalPos, base);
						if (targetDamage > 0.0D && safeDamage(client, selfDamage)) {
							candidates.add(new Candidate(null, crystal, targetDamage, selfDamage));
						}
						continue;
					}
					if (!isCrystalBase(client, base) || !canPlaceAt(client, base)) {
						continue;
					}
					double targetDamage = ExplosionDamageCalculator.crystalDamage(target, explosionPos, base);
					double selfDamage = ExplosionDamageCalculator.crystalDamage(client.player, explosionPos, base);
					if (targetDamage > 0.0D && safeDamage(client, selfDamage)) {
						candidates.add(new Candidate(base.toImmutable(), null, targetDamage, selfDamage));
					}
				}
			}
		}
		return candidates;
	}

	private ObsidianPlacement findObsidianPlacement(MinecraftClient client, PlayerEntity target) {
		BlockPos targetPos = target.getBlockPos();
		ObsidianPlacement best = null;
		double bestDamage = 0.0D;
		for (int x = -3; x <= 3; x++) {
			for (int y = -1; y <= 1; y++) {
				for (int z = -3; z <= 3; z++) {
					BlockPos placePos = targetPos.add(x, y, z);
					if (client.player.squaredDistanceTo(placePos.toCenterPos()) > 5.0D * 5.0D
							|| !isReplaceable(client, placePos) || !isReplaceable(client, placePos.up())
							|| !isReplaceable(client, placePos.up(2)) || hasEntity(client, placePos)
							|| hasEntity(client, placePos.up())) {
						continue;
					}
					double selfDamage = ExplosionDamageCalculator.crystalDamage(client.player,
							placePos.up().toCenterPos(), placePos);
					double targetDamage = ExplosionDamageCalculator.crystalDamage(target,
							placePos.up().toCenterPos(), placePos);
					if (targetDamage <= bestDamage || !safeDamage(client, selfDamage)) {
						continue;
					}
					for (Direction side : Direction.values()) {
						BlockPos support = placePos.offset(side.getOpposite());
						if (client.world.getBlockState(support).isSolidBlock(client.world, support)) {
							BlockHitResult hit = new BlockHitResult(support.toCenterPos().add(
									side.getOffsetX() * 0.5D, side.getOffsetY() * 0.5D, side.getOffsetZ() * 0.5D),
									side, support, false);
							best = new ObsidianPlacement(placePos.toImmutable(), hit);
							bestDamage = targetDamage;
							break;
						}
					}
				}
			}
		}
		return best;
	}

	private boolean canPlaceAt(MinecraftClient client, BlockPos base) {
		if (!isReplaceable(client, base.up()) || !isReplaceable(client, base.up(2))
				|| hasEntity(client, base.up()) || hasEntity(client, base.up(2))) {
			return false;
		}
		double selfDamage = ExplosionDamageCalculator.crystalDamage(client.player, base.up().toCenterPos(), base);
		return safeDamage(client, selfDamage);
	}

	private boolean safeToBreak(MinecraftClient client, EndCrystalEntity crystal, BlockPos base) {
		BlockPos crystalBase = base == null ? BlockPos.ofFloored(crystal.getX(), crystal.getY() - 1.0D,
				crystal.getZ()) : base;
		double selfDamage = ExplosionDamageCalculator.crystalDamage(client.player, crystal.getPos(), crystalBase);
		return safeDamage(client, selfDamage);
	}

	private boolean safeDamage(MinecraftClient client, double damage) {
		return damage <= maxSelfDamage.value()
				&& (!antiSuicide.value() || damage < client.player.getHealth() + client.player.getAbsorptionAmount());
	}

	private PlayerEntity nearestTarget(MinecraftClient client) {
		return client.world.getPlayers().stream()
				.filter(player -> player != client.player && player.isAlive()
						&& client.player.distanceTo(player) <= range.value())
				.min(Comparator.comparingDouble(client.player::squaredDistanceTo))
				.orElse(null);
	}

	private EndCrystalEntity findCrystal(MinecraftClient client, BlockPos base) {
		return client.world.getEntitiesByClass(EndCrystalEntity.class, new Box(base.up()).expand(0.25D),
				Entity::isAlive).stream().findFirst().orElse(null);
	}

	private boolean isCrystalBase(MinecraftClient client, BlockPos pos) {
		return client.world.getBlockState(pos).isOf(Blocks.OBSIDIAN)
				|| client.world.getBlockState(pos).isOf(Blocks.BEDROCK);
	}

	private boolean isReplaceable(MinecraftClient client, BlockPos pos) {
		return client.world.getBlockState(pos).isReplaceable();
	}

	private boolean hasEntity(MinecraftClient client, BlockPos pos) {
		return client.world.getOtherEntities(null, new Box(pos)).stream().anyMatch(Entity::isAlive);
	}

	private boolean isLootNearby(MinecraftClient client) {
		return DeathLootDetector.isLootNearby(client.player.getBlockPos());
	}

	private boolean hasHotbarItem(MinecraftClient client, Item item) {
		return findHotbarItem(client, item) >= 0;
	}

	private int findHotbarItem(MinecraftClient client, Item item) {
		for (int slot = 0; slot < 9; slot++) {
			if (client.player.getInventory().getStack(slot).isOf(item)) {
				return slot;
			}
		}
		return -1;
	}

	private boolean selectSlot(MinecraftClient client, int slot) {
		if (slot < 0) {
			return false;
		}
		if (client.player.getInventory().getSelectedSlot() != slot && previousSlot < 0) {
			previousSlot = client.player.getInventory().getSelectedSlot();
		}
		client.player.getInventory().setSelectedSlot(slot);
		return client.player.getInventory().getSelectedSlot() == slot;
	}

	private void restoreSlot() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (previousSlot >= 0 && client.player != null) {
			client.player.getInventory().setSelectedSlot(previousSlot);
		}
		previousSlot = -1;
	}

	private void aimAt(MinecraftClient client, Vec3d point) {
		Vec3d delta = point.subtract(client.player.getEyePos());
		double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
		float yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
		float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, horizontal));
		float factor = MathHelper.clamp((float) (aimSpeed.value() / 10.0D), 0.1F, 1.0F);
		client.player.setYaw(client.player.getYaw()
				+ MathHelper.wrapDegrees(yaw - client.player.getYaw()) * factor);
		client.player.setPitch(client.player.getPitch()
				+ MathHelper.clamp(pitch - client.player.getPitch(), -90.0F, 90.0F) * factor);
	}

	private boolean aimReady(MinecraftClient client, Vec3d point) {
		Vec3d delta = point.subtract(client.player.getEyePos());
		double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
		float yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
		float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, horizontal));
		return Math.abs(MathHelper.wrapDegrees(yaw - client.player.getYaw())) <= 4.0F
				&& Math.abs(pitch - client.player.getPitch()) <= 4.0F;
	}

	private void breakCrystal(MinecraftClient client, EndCrystalEntity crystal) {
		client.interactionManager.attackEntity(client.player, crystal);
		client.player.swingHand(Hand.MAIN_HAND);
		scheduleNextAction();
	}

	private void placeCrystal(MinecraftClient client, BlockHitResult hit) {
		if (client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit).isAccepted()) {
			scheduleNextAction();
		}
	}

	private void interact(MinecraftClient client, BlockHitResult hit) {
		if (client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit).isAccepted()) {
			scheduleNextAction();
		}
	}

	private void scheduleNextAction() {
		nextActionAt = System.currentTimeMillis()
				+ ThreadLocalRandom.current().nextLong(50L, 151L);
	}

	private record Candidate(BlockPos basePos, EndCrystalEntity crystal, double targetDamage, double selfDamage) {
	}

	private record ObsidianPlacement(BlockPos placePos, BlockHitResult hit) {
	}
}
