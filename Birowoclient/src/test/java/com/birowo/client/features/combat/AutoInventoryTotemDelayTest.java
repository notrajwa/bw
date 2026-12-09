package com.birowo.client.features.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

final class AutoInventoryTotemDelayTest {
	@Test
	void reactionBoundsRoundToTicksAndKeepTheMinimumFourBucketsWide() {
		int minimum = AutoInventoryTotemDelay.minimumReactionTicks(45);

		assertEquals(1, minimum);
		assertEquals(6, AutoInventoryTotemDelay.maximumReactionTicks(300, minimum));
		assertEquals(4, AutoInventoryTotemDelay.maximumReactionTicks(60, minimum));
		assertEquals(10, AutoInventoryTotemDelay.minimumReactionTicks(501));
	}

	@Test
	void variedDelaysKeepConsecutiveSamplesTwoTicksApartAndRememberRecentBuckets() {
		AutoInventoryTotemDelay delay = new AutoInventoryTotemDelay(new Random(12L));
		int previous = delay.pickVariedDelay(1, 6);
		delay.recordDelay(previous);

		for (int i = 0; i < 30; i++) {
			int next = delay.pickVariedDelay(1, 6);
			assertTrue(next >= 1 && next <= 6);
			assertTrue(Math.abs(next - previous) >= 2);
			delay.recordDelay(next);
			previous = next;
		}
	}

	@Test
	void inventorySlotMappingAndFollowUpDamageThresholdMatchCorz() {
		assertEquals(36, AutoInventoryTotemDelay.toHandlerSlot(0));
		assertEquals(44, AutoInventoryTotemDelay.toHandlerSlot(8));
		assertEquals(9, AutoInventoryTotemDelay.toHandlerSlot(9));
		assertEquals(40, AutoInventoryTotemDelay.toHandlerSlot(40));
		assertTrue(AutoInventoryTotemDelay.hasHealthDropped(19.0F, 20.0F));
		assertTrue(!AutoInventoryTotemDelay.hasHealthDropped(19.1F, 20.0F));
	}
}
