package com.birowo.client.features.combat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Random;

import net.minecraft.entity.player.PlayerInventory;

final class AutoInventoryTotemDelay {
	private int lastDelayTicks = -1;
	private final Random random;
	private final Deque<Integer> recentDelays = new ArrayDeque<>();

	AutoInventoryTotemDelay(Random random) {
		this.random = random;
	}

	int pickVariedDelay(int minimumTicks, int maximumTicks) {
		int minimum = Math.max(1, Math.min(minimumTicks, maximumTicks));
		int maximum = Math.max(minimum, Math.max(minimumTicks, maximumTicks));
		if (lastDelayTicks < 0) {
			return minimum + random.nextInt(maximum - minimum + 1);
		}

		ArrayList<Integer> candidates = new ArrayList<>();
		for (int ticks = minimum; ticks <= maximum; ticks++) {
			if (Math.abs(ticks - lastDelayTicks) >= 2) {
				candidates.add(ticks);
			}
		}
		if (candidates.isEmpty()) {
			return Math.abs(minimum - lastDelayTicks) >= Math.abs(maximum - lastDelayTicks)
					? minimum : maximum;
		}

		int secondLast = getSecondLastDelay();
		if (candidates.size() > 1 && candidates.contains(secondLast) && random.nextDouble() < 0.85D) {
			candidates.remove(Integer.valueOf(secondLast));
		}
		int leastRecentCount = Integer.MAX_VALUE;
		for (int ticks : candidates) {
			leastRecentCount = Math.min(leastRecentCount, countRecentOccurrences(ticks));
		}
		ArrayList<Integer> leastUsed = new ArrayList<>();
		for (int ticks : candidates) {
			if (countRecentOccurrences(ticks) == leastRecentCount) {
				leastUsed.add(ticks);
			}
		}
		return leastUsed.get(random.nextInt(leastUsed.size()));
	}

	void recordDelay(int ticks) {
		lastDelayTicks = Math.max(0, ticks);
		recentDelays.addLast(lastDelayTicks);
		while (recentDelays.size() > 10) {
			recentDelays.removeFirst();
		}
	}

	int minimumExtraTicks() {
		return lastDelayTicks == 0 ? 1 : 0;
	}

	void reset() {
		lastDelayTicks = -1;
		recentDelays.clear();
	}

	private int countRecentOccurrences(int ticks) {
		int count = 0;
		for (int recent : recentDelays) {
			if (recent == ticks) {
				count++;
			}
		}
		return count;
	}

	private int getSecondLastDelay() {
		if (recentDelays.size() < 2) {
			return -1;
		}
		int secondLast = -1;
		int last = -1;
		for (int value : recentDelays) {
			secondLast = last;
			last = value;
		}
		return secondLast;
	}

	static int minimumReactionTicks(int minimumMs) {
		int clamped = Math.max(20, Math.min(500, minimumMs));
		return Math.max(1, (clamped + 49) / 50);
	}

	static int maximumReactionTicks(int maximumMs, int minimumTicks) {
		int clamped = Math.max(60, Math.min(900, maximumMs));
		return Math.max(minimumTicks + 3, (clamped + 25) / 50);
	}

	static int toHandlerSlot(int inventorySlot) {
		return inventorySlot >= 0 && inventorySlot < PlayerInventory.HOTBAR_SIZE
				? 36 + inventorySlot : inventorySlot;
	}

	static boolean hasHealthDropped(float currentHealth, float previousHealth) {
		return currentHealth <= previousHealth - 1.0F;
	}
}
