package com.birowo.client.platform.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.network.ClientPlayerEntity;

import com.birowo.client.platform.rotation.ServerRotation;
import com.birowo.client.features.combat.AutoCrystalFeature;

/**
 * Keeps movement packets aligned with the player's real movement yaw.
 *
 * <p>Features may supply an explicit server rotation through the shared rotation holder.
 *
 * <p>Verified against Minecraft 1.21.11 (Yarn 1.21.11+build.6).
 */
@Mixin(ClientPlayerEntity.class)
public abstract class ClientPlayerEntityMixin {
	@Inject(method = "sendMovementPackets", at = @At("HEAD"), require = 1)
	private void birowo$runAutoCrystal(CallbackInfo info) {
		AutoCrystalFeature.onMovementPackets();
	}

	@Inject(method = "sendMovementPackets", at = @At("RETURN"), require = 1)
	private void birowo$updateAutoCrystalSprint(CallbackInfo info) {
		AutoCrystalFeature.onMovementPacketsReturn();
	}

	@ModifyExpressionValue(method = "sendMovementPackets", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/network/ClientPlayerEntity;getYaw()F"), require = 1)
	private float birowo$useServerRotationPacketYaw(float original) {
		return ServerRotation.active() ? ServerRotation.yaw() : original;
	}

	@ModifyExpressionValue(method = "sendMovementPackets", at = @At(value = "INVOKE",
			target = "Lnet/minecraft/client/network/ClientPlayerEntity;getPitch()F"), require = 1)
	private float birowo$useServerRotationPacketPitch(float original) {
		return ServerRotation.active() ? ServerRotation.pitch() : original;
	}
}
