package com.birowo.client.features.combat;

import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.input.CharInput;
import net.minecraft.client.input.KeyInput;
import net.minecraft.entity.player.PlayerEntity;

final class TotemInventoryScreen extends InventoryScreen {
	TotemInventoryScreen(PlayerEntity player) {
		super(player);
	}

	@Override
	public boolean keyPressed(KeyInput input) {
		return true;
	}

	@Override
	public boolean charTyped(CharInput input) {
		return true;
	}

	@Override
	public boolean mouseClicked(Click click, boolean doubleClick) {
		return true;
	}

	@Override
	public boolean mouseReleased(Click click) {
		return true;
	}

	@Override
	public boolean mouseDragged(Click click, double deltaX, double deltaY) {
		return true;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
		return true;
	}
}
