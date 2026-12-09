package com.birowo.client.features.combat;

import java.util.HashSet;
import java.util.Set;

import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.PersistentProjectileEntity;
import net.minecraft.entity.projectile.TridentEntity;
import net.minecraft.entity.vehicle.TntMinecartEntity;
import net.minecraft.fluid.FluidState;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult.Type;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.RaycastContext.FluidHandling;
import net.minecraft.world.RaycastContext.ShapeType;

import com.birowo.client.core.feature.Feature;
import com.birowo.client.core.feature.FeatureCategory;

public final class AutoCartFeature extends Feature {
	private final Set<Integer> handledProjectileIds = new HashSet<>();
	private long nextPlaceAllowedAt;

	public AutoCartFeature() {
		super("autocart", "AutoCart", "Predicts your projectile landing spot and places a rail with a TNT minecart.",
				FeatureCategory.COMBAT);
	}

	@Override
	protected void onEnable() {
		handledProjectileIds.clear();
		nextPlaceAllowedAt = 0L;
	}

	@Override
	protected void onDisable() {
		handledProjectileIds.clear();
		nextPlaceAllowedAt = 0L;
	}

	@Override
	public void onTick() {
		MinecraftClient client = MinecraftClient.getInstance();
		if (client.player == null || client.world == null || client.interactionManager == null) {
			return;
		}

		Set<Integer> projectileIds = new HashSet<>();
		for (Entity entity : client.world.getEntities()) {
			if (!(entity instanceof PersistentProjectileEntity projectile)
					|| projectile instanceof TridentEntity || projectile.getOwner() != client.player) {
				continue;
			}

			int id = projectile.getId();
			projectileIds.add(id);
			if (handledProjectileIds.contains(id) || !hasRailAndTntMinecart(client)
					|| !isProjectileFlying(projectile)) {
				continue;
			}

			BlockPos landingPos = predictProjectileLandingPos(client, projectile);
			if (landingPos == null) {
				continue;
			}
			if (client.player.squaredDistanceTo(Vec3d.ofCenter(landingPos)) > 25.0D) {
				handledProjectileIds.add(id);
			} else if (tryPlaceRailAndCart(client, landingPos) || projectile.isOnGround()) {
				handledProjectileIds.add(id);
			}
		}

		handledProjectileIds.retainAll(projectileIds);
	}

	private BlockPos predictProjectileLandingPos(MinecraftClient client,
			PersistentProjectileEntity projectile) {
		Vec3d position = projectile.getEntityPos();
		Vec3d velocity = projectile.getVelocity();

		for (int tick = 1; tick <= 80; tick++) {
			Vec3d previousPosition = position;
			position = position.add(velocity);
			velocity = applyProjectileDrag(client, previousPosition, velocity);
			BlockHitResult hit = raycastColliderBetween(client, previousPosition, position, projectile);
			if (hit.getType() != Type.MISS) {
				return resolvePlacementPos(client, hit);
			}
			if (position.y < client.world.getBottomY() - 2) {
				break;
			}
		}
		return null;
	}

	private void moveTntMinecartToHotbar(MinecraftClient client, int hotbarSlot) {
		if (hotbarSlot < 0 || hotbarSlot > 8
				|| client.player.getInventory().getStack(hotbarSlot).isOf(Items.TNT_MINECART)) {
			return;
		}

		int inventorySlot = findItemSlot(client, Items.TNT_MINECART, 9, 36);
		if (inventorySlot >= 0) {
			client.interactionManager.clickSlot(client.player.currentScreenHandler.syncId,
					inventorySlot, hotbarSlot, SlotActionType.SWAP, client.player);
		}
	}

	private boolean hasTntMinecartAt(MinecraftClient client, BlockPos pos) {
		Box area = new Box(pos).expand(0.2D, 1.0D, 0.2D);
		for (Entity entity : client.world.getOtherEntities(null, area)) {
			if (entity instanceof TntMinecartEntity) {
				return true;
			}
		}
		return false;
	}

	private BlockPos resolvePlacementPos(MinecraftClient client, BlockHitResult hit) {
		BlockPos hitPos = hit.getBlockPos();
		if (isRailAt(client, hitPos)) {
			return hitPos;
		}
		BlockPos adjacent = hit.getSide() == Direction.UP ? hitPos.up() : hitPos;
		if (isValidRailSpot(client, adjacent)) {
			return adjacent;
		}
		BlockPos above = hitPos.up();
		if (isValidRailSpot(client, above)) {
			return above;
		}
		BlockPos below = hitPos.down();
		return isValidRailSpot(client, below) ? below : null;
	}

	private int findItemSlot(MinecraftClient client, Item item, int start, int end) {
		for (int slot = start; slot < end; slot++) {
			if (client.player.getInventory().getStack(slot).isOf(item)) {
				return slot;
			}
		}
		return -1;
	}

	private boolean isValidRailSpot(MinecraftClient client, BlockPos pos) {
		if (isRailAt(client, pos)) {
			return true;
		}
		BlockState state = client.world.getBlockState(pos);
		if (!isReplaceableVegetation(state)) {
			return false;
		}
		BlockPos below = pos.down();
		return client.world.getBlockState(below).isSideSolidFullSquare(client.world, below, Direction.UP);
	}

	private boolean tryPlaceRailAndCart(MinecraftClient client, BlockPos pos) {
		int railSlot = findHotbarSlot(client, Items.RAIL);
		int minecartSlot = findHotbarSlot(client, Items.TNT_MINECART);
		if (railSlot < 0 || minecartSlot < 0) {
			return false;
		}

		int previousSlot = client.player.getInventory().getSelectedSlot();
		try {
			if (!isRailAt(client, pos) && !placeRail(client, pos, railSlot)) {
				return false;
			}
			if (hasTntMinecartAt(client, pos)) {
				return true;
			}
			if (System.currentTimeMillis() < nextPlaceAllowedAt) {
				return false;
			}

			if (placeTntMinecart(client, pos, minecartSlot)) {
				nextPlaceAllowedAt = System.currentTimeMillis() + 100L;
				moveTntMinecartToHotbar(client, minecartSlot);
			}
			return hasTntMinecartAt(client, pos);
		} finally {
			client.player.getInventory().setSelectedSlot(previousSlot);
		}
	}

	private int findHotbarSlot(MinecraftClient client, Item item) {
		return findItemSlot(client, item, 0, 9);
	}

	private boolean isProjectileFlying(PersistentProjectileEntity projectile) {
		return !projectile.isOnGround() && projectile.getVelocity().lengthSquared() > 1.0E-4D;
	}

	private boolean hasRailAndTntMinecart(MinecraftClient client) {
		return findHotbarSlot(client, Items.RAIL) >= 0
				&& findHotbarSlot(client, Items.TNT_MINECART) >= 0;
	}

	private boolean placeTntMinecart(MinecraftClient client, BlockPos pos, int slot) {
		client.player.getInventory().setSelectedSlot(slot);
		BlockHitResult hit = new BlockHitResult(
				new Vec3d(pos.getX() + 0.5D, pos.getY() + 0.15D, pos.getZ() + 0.5D),
				Direction.UP, pos, false);
		ActionResult result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
		if (!result.isAccepted()) {
			return false;
		}
		client.player.swingHand(Hand.MAIN_HAND);
		return true;
	}

	private BlockHitResult raycastColliderBetween(MinecraftClient client, Vec3d from, Vec3d to,
			Entity entity) {
		return client.world.raycast(new RaycastContext(from, to, ShapeType.COLLIDER,
				FluidHandling.NONE, entity));
	}

	private Vec3d applyProjectileDrag(MinecraftClient client, Vec3d position, Vec3d velocity) {
		FluidState fluid = client.world.getBlockState(BlockPos.ofFloored(position)).getFluidState();
		double drag = fluid.isIn(FluidTags.WATER) ? 0.6D : 0.99D;
		return velocity.multiply(drag).add(0.0D, -0.05D, 0.0D);
	}

	private boolean placeRail(MinecraftClient client, BlockPos pos, int slot) {
		client.player.getInventory().setSelectedSlot(slot);
		BlockPos below = pos.down();
		BlockHitResult hit = new BlockHitResult(
				new Vec3d(pos.getX() + 0.5D, pos.getY(), pos.getZ() + 0.5D),
				Direction.UP, below, false);
		ActionResult result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
		if (result.isAccepted()) {
			client.player.swingHand(Hand.MAIN_HAND);
			return true;
		}
		return isRailAt(client, pos);
	}

	private boolean isReplaceableVegetation(BlockState state) {
		return state.isReplaceable() || state.isIn(BlockTags.SNOW) || state.isIn(BlockTags.SWORD_EFFICIENT)
				|| state.isOf(Blocks.SHORT_GRASS) || state.isOf(Blocks.TALL_GRASS)
				|| state.isOf(Blocks.FERN) || state.isOf(Blocks.LARGE_FERN)
				|| state.isOf(Blocks.DEAD_BUSH) || state.isOf(Blocks.VINE) || state.isOf(Blocks.SNOW);
	}

	private boolean isRailAt(MinecraftClient client, BlockPos pos) {
		return client.world.getBlockState(pos).isIn(BlockTags.RAILS);
	}
}
