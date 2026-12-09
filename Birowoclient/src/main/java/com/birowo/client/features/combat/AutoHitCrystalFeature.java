package com.birowo.client.features.combat;

import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.decoration.EndCrystalEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.platform.rotation.ServerRotation;

public final class AutoHitCrystalFeature extends Feature {
	private static volatile boolean active;

	private final ConfigValue<Double> range = setting(ConfigValues.ofDouble("range", 5.0D, 2.0D, 6.0D, 0.1D));
	private final ConfigValue<Boolean> rotate = setting(ConfigValues.ofBoolean("rotate", false));
	private final ConfigValue<Integer> delay = setting(ConfigValues.ofInt("delay", 0, 0, 1000));

	private int lastCrystalEntityId = -1;
	private long lastTargetTick = Long.MIN_VALUE;
	private long tickCount;
	private long lastHitAt;

	public AutoHitCrystalFeature() {
		super("autohitcrystal", "AutoHitCrystal", "Automatically attacks the nearest crystal in range.",
				FeatureCategory.COMBAT);
		range.format(value -> String.format(java.util.Locale.ROOT, "%.1f blocks", value));
		delay.format(value -> value + " ms");
	}

	@Override
	protected void onEnable() {
		active = true;
		lastCrystalEntityId = -1;
		lastTargetTick = Long.MIN_VALUE;
		tickCount = 0L;
		lastHitAt = System.currentTimeMillis();
	}

	@Override
	protected void onDisable() {
		active = false;
		ServerRotation.clear();
		lastCrystalEntityId = -1;
		lastTargetTick = Long.MIN_VALUE;
	}

	@Override
	public void onTick() {
		tickCount++;
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.interactionManager == null || client.world == null
				|| client.currentScreen != null || client.player.isUsingItem()) {
			lastCrystalEntityId = -1;
			ServerRotation.clear();
			return;
		}
		if (System.currentTimeMillis() - lastHitAt < delay.value()) {
			ServerRotation.clear();
			return;
		}

		EndCrystalEntity crystal = findNearestCrystal(client);
		if (crystal == null) {
			lastCrystalEntityId = -1;
			ServerRotation.clear();
			return;
		}

		if (rotate.value()) {
			rotateTo(client, crystal);
			if (lastCrystalEntityId != crystal.getId() || lastTargetTick != tickCount - 1L) {
				lastCrystalEntityId = crystal.getId();
				lastTargetTick = tickCount;
				return;
			}
		}

		client.interactionManager.attackEntity(client.player, crystal);
		client.player.swingHand(Hand.MAIN_HAND);
		lastHitAt = System.currentTimeMillis();
		lastCrystalEntityId = -1;
		lastTargetTick = Long.MIN_VALUE;
	}

	private EndCrystalEntity findNearestCrystal(MinecraftClient client) {
		Vec3d eyePos = client.player.getEyePos();
		double maxDistanceSquared = range.value() * range.value();
		EndCrystalEntity nearest = null;
		double nearestDistanceSquared = Double.MAX_VALUE;

		for (Entity entity : client.world.getEntities()) {
			if (!(entity instanceof EndCrystalEntity crystal) || !crystal.isAlive()) {
				continue;
			}
			double distanceSquared = eyePos.squaredDistanceTo(crystal.getEntityPos());
			if (distanceSquared <= maxDistanceSquared && distanceSquared < nearestDistanceSquared) {
				nearest = crystal;
				nearestDistanceSquared = distanceSquared;
			}
		}
		return nearest;
	}

	private void rotateTo(MinecraftClient client, EndCrystalEntity crystal) {
		Vec3d origin = client.player.getEyePos();
		Vec3d target = crystal.getEntityPos();
		double dx = target.x - origin.x;
		double dy = target.y - origin.y;
		double dz = target.z - origin.z;
		float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
		float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
		ServerRotation.set(yaw, MathHelper.clamp(pitch, -89.9F, 89.9F));
	}

	public static boolean active() {
		return active;
	}
}
