package com.birowo.client.platform.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.MinecraftClient;

import com.birowo.client.features.combat.AutoCrystalFeature;

@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {
	@Inject(method = "doItemUse", at = @At("HEAD"), cancellable = true, require = 1)
	private void birowo$cancelAutoCrystalItemUse(CallbackInfo info) {
		if (AutoCrystalFeature.onDoItemUse()) {
			info.cancel();
		}
	}
}
