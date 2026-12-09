package com.birowo.client.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

final class AimAssistFeatureTest {
	@Test
	void angleStepTakesTheShortestPathAcrossTheYawBoundary() {
		assertEquals(-179.0F, AimAssistFeature.stepAngle(179.0F, -179.0F, 2.0F), 0.001F);
	}

	@Test
	void angleStepDoesNotOvershootItsTarget() {
		assertEquals(4.0F, AimAssistFeature.stepAngle(0.0F, 4.0F, 10.0F), 0.001F);
	}
}
