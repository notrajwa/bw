package com.birowo.client.platform.combat;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.text.MutableText;
import net.minecraft.text.OrderedText;
import net.minecraft.text.PlainTextContent;
import net.minecraft.text.Style;
import net.minecraft.text.StringVisitable;
import net.minecraft.text.Text;
import net.minecraft.text.TextContent;
import net.minecraft.text.TranslatableTextContent;

public final class NameProtectController {
	private static final Map<String, Integer> hiddenPlayerIds = new LinkedHashMap<>();
	private static volatile State state = new State(false, Map.of(), List.of(), null);

	private NameProtectController() {
	}

	public static void configure(boolean enabled, String username, String alias, boolean hideOthers,
			boolean hideFriends, String friendNames) {
		String safeUsername = username == null ? "" : username.trim();
		List<String> friends = parseFriends(friendNames);
		if (!enabled) {
			state = new State(false, Map.of(), List.copyOf(friends), null);
			return;
		}
		String safeAlias = alias == null || alias.isBlank() ? "You" : alias;
		LinkedHashMap<String, String> next = new LinkedHashMap<>();
		if (!safeUsername.isEmpty()) {
			next.put(safeUsername.toLowerCase(Locale.ROOT), safeAlias);
		}

		if (enabled && hideFriends) {
			for (int friendIndex = 0; friendIndex < friends.size(); friendIndex++) {
				String friend = friends.get(friendIndex);
				if (!friend.equalsIgnoreCase(safeUsername)) {
					addReplacement(next, friend, "Friend" + (friendIndex + 1));
				}
			}
		}

		if (enabled && hideOthers) {
			for (String playerName : onlinePlayers()) {
				if (playerName.equalsIgnoreCase(safeUsername) || containsIgnoreCase(friends, playerName)) {
					continue;
				}
				if (!isPlayerName(playerName)) {
					continue;
				}
				String playerKey = playerName.toLowerCase(Locale.ROOT);
				Integer index = hiddenPlayerIds.get(playerKey);
				if (index == null) {
					if (hiddenPlayerIds.size() >= 4096) {
						hiddenPlayerIds.clear();
					}
					index = hiddenPlayerIds.size() + 1;
					hiddenPlayerIds.put(playerKey, index);
				}
				addReplacement(next, playerName, "Player" + index);
			}
		}
		Map<String, String> immutableReplacements = Collections.unmodifiableMap(new LinkedHashMap<>(next));
		Pattern pattern = immutableReplacements.isEmpty() ? null : Pattern.compile(
				"(?<![A-Za-z0-9_])(?:" + immutableReplacements.keySet().stream()
						.sorted((first, second) -> Integer.compare(second.length(), first.length()))
						.map(Pattern::quote).collect(java.util.stream.Collectors.joining("|"))
						+ ")(?![A-Za-z0-9_])",
				Pattern.CASE_INSENSITIVE);
		state = new State(enabled, immutableReplacements, List.copyOf(friends), pattern);
	}

	private static void addReplacement(Map<String, String> replacements, String name, String replacement) {
		if (isPlayerName(name)) {
			replacements.putIfAbsent(name.toLowerCase(Locale.ROOT), replacement);
		}
	}

	private static boolean isPlayerName(String name) {
		if (name == null || name.length() < 3 || name.length() > 16) {
			return false;
		}
		for (int index = 0; index < name.length(); index++) {
			char character = name.charAt(index);
			if (!(character >= 'a' && character <= 'z'
					|| character >= 'A' && character <= 'Z'
					|| character >= '0' && character <= '9'
					|| character == '_')) {
				return false;
			}
		}
		return true;
	}

	public static String replaceString(String text) {
		State current = state;
		if (!current.enabled || current.pattern == null || text == null || text.isEmpty()) {
			return text;
		}
		Matcher matcher = current.pattern.matcher(text);
		if (!matcher.find()) {
			return text;
		}
		StringBuffer result = new StringBuffer();
		do {
			String replacement = current.replacements.get(matcher.group().toLowerCase(Locale.ROOT));
			matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
		} while (matcher.find());
		matcher.appendTail(result);
		return result.toString();
	}

	public static Text replaceText(Text original) {
		if (!state.enabled || original == null || state.replacements.isEmpty()) {
			return original;
		}
		return replaceText(original, state);
	}

	public static OrderedText replaceOrderedText(OrderedText original) {
		State current = state;
		if (!current.enabled || original == null || current.pattern == null) {
			return original;
		}
		StringBuilder content = new StringBuilder();
		List<StyleRun> runs = new ArrayList<>();
		original.accept((index, style, codePoint) -> {
			int start = content.length();
			content.appendCodePoint(codePoint);
			int end = content.length();
			if (!runs.isEmpty() && runs.getLast().style.equals(style)) {
				runs.getLast().end = end;
			} else {
				runs.add(new StyleRun(end, style));
			}
			return true;
		});

		Matcher matcher = current.pattern.matcher(content);
		if (!matcher.find()) {
			return original;
		}
		MutableText result = Text.empty();
		int cursor = 0;
		do {
			appendStyledRange(result, content, runs, cursor, matcher.start());
			String replacement = current.replacements.get(matcher.group().toLowerCase(Locale.ROOT));
			result.append(Text.literal(replacement).setStyle(styleAt(runs, matcher.start())));
			cursor = matcher.end();
		} while (matcher.find());
		appendStyledRange(result, content, runs, cursor, content.length());
		return result.asOrderedText();
	}

	public static StringVisitable replaceVisitable(StringVisitable original) {
		return original instanceof Text text ? replaceText(text) : original;
	}

	public static Text replacePlayerName(Object player, Text original) {
		return state.enabled ? replaceText(original) : original;
	}

	public static boolean isFriendName(String name) {
		return name != null && containsIgnoreCase(state.friends, name);
	}

	private static void appendStyledRange(MutableText result, StringBuilder content, List<StyleRun> runs,
			int start, int end) {
		int runIndex = 0;
		int index = start;
		while (index < end) {
			while (runIndex + 1 < runs.size() && runs.get(runIndex).end <= index) {
				runIndex++;
			}
			StyleRun run = runs.get(runIndex);
			int segmentEnd = Math.min(end, run.end);
			result.append(Text.literal(content.substring(index, segmentEnd)).setStyle(run.style));
			index = segmentEnd;
		}
	}

	private static Style styleAt(List<StyleRun> runs, int index) {
		for (StyleRun run : runs) {
			if (index < run.end) {
				return run.style;
			}
		}
		return Style.EMPTY;
	}

	private static List<String> onlinePlayers() {
		MinecraftClient client = MinecraftClient.getInstance();
		LinkedHashMap<String, String> names = new LinkedHashMap<>();
		if (client != null && client.getNetworkHandler() != null) {
			for (PlayerListEntry entry : client.getNetworkHandler().getPlayerList()) {
				if (entry != null && entry.getProfile() != null) {
					addName(names, entry.getProfile().name());
				}

			}
		}
		if (client != null && client.world != null) {
			for (AbstractClientPlayerEntity player : client.world.getPlayers()) {
				if (player != null && player.getGameProfile() != null) {
					addName(names, player.getGameProfile().name());
				}
			}
		}
		return new ArrayList<>(names.values());
	}

	private static Text replaceText(Text original, State current) {
		TextContent content = original.getContent();
		TextContent replacedContent = replaceContent(content, current);
		List<Text> siblings = original.getSiblings();
		List<Text> replacedSiblings = null;
		for (int index = 0; index < siblings.size(); index++) {
			Text sibling = siblings.get(index);
			Text replaced = replaceText(sibling, current);
			if (replaced != sibling && replacedSiblings == null) {
				replacedSiblings = new ArrayList<>(siblings);
			}
			if (replacedSiblings != null) {
				replacedSiblings.set(index, replaced);
			}
		}
		if (replacedContent == content && replacedSiblings == null) {
			return original;
		}
		MutableText result = MutableText.of(replacedContent).setStyle(original.getStyle());
		for (Text sibling : replacedSiblings == null ? siblings : replacedSiblings) {
			result.append(sibling);
		}
		return result;
	}

	private static TextContent replaceContent(TextContent content, State current) {
		if (content instanceof PlainTextContent plain) {
			String original = plain.string();
			String replaced = replaceString(original, current);
			return replaced.equals(original) ? content : PlainTextContent.of(replaced);
		}
		if (content instanceof TranslatableTextContent translatable) {
			Object[] arguments = translatable.getArgs();
			if (arguments == null || arguments.length == 0) {
				return content;
			}
			Object[] replacedArguments = null;
			for (int index = 0; index < arguments.length; index++) {
				Object argument = arguments[index];
				Object replaced = argument;
				if (argument instanceof Text text) {
					replaced = replaceText(text, current);
				} else if (argument instanceof String string) {
					replaced = replaceString(string, current);
				}
				if (replaced != argument) {
					if (replacedArguments == null) {
						replacedArguments = arguments.clone();
					}
					replacedArguments[index] = replaced;
				}
			}
			return replacedArguments == null ? content
					: new TranslatableTextContent(translatable.getKey(), translatable.getFallback(),
							replacedArguments);
		}
		return content;
	}

	private static String replaceString(String text, State current) {
		if (!current.enabled || current.pattern == null || text == null || text.isEmpty()) {
			return text;
		}
		Matcher matcher = current.pattern.matcher(text);
		if (!matcher.find()) {
			return text;
		}
		StringBuffer result = new StringBuffer();
		do {
			String replacement = current.replacements.get(matcher.group().toLowerCase(Locale.ROOT));
			matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
		} while (matcher.find());
		matcher.appendTail(result);
		return result.toString();
	}

	private static void addName(Map<String, String> names, String name) {
		if (name != null && !name.isBlank()) {
			names.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
		}
	}

	private static List<String> parseFriends(String names) {
		if (names == null || names.isBlank()) {
			return List.of();
		}
		LinkedHashMap<String, String> unique = new LinkedHashMap<>();
		for (String name : names.split(",")) {
			String trimmed = name.trim();
			if (!trimmed.isEmpty()) {
				unique.putIfAbsent(trimmed.toLowerCase(Locale.ROOT), trimmed);
			}
		}
		return List.copyOf(unique.values());
	}

	private static boolean containsIgnoreCase(List<String> names, String name) {
		return names.stream().anyMatch(value -> value.equalsIgnoreCase(name));
	}

	private record State(boolean enabled, Map<String, String> replacements, List<String> friends,
			Pattern pattern) {
	}

	private static final class StyleRun {
		private int end;
		private final Style style;

		private StyleRun(int end, Style style) {
			this.end = end;
			this.style = style;
		}
	}
}