package com.birowo.client.features.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.util.math.BlockPos;

class SusChunkFinderFeatureTest {
	@Test
	void sensitivityControlsSignalScoreThreshold() {
		assertFalse(SusChunkFinderFeature.reachesThreshold(21, 6));
		assertTrue(SusChunkFinderFeature.reachesThreshold(22, 6));
	}

	@Test
	void clampsSensitivityToSupportedRange() {
		assertFalse(SusChunkFinderFeature.reachesThreshold(41, 0));
		assertTrue(SusChunkFinderFeature.reachesThreshold(42, 0));
		assertFalse(SusChunkFinderFeature.reachesThreshold(5, 11));
		assertTrue(SusChunkFinderFeature.reachesThreshold(6, 11));
	}

	@Test
	void amethystLightSignalsCarryMoreWeightThanGrowthSignals() {
		assertTrue(SusChunkFinderFeature.scoreForSignals(1, 0, 0, 0, 0, 0)
				> SusChunkFinderFeature.scoreForSignals(0, 1, 0, 0, 0, 0));
	}

	@Test
	void nearbyAmethystCellsCanJoinOneGeodeAcrossChunkEdges() {
		assertTrue(SusChunkFinderFeature.withinAmethystCluster(new BlockPos(15, 20, 0),
				new BlockPos(20, 24, 5)));
		assertFalse(SusChunkFinderFeature.withinAmethystCluster(new BlockPos(15, 20, 0),
				new BlockPos(21, 20, 0)));
	}

	@Test
	void signalCountsAreCappedToAvoidOneFeatureDominatingTheScore() {
		assertEquals(152, SusChunkFinderFeature.scoreForSignals(100, 100, 100, 100, 100, 100));
	}

	@Test
	void corzSpecificSignalsHaveBoundedWeights() {
		assertEquals(21, SusChunkFinderFeature.scoreForAdditionalSignals(1, 1, 1));
		assertEquals(64, SusChunkFinderFeature.scoreForAdditionalSignals(100, 100, 100));
	}

	@Test
	void aCandidateMustHaveASignalAndReachTheThreshold() {
		assertFalse(SusChunkFinderFeature.isCandidate(20, 0, 1));
		assertFalse(SusChunkFinderFeature.isCandidate(41, 1, 1));
		assertTrue(SusChunkFinderFeature.isCandidate(42, 1, 1));
	}

	@Test
	void usesDistinctColorsForIncreasingEvidence() {
		assertTrue(SusChunkFinderFeature.colorForScore(7) != SusChunkFinderFeature.colorForScore(5));
		assertTrue(SusChunkFinderFeature.colorForScore(12) != SusChunkFinderFeature.colorForScore(7));
		assertTrue(SusChunkFinderFeature.colorForScore(18) != SusChunkFinderFeature.colorForScore(12));
	}

	@Test
	void colorBandsProgressFromGreenToRedAsEvidenceGetsStronger() {
		assertEquals(0xFF61D477, SusChunkFinderFeature.colorForScore(5));
		assertEquals(0xFFFFD34D, SusChunkFinderFeature.colorForScore(7));
		assertEquals(0xFFFF8C42, SusChunkFinderFeature.colorForScore(12));
		assertEquals(0xFFFF4A4A, SusChunkFinderFeature.colorForScore(18));
	}
}
