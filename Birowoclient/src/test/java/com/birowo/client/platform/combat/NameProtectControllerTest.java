package com.birowo.client.platform.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;
import net.minecraft.util.Formatting;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class NameProtectControllerTest {
	@AfterEach
	void disableNameProtect() {
		NameProtectController.configure(false, "", "You", false, false, "");
	}

	@Test
	void replacesLocalAndFriendNamesWithoutChangingLargerWords() {
		NameProtectController.configure(true, "LocalUser", "Alias", false, true, "Alice");

		assertEquals("Alias met Friend1, but not LocalUserX or Alice2",
				NameProtectController.replaceString("LocalUser met alice, but not LocalUserX or Alice2"));
	}

	@Test
	void disabledNameProtectLeavesTextUnchanged() {
		NameProtectController.configure(false, "LocalUser", "Alias", false, true, "Alice");

		assertEquals("LocalUser met Alice", NameProtectController.replaceString("LocalUser met Alice"));
	}

	@Test
	void onlyMasksWholeAsciiNamesAndKeepsCorzFriendNumbers() {
		NameProtectController.configure(true, "LocalUser", "Alias", false, true,
				"LocalUser,Al,A_l,Alice");

		assertEquals("Alias, Friend4, A_l2, and Al",
				NameProtectController.replaceString("LocalUser, alice, A_l2, and Al"));
	}

	@Test
	void recursivelyReplacesTextComponentsWithoutDroppingTheirStyles() {
		NameProtectController.configure(true, "LocalUser", "Alias", false, true, "Alice");
		Text original = Text.literal("Alice").formatted(Formatting.RED)
				.append(Text.literal(" met "))
				.append(Text.literal("LocalUser").formatted(Formatting.BLUE));

		Text replaced = NameProtectController.replaceText(original);

		assertEquals("Friend1 met Alias", replaced.getString());
		assertEquals(original.getStyle(), replaced.getStyle());
		assertEquals(original.getSiblings().get(1).getStyle(), replaced.getSiblings().get(1).getStyle());
	}

	@Test
	void blankAliasFallsBackToYou() {
		NameProtectController.configure(true, "LocalUser", " ", false, false, "");

		assertEquals("You", NameProtectController.replaceString("LocalUser"));
	}

	@Test
	void masksTextAndStringArgumentsInTranslatableComponents() {
		NameProtectController.configure(true, "LocalUser", "Alias", false, true, "Alice");
		Text original = Text.translatable("test.nameprotect", "Alice", Text.literal("LocalUser"));

		Text replaced = NameProtectController.replaceText(original);

		assertEquals("Friend1", ((TranslatableTextContent) replaced.getContent()).getArgs()[0]);
		assertEquals("Alias", ((Text) ((TranslatableTextContent) replaced.getContent()).getArgs()[1]).getString());
	}
}