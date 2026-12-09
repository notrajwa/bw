package com.birowo.client.features.combat;

import java.util.Random;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.boss.dragon.EnderDragonEntity;
import net.minecraft.entity.mob.GhastEntity;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.mob.SlimeEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.hit.HitResult.Type;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.platform.combat.NameProtectController;
import com.birowo.client.platform.combat.aim.AimStepBudget;
import com.birowo.client.platform.combat.aim.AngleMath;
import com.birowo.client.platform.combat.aim.FixedRateTicker;
import com.birowo.client.platform.combat.aim.MouseNoiseGenerator;
import com.birowo.client.platform.combat.aim.RotationDelta;
import com.birowo.client.platform.combat.aim.SmoothAimController;
import com.birowo.client.platform.camera.FreeCam;
import com.birowo.client.platform.rotation.ServerRotation;

public final class AimAssistFeature extends Feature {
	private enum AimMode {
		SIMPLE,
		ADAPTIVE
	}

	private enum Targets {
		PLAYERS,
		PLAYERS_MOBS,
		MOBS
	}

	private final ConfigValue<AimMode> aimMode = setting(ConfigValues.ofEnum("mode", AimMode.SIMPLE));
	private final ConfigValue<Targets> targets = setting(ConfigValues.ofEnum("targets", Targets.PLAYERS));
	private final ConfigValue<Boolean> requireMouseDown = setting(ConfigValues.ofBoolean("require_mouse_down", true));
	private final ConfigValue<Double> horizontalSpeed = setting(
			ConfigValues.ofDouble("horizontal_speed", 5.0D, 1.0D, 10.0D, 0.1D));
	private final ConfigValue<Boolean> aimVertically = setting(ConfigValues.ofBoolean("aim_vertically", false));
	private final ConfigValue<Double> verticalSpeed = setting(
			ConfigValues.ofDouble("vertical_speed", 5.0D, 1.0D, 10.0D, 0.1D));
	private final ConfigValue<Double> maxAngle = setting(
			ConfigValues.ofDouble("max_angle", 180.0D, 1.0D, 360.0D, 1.0D));
	private final ConfigValue<Double> maxDistance = setting(
			ConfigValues.ofDouble("distance", 5.0D, 1.0D, 8.0D, 0.1D));
	private final ConfigValue<Boolean> visibilityCheck = setting(ConfigValues.ofBoolean("visibility_check", true));
	private final ConfigValue<Boolean> weaponsOnly = setting(ConfigValues.ofBoolean("weapons_only", false));
	private final ConfigValue<Boolean> strafeIncrease = setting(ConfigValues.ofBoolean("strafe_increase", false));

	private final MouseNoiseGenerator simpleAimSolver = new MouseNoiseGenerator(new Random());
	private final SmoothAimController adaptiveAimSolver = new SmoothAimController(new Random());
	private final FixedRateTicker assistTimer = new FixedRateTicker(1000);
	private final AimStepBudget mouseStepConverter = new AimStepBudget(40.0D, 20.0D);

	private LivingEntity target;
	private Vec3d lastTargetPos;
	private int lockTicksRemaining;
	private int ticksSinceAcquire;
	private long handCrosshairCooldownEndMs;
	private String activeModeName = "";

	public AimAssistFeature() {
		super("aimassist", "AimAssist", "Smoothly adjusts aim toward a selected target.",
				FeatureCategory.COMBAT);
		aimMode.format(AimAssistFeature::displayName);
		targets.format(value -> switch (value) {
			case PLAYERS -> "Players";
			case PLAYERS_MOBS -> "Players + Mobs";
			case MOBS -> "Mobs";
		});
	}

	@Override
	protected void onEnable() {
		resetAll();
	}

	@Override
	protected void onDisable() {
		resetAll();
	}

	@Override
	public void onTick() {
		mouseStepConverter.resetBudgets();
	}

	@Override
	public void onRender() {
		MinecraftClient client = MinecraftClient.getInstance();
		int elapsedTicks = assistTimer.getElapsedTicks(System.nanoTime());
		if (client.player == null || client.world == null || client.interactionManager == null
				|| client.currentScreen != null || client.options == null) {
			clearTarget();
			assistTimer.reset();
			return;
		}

		String modeName = aimMode.value().name();
		if (!modeName.equals(activeModeName)) {
			activeModeName = modeName;
			clearTarget();
		}

		if (!isAimAllowed(client)
				|| requireMouseDown.value() && !client.options.attackKey.isPressed()) {
			clearTarget();
			return;
		}

		updateTargetSelection(client, elapsedTicks);
		if (target == null || elapsedTicks == 0) {
			return;
		}

		float tickDelta = client.getRenderTickCounter().getTickProgress(false);
		RotationDelta rotation = aimMode.value() == AimMode.ADAPTIVE
				? computeAdaptiveAim(client, elapsedTicks, tickDelta)
				: computeSimpleAim(client, elapsedTicks, tickDelta);
		applyAimDelta(client, rotation);
	}

	private boolean isAimAllowed(MinecraftClient client) {
		if (FreeCam.active() || ServerRotation.active()) {
			return false;
		}
		ItemStack heldItem = client.player.getMainHandStack();
		if (weaponsOnly.value() && !isMeleeWeapon(heldItem)) {
			return false;
		}

		long now = System.currentTimeMillis();
		boolean miningToolOnBlock = (heldItem.isIn(ItemTags.PICKAXES) || heldItem.isIn(ItemTags.SHOVELS))
				&& client.crosshairTarget != null && client.crosshairTarget.getType() == Type.BLOCK;
		if (miningToolOnBlock) {
			handCrosshairCooldownEndMs = now + 250L;
			return false;
		}
		return now >= handCrosshairCooldownEndMs;
	}

	private boolean isMeleeWeapon(ItemStack stack) {
		return !stack.isEmpty() && (stack.isIn(ItemTags.SWORDS) || stack.isIn(ItemTags.AXES)
				|| stack.isIn(ItemTags.SPEARS) || stack.isOf(Items.TRIDENT) || stack.isOf(Items.MACE));
	}

	private void updateTargetSelection(MinecraftClient client, int elapsedTicks) {
		ticksSinceAcquire += elapsedTicks;
		if (target != null && !isValidTarget(client, target)) {
			clearTarget();
		}

		if (target == null) {
			if (lockTicksRemaining > 0) {
				lockTicksRemaining -= elapsedTicks;
			} else {
				lockTicksRemaining = 20;
				LivingEntity selected = findBestTarget(client);
				if (selected != null) {
					target = selected;
					ticksSinceAcquire = 0;
					resetPrediction();
				}
			}
		} else if (!requireMouseDown.value() && ticksSinceAcquire > 700) {
			ticksSinceAcquire = 0;
			LivingEntity selected = findBestTarget(client);
			if (selected != null && selected != target) {
				target = selected;
				resetPrediction();
			}
		}
	}

	private LivingEntity findBestTarget(MinecraftClient client) {
		LivingEntity best = null;
		double bestYaw = Double.MAX_VALUE;
		double bestDistance = Double.MAX_VALUE;
		Box searchBox = client.player.getBoundingBox().expand(maxDistance.value());

		for (LivingEntity candidate : client.world.getEntitiesByClass(LivingEntity.class, searchBox,
				entity -> isIncludedTarget(client, entity) && isWithinDistance(client, entity))) {
			double yaw = yawOffset(client, candidate);
			if (maxAngle.value() < 360.0D && yaw > maxAngle.value() / 2.0D) {
				continue;
			}
			if (visibilityCheck.value() && !client.player.canSee(candidate)) {
				continue;
			}

			double distance = distanceToBox(client.player.getEyePos(), candidate.getBoundingBox());
			if (yaw < bestYaw - 1.0E-6D
					|| Math.abs(yaw - bestYaw) <= 1.0E-6D && distance < bestDistance) {
				best = candidate;
				bestYaw = yaw;
				bestDistance = distance;
			}
		}
		return best;
	}

	private boolean isValidTarget(MinecraftClient client, LivingEntity candidate) {
		if (!isIncludedTarget(client, candidate) || !isWithinDistance(client, candidate)) {
			return false;
		}
		return maxAngle.value() >= 360.0D
				|| yawOffset(client, candidate) <= maxAngle.value() / 2.0D + 15.0D;
	}

	private boolean isIncludedTarget(MinecraftClient client, LivingEntity candidate) {
		if (candidate == client.player || candidate == client.player.getVehicle()
				|| !candidate.isAlive() || candidate.isRemoved() || candidate.isSpectator()
				|| candidate.getHealth() <= 0.0F || candidate.isInvisible() && isEmptyInvisible(candidate)) {
			return false;
		}
		if (candidate instanceof PlayerEntity player) {
			return targets.value() != Targets.MOBS && !player.isCreative()
					&& !NameProtectController.isFriendName(player.getName().getString())
					&& !client.player.isTeammate(player);
		}
		return targets.value() != Targets.PLAYERS
				&& (candidate instanceof Monster || candidate instanceof SlimeEntity
						|| candidate instanceof GhastEntity || candidate instanceof EnderDragonEntity);
	}

	private boolean isEmptyInvisible(LivingEntity entity) {
		return entity.getMainHandStack().isEmpty()
				&& entity.getEquippedStack(net.minecraft.entity.EquipmentSlot.HEAD).isEmpty()
				&& entity.getEquippedStack(net.minecraft.entity.EquipmentSlot.CHEST).isEmpty()
				&& entity.getEquippedStack(net.minecraft.entity.EquipmentSlot.LEGS).isEmpty()
				&& entity.getEquippedStack(net.minecraft.entity.EquipmentSlot.FEET).isEmpty();
	}

	private boolean isWithinDistance(MinecraftClient client, LivingEntity candidate) {
		return distanceToBox(client.player.getEyePos(), candidate.getBoundingBox()) <= maxDistance.value();
	}

	private double yawOffset(MinecraftClient client, LivingEntity candidate) {
		return Math.abs(AngleMath.pitchDeltaToward(client.player.getYaw(),
				candidate.getX() - client.player.getX(), candidate.getZ() - client.player.getZ()));
	}

	private static double distanceToBox(Vec3d point, Box box) {
		double x = MathHelper.clamp(point.x, box.minX, box.maxX);
		double y = MathHelper.clamp(point.y, box.minY, box.maxY);
		double z = MathHelper.clamp(point.z, box.minZ, box.maxZ);
		return point.distanceTo(new Vec3d(x, y, z));
	}

	private RotationDelta computeSimpleAim(MinecraftClient client, int elapsedTicks, float tickDelta) {
		Vec3d cameraPos = client.player.getCameraPosVec(tickDelta);
		Vec3d lerpedPos = target.getLerpedPos(tickDelta);
		double velocityX = 0.0D;
		double velocityZ = 0.0D;
		if (lastTargetPos != null) {
			velocityX = (lerpedPos.x - lastTargetPos.x) / elapsedTicks;
			velocityZ = (lerpedPos.z - lastTargetPos.z) / elapsedTicks;
		}
		lastTargetPos = lerpedPos;

		double predictedX = lerpedPos.x + velocityX * 1.7D;
		double predictedZ = lerpedPos.z + velocityZ * 1.7D;
		float yaw = client.player.getYaw();
		double yawDelta = AngleMath.pitchDeltaToward(yaw, predictedX - cameraPos.x, predictedZ - cameraPos.z);
		double yawToTarget = Math.abs(AngleMath.pitchDeltaToward(yaw,
				target.getX() - client.player.getX(), target.getZ() - client.player.getZ()));
		double aimY = AngleMath.clamp(cameraPos.y, lerpedPos.y + 0.1D,
				lerpedPos.y + Math.max(0.1D, target.getHeight() - 0.1D));
		double horizontalDistance = Math.hypot(lerpedPos.x - cameraPos.x, lerpedPos.z - cameraPos.z);
		double pitchDelta = AngleMath.wrapDegrees(
				AngleMath.safePitchFromDelta(aimY - cameraPos.y, horizontalDistance) - client.player.getPitch());
		double distance = client.player.distanceTo(target);
		double strafe = client.player.input.getMovementInput().x;

		for (int tick = 0; tick < elapsedTicks; tick++) {
			simpleAimSolver.updateNoise(yawDelta, yawToTarget, pitchDelta, distance, strafe,
					horizontalSpeed.value(), verticalSpeed.value(), aimVertically.value(), strafeIncrease.value());
		}
		return simpleAimSolver.takeMouseDelta();
	}

	private RotationDelta computeAdaptiveAim(MinecraftClient client, int elapsedTicks, float tickDelta) {
		Vec3d cameraPos = client.player.getCameraPosVec(tickDelta);
		Vec3d lerpedPos = target.getLerpedPos(tickDelta);
		Box box = target.getBoundingBox();
		Vec3d selfVelocity = client.player.getVelocity();
		SmoothAimController.Frame frame = new SmoothAimController.Frame(
				cameraPos.x, cameraPos.y, cameraPos.z, client.player.isOnGround(),
				lerpedPos.x, lerpedPos.z, box.minY, box.maxY,
				target.getX() - target.lastX, target.getY() - target.lastY, target.getZ() - target.lastZ,
				selfVelocity.x, selfVelocity.y, selfVelocity.z,
				client.player.distanceTo(target), client.player.getYaw(), client.player.getPitch(),
				client.player.input.getMovementInput().x);
		double sensitivity = sensitivityMouse(client);
		for (int tick = 0; tick < elapsedTicks; tick++) {
			adaptiveAimSolver.updateAimFrame(frame, horizontalSpeed.value(), verticalSpeed.value(),
					aimVertically.value(), strafeIncrease.value(), sensitivity);
		}
		return adaptiveAimSolver.takePendingMouseDelta();
	}

	private void applyAimDelta(MinecraftClient client, RotationDelta rotation) {
		if (rotation.isZero()) {
			return;
		}

		float sensitivity = sensitivityMouse(client);
		int yawSteps = mouseStepConverter.consumeTargetBudget(rotation.yaw(), sensitivity);
		int pitchSteps = mouseStepConverter.consumeMaxBudget(rotation.pitch(), sensitivity);
		if (yawSteps == 0 && pitchSteps == 0) {
			return;
		}

		float yawDelta = yawSteps * sensitivity;
		float nextPitch = MathHelper.clamp(client.player.getPitch() + pitchSteps * sensitivity, -90.0F, 90.0F);
		float pitchDelta = nextPitch - client.player.getPitch();
		client.player.setYaw(client.player.getYaw() + yawDelta);
		client.player.setPitch(nextPitch);
		client.player.lastYaw += yawDelta;
		client.player.lastPitch += pitchDelta;
	}

	private static float sensitivityMouse(MinecraftClient client) {
		double value = client.options.getMouseSensitivity().getValue() * 0.6D + 0.2D;
		return (float) (value * value * value * 8.0D * 0.15D);
	}

	private void clearTarget() {
		target = null;
		lockTicksRemaining = 0;
		lastTargetPos = null;
		simpleAimSolver.resetCarry();
		adaptiveAimSolver.reset();
	}

	private void resetPrediction() {
		lastTargetPos = null;
		adaptiveAimSolver.reset();
	}

	private void resetAll() {
		clearTarget();
		simpleAimSolver.resetAll();
		assistTimer.reset();
		mouseStepConverter.resetBudgets();
		ticksSinceAcquire = 0;
		handCrosshairCooldownEndMs = 0L;
		activeModeName = aimMode.value().name();
	}

	private static String displayName(Enum<?> value) {
		String name = value.name().toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
		return Character.toUpperCase(name.charAt(0)) + name.substring(1);
	}

	static float stepAngle(float current, float target, float maxStep) {
		float difference = MathHelper.wrapDegrees(target - current);
		return Math.abs(difference) <= maxStep
				? MathHelper.wrapDegrees(target)
				: MathHelper.wrapDegrees(current + Math.copySign(maxStep, difference));
	}
}
