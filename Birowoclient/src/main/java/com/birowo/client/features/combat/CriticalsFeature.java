package com.birowo.client.features.combat;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.platform.combat.CriticalsController;

/**
 * Applies CorzClient-style critical-hit timing to attacks on players.
 */
public final class CriticalsFeature extends Feature {
	private final ConfigValue<CriticalsController.Mode> mode = setting(
			ConfigValues.ofEnum("mode", CriticalsController.Mode.LEGIT));

	public CriticalsFeature() {
		super("criticals", "Criticals", "Times attacks on players to produce critical hits.",
				FeatureCategory.COMBAT);
		mode.format(value -> switch (value) {
			case LEGIT -> "Legit";
			case MINIMAL -> "Minimal";
			case SILENT -> "Silent";
		});
	}

	@Override
	protected void onEnable() {
		updateController();
	}

	@Override
	protected void onDisable() {
		CriticalsController.configure(false, mode.value());
		CriticalsController.reset();
	}

	@Override
	public void onTick() {
		updateController();
		CriticalsController.tick();
	}

	private void updateController() {
		CriticalsController.configure(true, mode.value());
	}
}
