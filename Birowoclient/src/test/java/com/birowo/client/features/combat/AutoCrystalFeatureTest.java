package com.birowo.client.features.combat;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;

final class AutoCrystalFeatureTest {
	@Test
	void damageTickAllowsEqualOrGreaterDamageOnly() {
		assertTrue(AutoCrystalFeature.damageTickSatisfied(8.0D, 8.0D));
		assertTrue(AutoCrystalFeature.damageTickSatisfied(9.0D, 8.0D));
		assertFalse(AutoCrystalFeature.damageTickSatisfied(7.9D, 8.0D));
	}
}
