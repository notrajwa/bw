package com.birowo.client.platform.combat;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractEntityC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Vec3d;

import com.birowo.client.platform.mixin.PlayerInteractEntityC2SPacketAccessor;

/**
 * Reproduces CorzClient's packet-based critical-hit timing for attacks on players.
 */
public final class CriticalsController {
	private static boolean enabled;
	private static Mode mode = Mode.LEGIT;
	private static PlayerInteractEntityC2SPacket pendingAttack;
	private static int resendDelayTicks;
	private static boolean resendingAttack;

	private CriticalsController() {
	}

	public static void configure(boolean enabled, Mode mode) {
		CriticalsController.enabled = enabled;
		CriticalsController.mode = mode == null ? Mode.LEGIT : mode;
	}

	/**
	 * Intercepts eligible outgoing player-attack packets.
	 *
	 * @return whether the outgoing packet should be cancelled
	 */
	public static boolean interceptOutgoing(Packet<?> packet) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (!enabled || resendingAttack || !isEligibleForCrit(client.player)) {
			return false;
		}

		if (packet instanceof PlayerInteractEntityC2SPacket attack && isAttack(attack)) {
			Entity target = client.world.getEntityById(
					((PlayerInteractEntityC2SPacketAccessor) attack).birowo$getEntityId());
			if (!(target instanceof PlayerEntity)) {
				return false;
			}

			if (mode == Mode.SILENT) {
				sendPositionOffsetPacket(client.player, 0.0625D);
				sendPositionOffsetPacket(client.player, 0.0D);
				return false;
			}

			pendingAttack = attack;
			if (mode == Mode.LEGIT) {
				client.player.jump();
				resendDelayTicks = 6;
			} else {
				Vec3d velocity = client.player.getVelocity();
				client.player.setVelocity(velocity.x, velocity.y + 0.15D, velocity.z);
				resendDelayTicks = 1;
			}
			return true;
		}

		return packet instanceof HandSwingC2SPacket
				&& mode != Mode.SILENT && pendingAttack != null;
	}

	public static void tick() {
		if (pendingAttack == null) {
			return;
		}
		if (resendDelayTicks > 0) {
			resendDelayTicks--;
			return;
		}

		MinecraftClient client = MinecraftClient.getInstance();
		PlayerInteractEntityC2SPacket attack = pendingAttack;
		resendingAttack = true;
		try {
			if (client.crosshairTarget != null
					&& client.crosshairTarget.getType() == HitResult.Type.ENTITY
					&& client.player != null && client.player.networkHandler != null) {
				client.player.networkHandler.sendPacket(attack);
				client.player.swingHand(Hand.MAIN_HAND);
			}
		} finally {
			resendingAttack = false;
			pendingAttack = null;
			resendDelayTicks = 0;
		}
	}

	public static void reset() {
		pendingAttack = null;
		resendDelayTicks = 0;
		resendingAttack = false;
	}

	private static boolean isEligibleForCrit(ClientPlayerEntity player) {
		return player != null && MinecraftClient.getInstance().world != null
				&& player.isOnGround() && !player.isSubmergedInWater()
				&& !player.isInLava() && !player.isClimbing();
	}

	private static boolean isAttack(PlayerInteractEntityC2SPacket packet) {
		AttackProbe probe = new AttackProbe();
		packet.handle(probe);
		return probe.attackActive;
	}

	private static void sendPositionOffsetPacket(ClientPlayerEntity player, double yOffset) {
		player.networkHandler.sendPacket(new PlayerMoveC2SPacket.PositionAndOnGround(
				player.getX(), player.getY() + yOffset, player.getZ(), false, player.horizontalCollision));
	}

	private static final class AttackProbe implements PlayerInteractEntityC2SPacket.Handler {
		private boolean attackActive;

		@Override
		public void interact(Hand hand) {
		}

		@Override
		public void attack() {
			attackActive = true;
		}

		@Override
		public void interactAt(Hand hand, Vec3d position) {
		}
	}

	public enum Mode {
		LEGIT,
		MINIMAL,
		SILENT
	}
}
