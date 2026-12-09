package com.birowo.client.features.combat;

import java.util.ArrayDeque;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.entity.mob.MagmaCubeEntity;
import net.minecraft.entity.mob.SlimeEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.platform.combat.DeathLootDetector;
import com.birowo.client.platform.combat.ExplosionDamageCalculator;
import com.birowo.client.platform.render.ShapeRenderer;
import com.birowo.client.platform.render.WorldLayers;
import com.birowo.client.platform.render.WorldRenderable;
import com.birowo.client.platform.rotation.ServerRotation;

/**
 * Places crystals on the block under the crosshair and breaks the crystal being targeted.
 */
public final class AutoCrystalFeature extends Feature implements WorldRenderable {
	private record QueuedAttack(Entity entity, float yaw, float pitch) {
	}

	private static final int MAX_QUEUED_ATTACKS = 4;
	private static volatile boolean active;
	private static AutoCrystalFeature instance;

	private final ConfigValue<Boolean> inAir = setting(ConfigValues.ofBoolean("in_air", false));
	private final ConfigValue<Boolean> damageTick = setting(ConfigValues.ofBoolean("damage_tick", false));
	private final ConfigValue<Boolean> pauseOnKill = setting(ConfigValues.ofBoolean("pause_on_kill", false));
	private final ConfigValue<Integer> delayMin = setting(ConfigValues.ofInt("delay_min", 30, 0, 200));
	private final ConfigValue<Integer> delayMax = setting(ConfigValues.ofInt("delay_max", 130, 0, 200));
	private final ConfigValue<Boolean> autoSwitch = setting(ConfigValues.ofBoolean("switch", false));
	private final ConfigValue<Boolean> headBob = setting(ConfigValues.ofBoolean("head_bob", false));
	private final ConfigValue<Boolean> render = setting(ConfigValues.ofBoolean("render", true));
	private final ConfigValue<Integer> color = setting(ConfigValues.ofColor("color", 0xFF8376FC));
	private final ConfigValue<Boolean> alwaysBreakLast = setting(ConfigValues.ofBoolean("always_break_last", true));
	private BooleanSupplier rightMouseToggleCheck = () -> false;

	private final ArrayDeque<QueuedAttack> queuedAttacks = new ArrayDeque<>();
	private long delayStartedAt = System.currentTimeMillis();
	private int rolledDelay;
	private BlockPos lastPlacePos;
	private float lastCrystalDamage;
	private boolean wasSprinting;
	private boolean pendingDisable;
	private int pendingDisableTicks;
	private boolean rotationSaved;
	private boolean previousRotationActive;
	private float previousRotationYaw;
	private float previousRotationPitch;
	private BlockPos targetPos;
	private Box renderBox;
	private float renderAlpha;
	private long lastFrameTime;

	public AutoCrystalFeature() {
		super("autocrystal", "AutoCrystal", "Places and breaks crystals using the crosshair.",
				FeatureCategory.COMBAT);
		instance = this;
		delayMin.format(value -> value + " ms");
		delayMax.format(value -> value + " ms");
	}

	public static boolean active() {
		return active;
	}

	public void setRightMouseToggleCheck(BooleanSupplier check) {
		rightMouseToggleCheck = check;
	}

	public static boolean onDoItemUse() {
		AutoCrystalFeature feature = instance;
		MinecraftClient client = MinecraftClient.getInstance();
		return feature != null && feature.enabled() && client.player != null
				&& feature.rightMouseToggleCheck.getAsBoolean()
				&& client.player.getMainHandStack().isOf(Items.END_CRYSTAL);
	}

	@Override
	protected boolean canDisable() {
		if (!enabled() || !alwaysBreakLast.value() || pendingDisable || getCrosshairCrystal() == null) {
			return true;
		}
		pendingDisable = true;
		pendingDisableTicks = 0;
		return false;
	}

	@Override
	protected void onEnable() {
		active = true;
		pendingDisable = false;
		pendingDisableTicks = 0;
		resetRenderer();
	}

	@Override
	protected void onDisable() {
		active = false;
		pendingDisable = false;
		queuedAttacks.clear();
		wasSprinting = false;
		lastPlacePos = null;
		restoreMovementRotation();
		resetRenderer();
	}

	@Override
	public void onTick() {
		if (queuedAttacks.isEmpty() || MinecraftClient.getInstance().player == null) {
			return;
		}

		QueuedAttack attack = queuedAttacks.poll();
		if (attack == null || !attack.entity().isAlive()) {
			return;
		}

		MinecraftClient client = MinecraftClient.getInstance();
		Vec3d eyePos = client.player.getEyePos();
		Vec3d rayEnd = eyePos.add(Vec3d.fromPolar(attack.pitch(), attack.yaw()).multiply(3.0D));
		Optional<Vec3d> hitPoint = attack.entity().getBoundingBox().expand(0.1D).raycast(eyePos, rayEnd);
		if (hitPoint.isPresent() && eyePos.distanceTo(hitPoint.get()) <= 2.9D) {
			attackEntity(client, attack.entity());
		}
	}

	/**
	 * Runs the source module's PRE movement-packet callback.
	 */
	public static void onMovementPackets() {
		AutoCrystalFeature feature = instance;
		if (feature == null || !feature.enabled()) {
			return;
		}
		feature.handleMovementPackets(MinecraftClient.getInstance());
	}

	/**
	 * Runs the source module's POST movement-packet callback.
	 */
	public static void onMovementPacketsReturn() {
		AutoCrystalFeature feature = instance;
		if (feature == null || !feature.enabled()) {
			return;
		}
		MinecraftClient client = MinecraftClient.getInstance();
		feature.wasSprinting = client.player != null && client.player.isSprinting();
		feature.restoreMovementRotation();
	}

	private void handleMovementPackets(MinecraftClient client) {
		if (client.player == null || client.world == null || client.interactionManager == null) {
			return;
		}

		if (pendingDisable) {
			breakLastCrystal(client);
			return;
		}

		if (client.currentScreen != null || !client.isWindowFocused() || client.player.isUsingItem()
				|| !client.player.isOnGround() && !inAir.value()) {
			restoreMovementRotation();
			return;
		}

		long now = System.currentTimeMillis();
		int initialDelay = Math.min(delayMin.value(), delayMax.value());
		if (now - delayStartedAt <= initialDelay || AutoHitCrystalFeature.active()
				|| client.crosshairTarget == null) {
			return;
		}

		if (!client.player.getMainHandStack().isOf(Items.END_CRYSTAL)) {
			if (autoSwitch.value()) {
				switchToCrystal(client);
				delayStartedAt = now;
			}
			return;
		}
		int delay = rolledDelay == 0 ? initialDelay : rolledDelay;
		if (now - delayStartedAt <= delay) {
			return;
		}

		resetDelay();
		PlayerEntity enemy = closestEnemy(client);
		if (!passesDamageTick(client, enemy)) {
			return;
		}

		if (client.crosshairTarget instanceof EntityHitResult entityHit) {
			Entity entity = entityHit.getEntity();
			if (isCrystalLike(entity)) {
				if (pauseOnKill.value() && DeathLootDetector.isLootNearby(entity.getBlockPos())) {
					return;
				}

				attackCrystal(client, entity, client.player.getYaw(), client.player.getPitch());
				if (enemy != null) {
					lastCrystalDamage = (float) ExplosionDamageCalculator.crystalDamage(
							enemy, entity.getEntityPos(), null);
				}
				lastPlacePos = null;
				setTargetPos(entity.getBlockPos().down());
			}
		} else if (headBob.value() && client.crosshairTarget instanceof BlockHitResult blockHit
				&& attackCrystalAboveBlock(client, blockHit)) {
			return;
		}

		if (!(client.crosshairTarget instanceof BlockHitResult blockHit)) {
			return;
		}
		BlockPos pos = blockHit.getBlockPos();
		if (!isCrystalBase(client, pos)) {
			return;
		}
		if (hasEntityAbove(client, pos) || !canPlaceCrystal(client, pos)) {
			return;
		}

		if (client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, blockHit).isAccepted()) {
			client.player.swingHand(Hand.MAIN_HAND);
		}
		lastPlacePos = pos;
		setTargetPos(pos);
	}

	private void breakLastCrystal(MinecraftClient client) {
		Entity crystal = getCrosshairCrystal();
		if (crystal == null || ++pendingDisableTicks > 20) {
			pendingDisable = false;
			setEnabled(false);
			return;
		}
		if (client.currentScreen == null && client.isWindowFocused() && !client.player.isUsingItem()) {
			attackCrystal(client, crystal, client.player.getYaw(), client.player.getPitch());
			lastPlacePos = null;
			setTargetPos(crystal.getBlockPos().down());
		}
	}

	private void attackCrystal(MinecraftClient client, Entity crystal, float yaw, float pitch) {
		if (wasSprinting) {
			if (queuedAttacks.size() < MAX_QUEUED_ATTACKS
					&& queuedAttacks.stream().noneMatch(attack -> attack.entity() == crystal)) {
				queuedAttacks.add(new QueuedAttack(crystal, yaw, pitch));
			}
			return;
		}
		attackEntity(client, crystal);
	}

	private boolean passesDamageTick(MinecraftClient client, PlayerEntity target) {
		if (!damageTick.value() || target == null) {
			return true;
		}
		if (target.hurtTime == 0) {
			lastCrystalDamage = 0.0F;
		}

		Vec3d crystalPos = Vec3d.ZERO;
		if (client.crosshairTarget instanceof BlockHitResult) {
			crystalPos = client.crosshairTarget.getPos().add(0.0D, 1.0D, 0.0D);
		} else if (client.crosshairTarget instanceof EntityHitResult entityHit) {
			crystalPos = entityHit.getEntity().getEntityPos();
		}
		return damageTickSatisfied(
				ExplosionDamageCalculator.crystalDamage(target, crystalPos, null), lastCrystalDamage);
	}

	static boolean damageTickSatisfied(double damage, double previousDamage) {
		return damage >= previousDamage;
	}

	private boolean attackCrystalAboveBlock(MinecraftClient client, BlockHitResult hit) {
		BlockPos basePos = lastPlacePos;
		if (basePos == null) {
			basePos = hit.getBlockPos();
		}

		for (Entity entity : client.world.getEntities()) {
			if (!(entity instanceof EndCrystalEntity crystal)) {
				continue;
			}
			Vec3d crystalPos = crystal.getEntityPos();
			if (crystalPos.distanceTo(basePos.up().toCenterPos()) >= 1.0D) {
				continue;
			}

			Box box = crystal.getBoundingBox();
			Vec3d eyePos = client.player.getEyePos();
			double dx = Math.max(box.minX - eyePos.x, Math.max(0.0D, eyePos.x - box.maxX));
			double dy = Math.max(box.minY - eyePos.y, Math.max(0.0D, eyePos.y - box.maxY));
			double dz = Math.max(box.minZ - eyePos.z, Math.max(0.0D, eyePos.z - box.maxZ));
			if (Math.sqrt(dx * dx + dy * dy + dz * dz) > 2.7D
					|| pauseOnKill.value() && DeathLootDetector.isLootNearby(crystal.getBlockPos())) {
				continue;
			}

			Vec3d closestPoint = closestPoint(box, eyePos);
			Vec3d aimPoint = closestPoint.add(box.getCenter().subtract(closestPoint).multiply(0.3D));
			float pitch = pitchTo(eyePos, aimPoint);
			float yaw = client.player.getYaw();
			Vec3d look = Vec3d.fromPolar(pitch, yaw);
			Optional<Vec3d> hitPoint = box.expand(0.1D).raycast(eyePos, eyePos.add(look.multiply(3.0D)));
			if (hitPoint.isEmpty() || eyePos.distanceTo(hitPoint.get()) > 2.9D) {
				continue;
			}

			saveMovementRotation();
			ServerRotation.set(yaw, pitch);
			attackCrystal(client, crystal, yaw, pitch);
			PlayerEntity enemy = closestEnemy(client);
			if (enemy != null) {
				lastCrystalDamage = (float) ExplosionDamageCalculator.crystalDamage(enemy, crystalPos, null);
			}
			lastPlacePos = null;
			setTargetPos(crystal.getBlockPos().down());
			return true;
		}
		return false;
	}

	private static Vec3d closestPoint(Box box, Vec3d point) {
		Vec3d clamped = new Vec3d(MathHelper.clamp(point.x, box.minX, box.maxX),
				MathHelper.clamp(point.y, box.minY, box.maxY),
				MathHelper.clamp(point.z, box.minZ, box.maxZ));
		return clamped.equals(point) ? box.getCenter() : clamped;
	}

	private static float pitchTo(Vec3d from, Vec3d to) {
		double dx = to.x - from.x;
		double dy = to.y - from.y;
		double dz = to.z - from.z;
		return MathHelper.clamp((float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))),
				-89.9F, 89.9F);
	}

	private void saveMovementRotation() {
		if (rotationSaved) {
			return;
		}
		rotationSaved = true;
		previousRotationActive = ServerRotation.active();
		previousRotationYaw = ServerRotation.yaw();
		previousRotationPitch = ServerRotation.pitch();
	}

	private void restoreMovementRotation() {
		if (!rotationSaved) {
			return;
		}
		if (previousRotationActive) {
			ServerRotation.set(previousRotationYaw, previousRotationPitch);
		} else {
			ServerRotation.clear();
		}
		rotationSaved = false;
	}

	private PlayerEntity closestEnemy(MinecraftClient client) {
		PlayerEntity closest = null;
		double closestDistance = Double.MAX_VALUE;
		for (PlayerEntity player : client.world.getPlayers()) {
			if (player == client.player || !player.isAlive() || player.isSpectator()
					|| player.isCreative()) {
				continue;
			}
			double distance = client.player.squaredDistanceTo(player);
			if (distance < closestDistance) {
				closest = player;
				closestDistance = distance;
			}
		}
		return closest;
	}

	private boolean isCrystalBase(MinecraftClient client, BlockPos pos) {
		return client.world.getBlockState(pos).isOf(Blocks.BEDROCK)
				|| client.world.getBlockState(pos).isOf(Blocks.OBSIDIAN);
	}

	private boolean canPlaceCrystal(MinecraftClient client, BlockPos pos) {
		return isCrystalBase(client, pos) && client.world.getBlockState(pos.up()).isAir()
				&& !hasEntityAbove(client, pos);
	}

	private boolean hasEntityAbove(MinecraftClient client, BlockPos pos) {
		Box box = new Box(pos.up());
		return !client.world.getOtherEntities(null, box, entity -> !(entity instanceof ItemEntity)).isEmpty();
	}

	private void switchToCrystal(MinecraftClient client) {
		for (int slot = 0; slot < 9; slot++) {
			if (client.player.getInventory().getStack(slot).isOf(Items.END_CRYSTAL)) {
				client.player.getInventory().setSelectedSlot(slot);
				return;
			}
		}
	}

	private static boolean isCrystalLike(Entity entity) {
		return entity instanceof EndCrystalEntity || entity instanceof SlimeEntity
				|| entity instanceof MagmaCubeEntity;
	}

	private Entity getCrosshairCrystal() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (!(client.crosshairTarget instanceof EntityHitResult hit) || !isCrystalLike(hit.getEntity())
				|| !hit.getEntity().isAlive()) {
			return null;
		}
		return hit.getEntity();
	}

	private static void attackEntity(MinecraftClient client, Entity entity) {
		if (client.player == null || client.interactionManager == null || !entity.isAlive()) {
			return;
		}
		client.interactionManager.attackEntity(client.player, entity);
		client.player.swingHand(Hand.MAIN_HAND);
	}

	private void resetDelay() {
		int min = Math.min(delayMin.value(), delayMax.value());
		int max = Math.max(delayMin.value(), delayMax.value());
		rolledDelay = ThreadLocalRandom.current().nextInt(min, max + 1);
		delayStartedAt = System.currentTimeMillis();
	}

	private void setTargetPos(BlockPos pos) {
		targetPos = pos;
	}

	private void resetRenderer() {
		targetPos = null;
		renderBox = null;
		renderAlpha = 0.0F;
		lastFrameTime = System.currentTimeMillis();
	}

	@Override
	public void onWorldRender(WorldRenderContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (!render.value() || targetPos == null || client.player == null || client.world == null) {
			return;
		}

		long now = System.currentTimeMillis();
		long frameDelta = now - lastFrameTime;
		lastFrameTime = now;
		float step = frameDelta * 0.005F;
		if (step > 1.0F) {
			return;
		}

		boolean aimingAtBlock = client.crosshairTarget != null
				&& client.crosshairTarget.getType() == HitResult.Type.BLOCK;
		float configuredAlpha = (color.value() >>> 24) / 255.0F;
		float targetAlpha = enabled() && client.player.getMainHandStack().isOf(Items.END_CRYSTAL)
				&& aimingAtBlock ? configuredAlpha : 0.0F;
		renderAlpha = approach(renderAlpha, targetAlpha, step);
		if (renderAlpha <= 0.01F) {
			targetPos = null;
			return;
		}

		if (renderBox == null) {
			renderBox = new Box(targetPos);
		}
		renderBox = renderBox.offset(
				(targetPos.getX() - renderBox.minX) * 0.05D,
				(targetPos.getY() - renderBox.minY) * 0.05D,
				(targetPos.getZ() - renderBox.minZ) * 0.05D);

		Camera camera = client.gameRenderer.getCamera();
		Vec3d eye = camera.getCameraPos();
		MatrixStack.Entry entry = context.matrices().peek();
		double minX = renderBox.minX - eye.x;
		double minY = renderBox.minY - eye.y;
		double minZ = renderBox.minZ - eye.z;
		double maxX = renderBox.maxX - eye.x;
		double maxY = renderBox.maxY - eye.y;
		double maxZ = renderBox.maxZ - eye.z;
		int argb = color.value();
		int red = argb >> 16 & 0xFF;
		int green = argb >> 8 & 0xFF;
		int blue = argb & 0xFF;
		int sourceAlpha = argb >>> 24;
		int fill = ((int) (renderAlpha * sourceAlpha / 4.0F) << 24) | red << 16 | green << 8 | blue;
		int outline = ((int) (renderAlpha * sourceAlpha) << 24) | red << 16 | green << 8 | blue;
		VertexConsumer fills = context.consumers().getBuffer(WorldLayers.filledBoxNoDepth());
		VertexConsumer lines = context.consumers().getBuffer(WorldLayers.linesNoDepth());
		ShapeRenderer.drawBoxFill(fills, entry, minX, minY, minZ, maxX, maxY, maxZ, fill, fill);
		ShapeRenderer.drawBoxEdges(lines, entry, minX, minY, minZ, maxX, maxY, maxZ, outline, 1.0F);
	}

	private static float approach(float value, float target, float step) {
		return value < target ? Math.min(value + step, target) : Math.max(value - step, target);
	}
}
