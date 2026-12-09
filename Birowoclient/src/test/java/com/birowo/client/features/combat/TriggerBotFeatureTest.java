package com.birowo.client.features.combat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class TriggerBotFeatureTest {
	@Test
	void cooldownGateUsesTheConfiguredChargeThreshold() {
		assertFalse(TriggerBotFeature.cooldownReady(0.79F, 80));
		assertTrue(TriggerBotFeature.cooldownReady(0.80F, 80));
		assertTrue(TriggerBotFeature.cooldownReady(0.0F, 0));
	}

	@Test
	void cooldownChargeIsClampedToItsSupportedRange() {
		assertFalse(TriggerBotFeature.cooldownReady(0.99F, 101));
		assertTrue(TriggerBotFeature.cooldownReady(1.0F, 101));
		assertTrue(TriggerBotFeature.cooldownReady(0.0F, -1));
	}

	@Test
	void shieldFacingCheckOnlyBlocksAttacksFromWithinItsAngle() {
		assertTrue(TriggerBotFeature.isAngleWithin(0.0D, 1.0D, 0.1D, 1.0D, 15.0D));
		assertFalse(TriggerBotFeature.isAngleWithin(0.0D, 1.0D, 1.0D, 0.0D, 15.0D));
	}
}
