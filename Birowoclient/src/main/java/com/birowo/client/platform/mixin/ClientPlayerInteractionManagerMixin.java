package com.birowo.client.platform.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import com.birowo.client.features.render.PlayerActivityDebugFeature;
import com.birowo.client.features.combat.AutoShieldBreakerFeature;
import com.birowo.client.features.combat.TriggerBotFeature;
import com.birowo.client.platform.combat.CrystalOptimizerController;
import com.birowo.client.platform.combat.BacktrackController;
import com.birowo.client.platform.combat.SafeAnchorController;
import com.birowo.client.platform.combat.WtapController;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {
	@Inject(method = "attackBlock", at = @At("HEAD"), require = 1, expect = 1)
	private void birowo$trackOwnBlockBreak(BlockPos pos, Direction direction,
			CallbackInfoReturnable<Boolean> info) {
		PlayerActivityDebugFeature.observeLocalBlockBreak(pos);
	}

	@Inject(method = "updateBlockBreakingProgress", at = @At("HEAD"), require = 1, expect = 1)
	private void birowo$trackOwnBlockBreakProgress(BlockPos pos, Direction direction,
			CallbackInfoReturnable<Boolean> info) {
		PlayerActivityDebugFeature.observeLocalBlockBreak(pos);
	}

	@Inject(method = "interactBlock", at = @At("HEAD"), require = 1, expect = 1)
	private void birowo$trackPlacedAnchor(ClientPlayerEntity player, Hand hand, BlockHitResult hit,
			CallbackInfoReturnable<ActionResult> info) {
		SafeAnchorController.onBlockInteraction(player, hand, hit);
	}

	@Inject(method = "attackEntity", at = @At("HEAD"), require = 1, expect = 1)
	private void birowo$trackAttack(PlayerEntity player, Entity target, CallbackInfo info) {
		if (player == MinecraftClient.getInstance().player) {
			AutoShieldBreakerFeature.beforeAttack(player, target);
		}
		if (player == MinecraftClient.getInstance().player) {
			BacktrackController.onAttack(target);
		}
		CrystalOptimizerController.onAttack(player, target);
	}

	@Inject(method = "attackEntity", at = @At("RETURN"), require = 1, expect = 1)
	private void birowo$startWtapRelease(PlayerEntity player, Entity target, CallbackInfo info) {
		if (player == MinecraftClient.getInstance().player) {
			TriggerBotFeature.onAttackRegistered(target);
			AutoShieldBreakerFeature.afterAttack(player);
		}
		if (player == MinecraftClient.getInstance().player && target instanceof PlayerEntity targetPlayer) {
			WtapController.onAttack(player, targetPlayer);
		}
	}
}
