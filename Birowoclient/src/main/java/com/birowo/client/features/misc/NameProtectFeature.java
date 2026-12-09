package com.birowo.client.features.misc;

import net.minecraft.client.MinecraftClient;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.platform.combat.NameProtectController;

public final class NameProtectFeature extends Feature {
	private final ConfigValue<String> alias = setting(ConfigValues.ofString("alias", "You"));
	private final ConfigValue<Boolean> hideOthers = setting(ConfigValues.ofBoolean("hide_others", false));
	private final ConfigValue<Boolean> hideFriends = setting(ConfigValues.ofBoolean("hide_friends", false));
	private final ConfigValue<String> friends = setting(ConfigValues.ofString("friends", ""));

	public NameProtectFeature() {
		super("nameprotect", "NameProtect", "Replaces your name and can mask other players and friends.",
				FeatureCategory.MISC);
	}

	@Override
	protected void onEnable() {
		updateController();
	}

	@Override
	protected void onDisable() {
		NameProtectController.configure(false, "", "You", false, false, friends.value());
	}

	@Override
	public void onTick() {
		updateController();
	}

	private void updateController() {
		MinecraftClient client = MinecraftClient.getInstance();
		String username = client.getSession() == null ? "" : client.getSession().getUsername();
		NameProtectController.configure(enabled(), username, alias.value(),
				hideOthers.value(), hideFriends.value(), friends.value());
	}
}