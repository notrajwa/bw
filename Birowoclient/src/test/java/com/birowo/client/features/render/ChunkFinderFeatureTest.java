package com.birowo.client.features.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ChunkFinderFeatureTest {
	@Test
	void scoringWeightsRareFindingsMoreThanOrdinaryBlocks() {
		assertTrue(ChunkFinderFeature.scoreForCounts(0, 0, 0, 0, 1, 0)
				> ChunkFinderFeature.scoreForCounts(1, 0, 0, 0, 0, 0));
		assertTrue(ChunkFinderFeature.scoreForCounts(0, 0, 0, 0, 0, 1)
				> ChunkFinderFeature.scoreForCounts(0, 0, 0, 1, 0, 0));
	}

	@Test
	void sensitivityThresholdMovesTowardWeakerEvidenceAtHigherValues() {
		assertEquals(41, ChunkFinderFeature.threshold(1));
		assertEquals(25, ChunkFinderFeature.threshold(5));
		assertEquals(5, ChunkFinderFeature.threshold(10));
		assertEquals(5, ChunkFinderFeature.threshold(50));
	}

	@Test
	void rareSpawnerAndTrialEvidenceCanClassifyAChunkOnItsOwn() {
		assertEquals(ChunkFinderFeature.Kind.DUNGEON,
				ChunkFinderFeature.classifyCounts(0, 0, 0, 0, 1, 0, 5));
		assertEquals(ChunkFinderFeature.Kind.TRIAL_CHAMBER,
				ChunkFinderFeature.classifyCounts(0, 0, 0, 0, 0, 1, 5));
	}

	@Test
	void ordinaryStorageNeedsEnoughEvidenceAtTheSelectedSensitivity() {
		assertNull(ChunkFinderFeature.classifyCounts(3, 0, 0, 0, 0, 0, 5));
		assertEquals(ChunkFinderFeature.Kind.STORAGE,
				ChunkFinderFeature.classifyCounts(9, 0, 0, 0, 0, 0, 5));
	}
}
