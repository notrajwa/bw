package com.birowo.client.features.render;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.block.entity.EnderChestBlockEntity;
import net.minecraft.block.entity.HopperBlockEntity;
import net.minecraft.block.entity.MobSpawnerBlockEntity;
import net.minecraft.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.block.entity.TrialSpawnerBlockEntity;
import net.minecraft.block.entity.VaultBlockEntity;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.ChunkSection;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

import com.birowo.client.core.config.ConfigValue;
import com.birowo.client.core.config.ConfigValues;
import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;
import com.birowo.client.core.util.ScreenProjection;
import com.birowo.client.platform.render.CameraView;
import com.birowo.client.platform.render.HudRenderable;
import com.birowo.client.platform.render.ShapeRenderer;
import com.birowo.client.platform.render.ViewProjection;
import com.birowo.client.platform.render.WorldLayers;
import com.birowo.client.platform.render.WorldRenderable;
import com.corz.client.utils.LightPacketCache;

/**
 * Marks loaded chunks with underground structures that resemble bases, stashes, farms or machines.
 */
public final class ChunkFinderFeature extends Feature implements WorldRenderable, HudRenderable {
	private static final long SCAN_BUDGET_NANOS = 2_000_000L;
	private static final long SCAN_REFRESH_MS = 2_000L;
	private static final int MAX_VISIBLE_FINDS = 32;

	private final ConfigValue<Integer> scanRadius = setting(ConfigValues.ofInt("scan_radius", 8, 1, 32));
	private final ConfigValue<Integer> sensitivity = setting(ConfigValues.ofInt("sensitivity", 5, 1, 10));
	private final ConfigValue<Boolean> playerBases = setting(ConfigValues.ofBoolean("player_bases", true));
	private final ConfigValue<Boolean> trialChambers = setting(ConfigValues.ofBoolean("trial_chambers", true));
	private final ConfigValue<Boolean> spawners = setting(ConfigValues.ofBoolean("spawners", true));
	private final ConfigValue<Boolean> storage = setting(ConfigValues.ofBoolean("storage", true));
	private final ConfigValue<Boolean> farms = setting(ConfigValues.ofBoolean("farms", true));
	private final ConfigValue<Boolean> redstone = setting(ConfigValues.ofBoolean("redstone", true));
	private final ConfigValue<Boolean> tracers = setting(ConfigValues.ofBoolean("tracers", true));
	private final ConfigValue<Boolean> beams = setting(ConfigValues.ofBoolean("beams", true));
	private final ConfigValue<Boolean> labels = setting(ConfigValues.ofBoolean("labels", true));
	private final ConfigValue<Boolean> notifications = setting(ConfigValues.ofBoolean("notifications", true));
	private final ConfigValue<Boolean> soundPing = setting(ConfigValues.ofBoolean("sound_ping", false));

	private final Map<Long, Finding> findings = new HashMap<>();
	private ClientWorld world;
	private List<ChunkPos> pending = List.of();
	private int pendingIndex;
	private ScanCursor scan;
	private long lastScanAt;
	private long alertUntil;
	private String alertText = "";

	public ChunkFinderFeature() {
		super("chunkfinder", "ChunkFinder",
				"Corz-style scan categories for underground bases, stashes, farms, spawners and redstone in loaded chunks.",
				FeatureCategory.RENDER);
	}

	@Override
	protected void onEnable() {
		reset();
		world = null;
	}

	@Override
	protected void onDisable() {
		reset();
		world = null;
	}

	@Override
	public void onTick() {
		MinecraftClient client = MinecraftClient.getInstance();
		LightPacketCache.INSTANCE.processPendingLight();
		if (client.player == null || client.world == null) {
			reset();
			world = null;
			return;
		}
		if (client.world != world) {
			reset();
			world = client.world;
		}

		removeUnloaded(client.world);
		long now = System.currentTimeMillis();
		if (pending.isEmpty() && scan == null && now - lastScanAt >= SCAN_REFRESH_MS) {
			pending = collectLoadedChunks(client);
			pendingIndex = 0;
			lastScanAt = now;
		}

		long deadline = System.nanoTime() + SCAN_BUDGET_NANOS;
		int started = 0;
		int completed = 0;
		while (System.nanoTime() < deadline && started < 2 && completed < 2) {
			if (scan == null) {
				if (pendingIndex >= pending.size()) {
					break;
				}
				ChunkPos pos = pending.get(pendingIndex++);
				WorldChunk chunk = getLoadedChunk(client, pos);
				if (chunk == null) {
					continue;
				}
				scan = new ScanCursor(chunk);
				started++;
			}

			WorldChunk current = getLoadedChunk(client, scan.chunk.getPos());
			if (current != scan.chunk) {
				scan = null;
				continue;
			}
			if (!scan.advance(deadline)) {
				break;
			}

			long key = scan.chunk.getPos().toLong();
			Finding finding = scan.finish(sensitivity.value(), playerBases.value(), trialChambers.value(),
					spawners.value(), storage.value(), farms.value(), redstone.value());
			scan = null;
			completed++;
			if (finding == null || !isEnabled(finding.kind())) {
				findings.remove(key);
				continue;
			}
			Finding previous = findings.put(key, finding);
			if (notifications.value() && previous == null) {
				alertText = finding.label() + " at " + ChunkPos.getPackedX(key) + ", " + ChunkPos.getPackedZ(key);
				alertUntil = now + 3_000L;
				if (soundPing.value()) {
					client.player.playSound(SoundEvents.BLOCK_NOTE_BLOCK_BELL.value(), 0.7F, 1.4F);
				}
			}
		}

		if (scan == null && pendingIndex >= pending.size()) {
			pending = List.of();
			pendingIndex = 0;
		}
	}

	@Override
	public void onWorldRender(WorldRenderContext context) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.world == null || findings.isEmpty()) {
			return;
		}
		Camera camera = client.gameRenderer.getCamera();
		Vec3d eye = camera.getCameraPos();
		MatrixStack.Entry entry = context.matrices().peek();
		VertexConsumer lines = context.consumers().getBuffer(WorldLayers.linesNoDepth());
		VertexConsumer fills = context.consumers().getBuffer(WorldLayers.filledBoxNoDepth());
		for (Map.Entry<Long, Finding> entryFinding : visibleFindings(client)) {
			int chunkX = ChunkPos.getPackedX(entryFinding.getKey());
			int chunkZ = ChunkPos.getPackedZ(entryFinding.getKey());
			Finding finding = entryFinding.getValue();
			double minX = (chunkX << 4) - eye.x;
			double minZ = (chunkZ << 4) - eye.z;
			double minY = finding.minY() - eye.y;
			double maxX = minX + 16.0D;
			double maxZ = minZ + 16.0D;
			double maxY = Math.max(finding.maxY() + 1.0D, finding.minY() + 2.0D) - eye.y;
			int color = colorForKind(finding.kind());
			ShapeRenderer.drawBoxFill(fills, entry, minX, minY, minZ, maxX, maxY, maxZ,
					withAlpha(color, 36), withAlpha(color, 36));
			ShapeRenderer.drawBoxEdges(lines, entry, minX, minY, minZ, maxX, maxY, maxZ,
					withAlpha(color, 220), 1.5F);
			if (beams.value()) {
				double centerX = minX + 8.0D;
				double centerZ = minZ + 8.0D;
				ShapeRenderer.drawSegment(lines, entry, centerX, maxY, centerZ, centerX,
						maxY + 48.0D, centerZ, withAlpha(color, 190), 1.2F);
			}
			if (tracers.value()) {
				Vec3d target = new Vec3d((chunkX << 4) + 8.0D, finding.minY(), (chunkZ << 4) + 8.0D);
				Vec3d start = CameraView.start(camera, target);
				if (start != null) {
					ShapeRenderer.drawSegment(lines, entry, start.x - eye.x, start.y - eye.y, start.z - eye.z,
							target.x - eye.x, target.y - eye.y, target.z - eye.z, withAlpha(color, 210), 1.5F);
				}
			}
		}
	}

	@Override
	public void onHudRender(DrawContext context, RenderTickCounter tickCounter) {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.world == null) {
			return;
		}
		int width = context.getScaledWindowWidth();
		int height = context.getScaledWindowHeight();
		if (labels.value()) {
			for (Map.Entry<Long, Finding> entry : visibleFindings(client)) {
				int chunkX = ChunkPos.getPackedX(entry.getKey());
				int chunkZ = ChunkPos.getPackedZ(entry.getKey());
				Finding finding = entry.getValue();
				String label = finding.label() + " " + chunkX + "," + chunkZ + " | " + finding.score();
				Vec3d point = new Vec3d((chunkX << 4) + 8.0D, finding.minY(), (chunkZ << 4) + 8.0D);
				ScreenProjection.ScreenPoint projected = ViewProjection.project(client, point, width, height);
				if (projected != null) {
					context.drawText(client.textRenderer, label,
							(int) projected.x() - client.textRenderer.getWidth(label) / 2,
							(int) projected.y() - client.textRenderer.fontHeight / 2,
							colorForKind(finding.kind()), true);
				}
			}
		}
		if (notifications.value() && System.currentTimeMillis() <= alertUntil) {
			Text message = Text.literal(alertText);
			int textWidth = client.textRenderer.getWidth(message);
			int x = (width - textWidth) / 2;
			context.fill(x - 8, 24, x + textWidth + 8, 44, 0xD0000000);
			context.drawText(client.textRenderer, message, x, 30, 0xFFFFFFFF, true);
		}
	}

	private static WorldChunk getLoadedChunk(MinecraftClient client, ChunkPos pos) {
		return client.world.getChunkManager().getChunk(pos.x, pos.z, ChunkStatus.FULL, false)
				instanceof WorldChunk chunk ? chunk : null;
	}

	private List<ChunkPos> collectLoadedChunks(MinecraftClient client) {
		ChunkPos center = client.player.getChunkPos();
		int radius = Math.min(scanRadius.value(), client.options.getViewDistance().getValue() + 2);
		List<ChunkPos> chunks = new ArrayList<>();
		for (int x = center.x - radius; x <= center.x + radius; x++) {
			for (int z = center.z - radius; z <= center.z + radius; z++) {
				if (client.world.isChunkLoaded(x, z)) {
					chunks.add(new ChunkPos(x, z));
				}
			}
		}
		chunks.sort(Comparator.comparingLong(pos -> distanceSquared(pos, center)));
		return chunks;
	}

	private static long distanceSquared(ChunkPos first, ChunkPos second) {
		long dx = (long) first.x - second.x;
		long dz = (long) first.z - second.z;
		return dx * dx + dz * dz;
	}

	private List<Map.Entry<Long, Finding>> visibleFindings(MinecraftClient client) {
		ChunkPos center = client.player.getChunkPos();
		List<Map.Entry<Long, Finding>> visible = findings.entrySet().stream()
				.filter(entry -> client.world.isChunkLoaded(ChunkPos.getPackedX(entry.getKey()),
						ChunkPos.getPackedZ(entry.getKey())))
				.sorted(Comparator.<Map.Entry<Long, Finding>>comparingInt(entry -> entry.getValue().score())
						.reversed().thenComparingLong(entry -> distanceSquared(
								new ChunkPos(ChunkPos.getPackedX(entry.getKey()), ChunkPos.getPackedZ(entry.getKey())),
								center)))
				.limit(MAX_VISIBLE_FINDS).toList();
		return visible;
	}

	private void removeUnloaded(ClientWorld currentWorld) {
		findings.keySet().removeIf(key -> !currentWorld.isChunkLoaded(
				ChunkPos.getPackedX(key), ChunkPos.getPackedZ(key)));
	}

	private boolean isEnabled(Kind kind) {
		return switch (kind) {
			case PLAYER_BASE -> playerBases.value();
			case TRIAL_CHAMBER -> trialChambers.value();
			case DUNGEON -> spawners.value();
			case STORAGE -> storage.value();
			case FARM -> farms.value();
			case REDSTONE -> redstone.value();
		};
	}

	private static int colorForKind(Kind kind) {
		return switch (kind) {
			case PLAYER_BASE -> 0xFFFF5454;
			case TRIAL_CHAMBER -> 0xFFB36BFF;
			case DUNGEON -> 0xFFFFA33C;
			case STORAGE -> 0xFFFFD34D;
			case FARM -> 0xFF61D477;
			case REDSTONE -> 0xFF54C8FF;
		};
	}

	private static int withAlpha(int color, int alpha) {
		return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0x00FFFFFF);
	}

	private void reset() {
		findings.clear();
		pending = List.of();
		pendingIndex = 0;
		scan = null;
		lastScanAt = 0L;
		alertUntil = 0L;
		alertText = "";
	}

	static int scoreForCounts(int containers, int utility, int redstoneBlocks, int farmBlocks,
			int spawners, int trialBlocks) {
		return Math.min(containers, 16) * 3 + Math.min(utility, 8) * 2
				+ Math.min(redstoneBlocks, 20) + Math.min(farmBlocks, 12) * 2
				+ Math.min(spawners, 3) * 12 + Math.min(trialBlocks, 4) * 10;
	}

	static int threshold(int sensitivity) {
		return Math.max(5, 25 + (5 - Math.max(1, Math.min(10, sensitivity))) * 4);
	}

	static Kind classifyCounts(int containers, int utility, int redstoneBlocks, int farmBlocks,
			int spawners, int trialBlocks, int sensitivity) {
		return classifyCounts(containers, utility, redstoneBlocks, farmBlocks, spawners, trialBlocks,
				sensitivity, true, true, true, true, true, true);
	}

	private static Kind classifyCounts(int containers, int utility, int redstoneBlocks, int farmBlocks,
			int spawners, int trialBlocks, int sensitivity, boolean playerBases, boolean trialChambers,
			boolean spawnersEnabled, boolean storageEnabled, boolean farmsEnabled, boolean redstoneEnabled) {
		int score = scoreForCounts(containers, utility, redstoneBlocks, farmBlocks, spawners, trialBlocks);
		if (trialChambers && trialBlocks > 0 && score >= 10) {
			return Kind.TRIAL_CHAMBER;
		}
		if (spawnersEnabled && spawners > 0 && score >= 12) {
			return Kind.DUNGEON;
		}
		if (storageEnabled && containers >= 4 && score >= threshold(sensitivity)) {
			return Kind.STORAGE;
		}
		if (playerBases && containers >= 2 && utility > 0 && score >= threshold(sensitivity)) {
			return Kind.PLAYER_BASE;
		}
		if (farmsEnabled && farmBlocks >= 6 && score >= threshold(sensitivity)) {
			return Kind.FARM;
		}
		if (redstoneEnabled && redstoneBlocks >= 8 && utility > 0 && score >= threshold(sensitivity)) {
			return Kind.REDSTONE;
		}
		return null;
	}

	enum Kind {
		PLAYER_BASE("Player Base"),
		TRIAL_CHAMBER("Trial Chamber"),
		DUNGEON("Spawner"),
		STORAGE("Storage"),
		FARM("Farm"),
		REDSTONE("Redstone");

		private final String label;

		Kind(String label) {
			this.label = label;
		}
	}

	private record Finding(Kind kind, int score, int minY, int maxY) {
		private String label() {
			return kind.label;
		}
	}

	private static final class ScanCursor {
		private final WorldChunk chunk;
		private final ChunkSection[] sections;
		private final int bottomY;
		private int sectionIndex;
		private int blockIndex;
		private int minY = Integer.MAX_VALUE;
		private int maxY = Integer.MIN_VALUE;
		private int containers;
		private int utility;
		private int redstoneBlocks;
		private int farmBlocks;
		private int spawners;
		private int trialBlocks;

		private ScanCursor(WorldChunk chunk) {
			this.chunk = chunk;
			this.sections = chunk.getSectionArray();
			this.bottomY = chunk.getBottomY();
			countSpecialBlockEntities(chunk);
		}

		private boolean advance(long deadline) {
			while (sectionIndex < sections.length) {
				ChunkSection section = sections[sectionIndex];
				if (section == null || section.isEmpty()) {
					sectionIndex++;
					blockIndex = 0;
					continue;
				}
				int baseY = bottomY + (sectionIndex << 4);
				while (blockIndex < 4096) {
					if ((blockIndex & 255) == 0 && System.nanoTime() >= deadline) {
						return false;
					}
					int index = blockIndex++;
					int y = baseY + (index >>> 8);
					if (y < -64 || y > -30) {
						continue;
					}
					int localX = index & 15;
					int localZ = index >>> 4 & 15;
					BlockState state = section.getBlockState(localX, index >>> 8, localZ);
					countBlock(state, y);
				}
				sectionIndex++;
				blockIndex = 0;
			}
			return true;
		}

		private void countSpecialBlockEntities(WorldChunk worldChunk) {
			for (BlockEntity entity : worldChunk.getBlockEntities().values()) {
				int y = entity.getPos().getY();
				if (y < -64 || y > -30) {
					continue;
				}
				if (entity instanceof ChestBlockEntity || entity instanceof BarrelBlockEntity
						|| entity instanceof EnderChestBlockEntity || entity instanceof HopperBlockEntity
						|| entity instanceof ShulkerBoxBlockEntity) {
					containers++;
					minY = Math.min(minY, y);
					maxY = Math.max(maxY, y);
				} else if (entity instanceof MobSpawnerBlockEntity) {
					spawners++;
					minY = Math.min(minY, y);
					maxY = Math.max(maxY, y);
				} else if (entity instanceof TrialSpawnerBlockEntity || entity instanceof VaultBlockEntity) {
					trialBlocks++;
					minY = Math.min(minY, y);
					maxY = Math.max(maxY, y);
				}
			}
		}

		private void countBlock(BlockState state, int y) {
			boolean evidence = false;
			if (isUtility(state)) {
				utility++;
				evidence = true;
			}
			if (isRedstone(state)) {
				redstoneBlocks++;
				evidence = true;
			}
			if (isFarmBlock(state)) {
				farmBlocks++;
				evidence = true;
			}
			if (evidence) {
				minY = Math.min(minY, y);
				maxY = Math.max(maxY, y);
			}
		}

		private static boolean isUtility(BlockState state) {
			return state.isOf(Blocks.ENCHANTING_TABLE) || state.isOf(Blocks.BREWING_STAND)
					|| state.isOf(Blocks.BEACON) || state.isOf(Blocks.ANVIL)
					|| state.isOf(Blocks.CHIPPED_ANVIL) || state.isOf(Blocks.DAMAGED_ANVIL)
					|| state.isOf(Blocks.FURNACE) || state.isOf(Blocks.BLAST_FURNACE)
					|| state.isOf(Blocks.SMOKER) || state.isIn(BlockTags.BEDS);
		}

		private static boolean isRedstone(BlockState state) {
			return state.isOf(Blocks.REDSTONE_WIRE) || state.isOf(Blocks.REPEATER)
					|| state.isOf(Blocks.COMPARATOR) || state.isOf(Blocks.PISTON)
					|| state.isOf(Blocks.STICKY_PISTON) || state.isOf(Blocks.OBSERVER)
					|| state.isOf(Blocks.REDSTONE_TORCH) || state.isOf(Blocks.DISPENSER)
					|| state.isOf(Blocks.DROPPER);
		}

		private static boolean isFarmBlock(BlockState state) {
			return state.isOf(Blocks.WHEAT) || state.isOf(Blocks.CARROTS)
					|| state.isOf(Blocks.POTATOES) || state.isOf(Blocks.BEETROOTS)
					|| state.isOf(Blocks.NETHER_WART) || state.isOf(Blocks.MELON)
					|| state.isOf(Blocks.PUMPKIN) || state.isOf(Blocks.SUGAR_CANE);
		}

		private Finding finish(int sensitivity, boolean playerBasesEnabled, boolean trialChambersEnabled,
				boolean spawnersEnabled, boolean storageEnabled, boolean farmsEnabled, boolean redstoneEnabled) {
			int score = scoreForCounts(containers, utility, redstoneBlocks, farmBlocks, spawners, trialBlocks);
			Kind kind = classifyCounts(containers, utility, redstoneBlocks, farmBlocks, spawners,
					trialBlocks, sensitivity, playerBasesEnabled, trialChambersEnabled, spawnersEnabled,
					storageEnabled, farmsEnabled, redstoneEnabled);
			if (kind == null) {
				return null;
			}
			return new Finding(kind, score, minY == Integer.MAX_VALUE ? -64 : minY,
					maxY == Integer.MIN_VALUE ? -30 : maxY);
		}
	}
}
