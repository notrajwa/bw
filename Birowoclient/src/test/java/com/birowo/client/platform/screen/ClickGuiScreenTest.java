package com.birowo.client.platform.screen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.birowo.client.core.gui.GuiTheme;

final class ClickGuiScreenTest {
	@Test
	void categoryPanelExpandsToFitLongFeatureNames() {
		int requiredWidth = 160;

		assertEquals(requiredWidth, ClickGuiScreen.categoryPanelWidth(requiredWidth, 500));
	}

	@Test
	void categoryPanelWidthIsLimitedByTheScreen() {
		assertEquals(100, ClickGuiScreen.categoryPanelWidth(160, 100));
	}

	@Test
	void categoryPanelKeepsItsDefaultWidthForShortFeatureNames() {
		assertEquals(GuiTheme.PANEL_WIDTH, ClickGuiScreen.categoryPanelWidth(80, 500));
	}
}
