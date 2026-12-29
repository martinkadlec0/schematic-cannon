package net.harou.schematiccannon.util;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.foundation.SyncedBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.BaseCoralPlantTypeBlock;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BrewingStandBlock;
import net.minecraft.world.level.block.BubbleColumnBlock;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.ChiseledBookShelfBlock;
import net.minecraft.world.level.block.CreakingHeartBlock;
import net.minecraft.world.level.block.DetectorRailBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.DriedGhastBlock;
import net.minecraft.world.level.block.LecternBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.MossyCarpetBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.ScaffoldingBlock;
import net.minecraft.world.level.block.SculkShriekerBlock;
import net.minecraft.world.level.block.TntBlock;
import net.minecraft.world.level.block.WeightedPressurePlateBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.CrafterBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Tilt;
import net.minecraft.world.level.block.state.properties.WallSide;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

public class BlockHelper {

	/** How far a block has grown or filled up, which the printer places at zero; the first one a block has */
	private static final List<IntegerProperty> GROWTH_PROPERTIES = List.of(BlockStateProperties.AGE_1,
		BlockStateProperties.AGE_2, BlockStateProperties.AGE_3, BlockStateProperties.AGE_4, BlockStateProperties.AGE_5,
		BlockStateProperties.AGE_7, BlockStateProperties.AGE_15, BlockStateProperties.AGE_25,
		BlockStateProperties.LEVEL_HONEY, BlockStateProperties.HATCH, BlockStateProperties.STAGE,
		BlockStateProperties.LEVEL_COMPOSTER, BlockStateProperties.RESPAWN_ANCHOR_CHARGES);

	public static BlockState setZeroAge(BlockState blockState) {
		for (IntegerProperty property : GROWTH_PROPERTIES)
			if (blockState.hasProperty(property))
				return blockState.setValue(property, 0);
		if (blockState.is(BlockTags.CAULDRONS))
			return Blocks.CAULDRON.defaultBlockState();
		if (blockState.hasProperty(BlockStateProperties.EXTENDED))
			return blockState.setValue(BlockStateProperties.EXTENDED, false);
		return blockState;
	}

	private static final List<EnumProperty<WallSide>> MOSSY_CARPET_SIDES =
		List.of(MossyCarpetBlock.NORTH, MossyCarpetBlock.EAST, MossyCarpetBlock.SOUTH, MossyCarpetBlock.WEST);

	/**
	 * The state the printer actually places for a schematic block. Comparing these tells whether a block in the world
	 * already matches, e.g. a grown crop or a waterlogged block.
	 */
	public static BlockState getPlacedState(BlockState blockState) {
		blockState = setZeroAge(blockState);
		if (blockState.hasProperty(BlockStateProperties.WATERLOGGED))
			blockState = blockState.setValue(BlockStateProperties.WATERLOGGED, false);
		// Contents of jukeboxes, lecterns and bookshelves are not printed
		if (blockState.hasProperty(BlockStateProperties.HAS_RECORD))
			blockState = blockState.setValue(BlockStateProperties.HAS_RECORD, false);
		if (blockState.hasProperty(BlockStateProperties.HAS_BOOK))
			blockState = blockState.setValue(BlockStateProperties.HAS_BOOK, false);
		if (blockState.getBlock() instanceof ChiseledBookShelfBlock)
			for (BooleanProperty slot : ChiseledBookShelfBlock.SLOT_OCCUPIED_PROPERTIES)
				blockState = blockState.setValue(slot, false);
		if (blockState.getBlock() instanceof BrewingStandBlock)
			for (BooleanProperty bottle : BrewingStandBlock.HAS_BOTTLE)
				blockState = blockState.setValue(bottle, false);
		// Burning furnaces and opened barrels
		if (blockState.getBlock() instanceof AbstractFurnaceBlock)
			blockState = blockState.setValue(AbstractFurnaceBlock.LIT, false);
		if (blockState.getBlock() instanceof BarrelBlock)
			blockState = blockState.setValue(BarrelBlock.OPEN, false);
		// A pale moss carpet's sides are tall where the piece above it has that side. The carpet grows its own piece when
		// placed (see isPlacedByOtherHalf), which may have other sides than the schematic's: the carpet then sets its
		// sides itself, and is still the schematic's block.
		if (blockState.getBlock() instanceof MossyCarpetBlock && blockState.getValue(MossyCarpetBlock.BASE))
			for (EnumProperty<WallSide> side : MOSSY_CARPET_SIDES)
				if (blockState.getValue(side) == WallSide.TALL)
					blockState = blockState.setValue(side, WallSide.LOW);
		return withoutUnplaceableStates(blockState);
	}

	/**
	 * Resets what a block placed by a player never starts with.
	 */
	private static BlockState withoutUnplaceableStates(BlockState blockState) {
		Block block = blockState.getBlock();
		// Held only while something presses, sleeps or stands on it. Vanilla releases it with a tick it schedules then,
		// so printed like that it would stay pressed, occupied or tilted for good.
		if (block instanceof ButtonBlock || block instanceof PressurePlateBlock || block instanceof DetectorRailBlock
			|| block instanceof LecternBlock)
			blockState = blockState.setValue(BlockStateProperties.POWERED, false);
		if (block instanceof WeightedPressurePlateBlock)
			blockState = blockState.setValue(WeightedPressurePlateBlock.POWER, 0);
		if (blockState.hasProperty(BlockStateProperties.OCCUPIED))
			blockState = blockState.setValue(BlockStateProperties.OCCUPIED, false);
		if (blockState.hasProperty(BlockStateProperties.TILT))
			blockState = blockState.setValue(BlockStateProperties.TILT, Tilt.NONE);
		// Only naturally generated blocks or commands have these: a shrieker that summons the Warden, a creaking heart
		// that drops experience, a dried ghast about to hatch, TNT that goes off when broken
		if (block instanceof SculkShriekerBlock)
			blockState = blockState.setValue(SculkShriekerBlock.CAN_SUMMON, false)
				.setValue(SculkShriekerBlock.SHRIEKING, false);
		if (block instanceof CreakingHeartBlock)
			blockState = blockState.setValue(CreakingHeartBlock.NATURAL, false);
		if (block instanceof DriedGhastBlock)
			blockState = blockState.setValue(DriedGhastBlock.HYDRATION_LEVEL, 0);
		if (block instanceof TntBlock)
			blockState = blockState.setValue(TntBlock.UNSTABLE, false);
		return blockState;
	}

	/**
	 * Block entity data that is safe to copy in survival: banners keep their data, signs their text unless it runs
	 * commands, crafters which of their slots are disabled. Nothing else of a schematic's block entities reaches the
	 * world: whatever is not listed here is left out, e.g. what a container holds or a command block runs.
	 */
	@Nullable
	public static CompoundTag prepareBlockEntityData(Level level, BlockState blockState, BlockEntity blockEntity) {
		if (blockEntity == null)
			return null;
		if (blockState.is(BlockTags.BANNERS))
			return blockEntity.saveWithFullMetadata(level.registryAccess());
		if (blockState.is(BlockTags.ALL_SIGNS))
			return NBTProcessors.processSign(blockEntity.saveWithFullMetadata(level.registryAccess()),
				level.registryAccess());
		if (!(blockEntity instanceof CrafterBlockEntity))
			return null;
		// A setting like the block's own state, which takes no items; what the crafter holds is not copied
		Tag disabledSlots = blockEntity.saveWithFullMetadata(level.registryAccess())
			.get("disabled_slots");
		if (disabledSlots == null)
			return null;
		CompoundTag data = new CompoundTag();
		data.put("disabled_slots", disabledSlots);
		return data;
	}

	/**
	 * Placed with the schematic's state as it is: without neighbor and shape updates, and for some blocks without
	 * {@code onPlace}, see {@link #reactsTooEarly}.
	 *
	 * @param frozen skip {@code onPlace} and {@code setPlacedBy}, so nothing reacts before the whole schematic is placed.
	 *               {@link #settleSchematicBlock} runs them afterwards.
	 * @return whether the block was placed, not e.g. evaporated
	 */
	public static boolean placeSchematicBlock(Level world, BlockState state, BlockPos target, ItemStack stack,
										   @Nullable CompoundTag data, boolean frozen) {
		state = getPlacedState(state);

		if (evaporates(world, state, target)) {
			Block.dropResources(state, world, target);
			return false;
		}

		world.setBlock(target, state, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE
			| (frozen || reactsTooEarly(state) ? Block.UPDATE_SKIP_ON_PLACE : 0));
		// Powered rails react to it; a frozen print leaves that to settling
		if (!frozen && state.getBlock() instanceof BaseRailBlock)
			world.neighborChanged(target, world.getBlockState(target.below())
				.getBlock(), null);
		if (frozen)
			placeOtherHalf(world, state, target);

		if (data != null) {
			BlockEntity blockEntity = world.getBlockEntity(target);
			if (blockEntity != null) {
				data.putInt("x", target.getX());
				data.putInt("y", target.getY());
				data.putInt("z", target.getZ());
				SyncedBlockEntity.loadFromTag(blockEntity, data, world.registryAccess());
			}
		}

		if (!frozen)
			setPlacedBy(world, target, state, stack);
		return true;
	}

	/**
	 * Blocks whose {@code onPlace} would undo them while the print is still going on, so they never get it when placed,
	 * frozen or not: rails reshape themselves to the rails around them, scaffolding collapses when what holds it is
	 * printed after it, and living coral starts to die without its water, which is printed last.
	 */
	private static boolean reactsTooEarly(BlockState state) {
		Block block = state.getBlock();
		return block instanceof BaseRailBlock || block instanceof ScaffoldingBlock
			|| block instanceof BaseCoralPlantTypeBlock;
	}

	/**
	 * The head of a bed or the upper half of a door or plant, which the foot or lower half adds in {@code setPlacedBy}:
	 * a frozen print skips that until it settles, after its entities are placed, which need it (a villager printed onto
	 * its bed would fall through). Placed dry and frozen like the lower half, and settled with it.
	 */
	private static void placeOtherHalf(Level world, BlockState state, BlockPos pos) {
		BlockPos otherPos = otherHalfPos(state, pos);
		if (otherPos == null || !world.getBlockState(otherPos)
			.canBeReplaced())
			return;
		BlockState other = state.getBlock() instanceof AbstractBedBlock
			? state.setValue(BlockStateProperties.BED_PART, BedPart.HEAD)
			: state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER);
		world.setBlock(otherPos, other, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE);
	}

	/**
	 * Where the block adds its other half in {@code setPlacedBy}: the head for the foot of a bed, the upper half for the
	 * lower half of a door or two-block plant. Null for anything else, also for blocks that merely have such a half: a
	 * pitcher crop is printed young, and grows its upper half instead of placing it.
	 */
	@Nullable
	private static BlockPos otherHalfPos(BlockState state, BlockPos pos) {
		Block block = state.getBlock();
		if (block instanceof AbstractBedBlock)
			return state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
				? pos.relative(state.getValue(BlockStateProperties.HORIZONTAL_FACING)) : null;
		if (block instanceof DoorBlock || block instanceof DoublePlantBlock && !(block instanceof PitcherCropBlock))
			return state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER ? pos.above() : null;
		return null;
	}

	/**
	 * Runs what a frozen placement skipped, once the whole schematic is there: {@code onPlace} (scheduled ticks, e.g.
	 * of fluids and falling blocks), {@code setPlacedBy} (e.g. pistons checking their power) and neighbor updates.
	 */
	public static void settleSchematicBlock(Level world, BlockPos pos) {
		BlockState state = world.getBlockState(pos);
		// Cleared by the print: what stood next to the removed block is told
		if (state.isAir()) {
			world.updateNeighborsAt(pos, state.getBlock(), null);
			return;
		}
		settleSchematicBlock(world, pos, state);
		// The other half was placed with it (see placeOtherHalf), so nothing else settles it
		BlockPos otherPos = otherHalfPos(state, pos);
		if (otherPos == null)
			return;
		BlockState other = world.getBlockState(otherPos);
		if (other.is(state.getBlock()) && isPlacedByOtherHalf(other))
			settleSchematicBlock(world, otherPos, other);
	}

	private static void settleSchematicBlock(Level world, BlockPos pos, BlockState state) {
		// Rails would reshape themselves, they keep the schematic's shape and only get the update a frozen print skipped
		// (powered rails react to it)
		if (state.getBlock() instanceof BaseRailBlock)
			world.neighborChanged(pos, world.getBlockState(pos.below())
				.getBlock(), null);
		else
			state.onPlace(world, pos, Blocks.AIR.defaultBlockState(), false);
		// Not for the other half, which is not placed by hand: it would add another half beyond itself (a bed's head
		// another head)
		if (!isPlacedByOtherHalf(state))
			setPlacedBy(world, pos, state, ItemStack.EMPTY);
		// Waterlogged blocks don't start their water flowing themselves
		scheduleFluidTick(world, pos, state);
		world.updateNeighborsAt(pos, state.getBlock(), null);
	}

	/**
	 * The neighbor update a normal print skipped when it placed or cleared the block, sent once the print is over: its
	 * neighbors then see the whole schematic. Without it e.g. redstone wire printed before its lever never learns that
	 * the lever is on.
	 */
	public static void updateSchematicNeighbors(Level world, BlockPos pos) {
		world.updateNeighborsAt(pos, world.getBlockState(pos)
			.getBlock(), null);
	}

	/**
	 * The bucket the fluid is placed from, air for a fluid without one.
	 */
	public static Item getBucket(FluidState fluid) {
		return BuiltInRegistries.ITEM.getValue(fluid.getType()
			.getBucket()
			.identifier());
	}

	/**
	 * A water or lava source, or a bubble column (water without an item of its own), placed from a bucket once all
	 * blocks are there. Flowing fluid is never placed: it comes from the sources.
	 */
	public static boolean isFluidSource(BlockState state) {
		return (state.getBlock() instanceof LiquidBlock || state.getBlock() instanceof BubbleColumnBlock)
			&& state.getFluidState()
				.isSource();
	}

	/**
	 * The upper half of a door or two-block plant, or the head of a bed: the cannon places the lower half or foot, which
	 * places this half with it. Also the piece of a pale moss carpet up the wall above it: the carpet grows it when
	 * placed, on random sides of the walls that are there by then, so it may differ from the schematic's or be missing.
	 */
	public static boolean isPlacedByOtherHalf(BlockState state) {
		return isUpperHalf(state) || state.hasProperty(BlockStateProperties.BED_PART)
			&& state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
			|| state.getBlock() instanceof MossyCarpetBlock && !state.getValue(MossyCarpetBlock.BASE);
	}

	/** The upper half of a door or two-block plant, which its lower half places */
	public static boolean isUpperHalf(BlockState state) {
		return state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
			&& state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER;
	}

	/**
	 * A block holding water: printed dry like any block, and filled from a bucket once all blocks are there.
	 */
	public static boolean isWaterlogged(BlockState state) {
		return state.hasProperty(BlockStateProperties.WATERLOGGED) && state.getValue(BlockStateProperties.WATERLOGGED);
	}

	/**
	 * Whether the fluid of the schematic block is missing where it fits: a source where the world has none (into air,
	 * flowing fluid, or replaceable blocks like grass, never other blocks unless replaceBlocks), or the water of a
	 * waterlogged block printed dry. Checked when the cannon fires, and again when the fluid lands, as the spot may have
	 * changed in between.
	 */
	public static boolean fluidFits(Level world, BlockPos pos, BlockState state, boolean replaceBlocks) {
		BlockState current = world.getBlockState(pos);
		if (isWaterlogged(state))
			return current.hasProperty(BlockStateProperties.WATERLOGGED)
				&& !current.getValue(BlockStateProperties.WATERLOGGED) && getPlacedState(current) == getPlacedState(state);
		Fluid fluid = state.getFluidState()
			.getType();
		return isFluidSource(state) && !current.getFluidState()
			.isSourceOfType(fluid) && (replaceBlocks || current.isAir() || current.getBlock() instanceof LiquidBlock
				// Not vanilla's canBeReplaced(fluid): it also lets fluids replace signs, torches, rails and redstone
				|| current.canBeReplaced());
	}

	/**
	 * Places the fluid of a schematic block: the source itself, or the water of a waterlogged block into the block
	 * printed dry before.
	 *
	 * @param frozen don't let it flow yet; {@link #settleSchematicBlock} starts it
	 * @return whether the fluid was placed, not e.g. evaporated
	 */
	public static boolean placeSchematicFluid(Level world, BlockState state, BlockPos target, boolean frozen) {
		if (evaporates(world, state, target))
			return false;

		BlockState placed = state;
		if (isWaterlogged(state)) {
			BlockState current = world.getBlockState(target);
			if (!current.hasProperty(BlockStateProperties.WATERLOGGED))
				return false;
			placed = current.setValue(BlockStateProperties.WATERLOGGED, true);
		}
		world.setBlock(target, placed,
			Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | (frozen ? Block.UPDATE_SKIP_ON_PLACE : 0));
		if (!frozen)
			scheduleFluidTick(world, target, placed);
		return true;
	}

	/**
	 * Whether every chunk the box covers is loaded, e.g. before a check that could otherwise load or generate chunks.
	 */
	public static boolean isLoaded(Level world, BoundingBox box) {
		int y = Math.clamp(box.minY(), world.getMinY(), world.getMaxY());
		for (int x = SectionPos.blockToSectionCoord(box.minX()); x <= SectionPos.blockToSectionCoord(box.maxX()); x++)
			for (int z = SectionPos.blockToSectionCoord(box.minZ()); z <= SectionPos.blockToSectionCoord(box.maxZ()); z++)
				if (!world.isLoaded(new BlockPos(SectionPos.sectionToBlockCoord(x), y, SectionPos.sectionToBlockCoord(z))))
					return false;
		return true;
	}

	/** Blocks whose setPlacedBy failed, logged once each */
	private static final Set<Block> FAILED_SET_PLACED_BY = new HashSet<>();

	/**
	 * Runs what placing the block by hand does, without a player. Blocks may expect one, so a failure is logged (once per
	 * block, a print may have thousands of it) and the print goes on.
	 */
	private static void setPlacedBy(Level world, BlockPos pos, BlockState state, ItemStack stack) {
		try {
			state.getBlock()
				.setPlacedBy(world, pos, state, null, stack);
		} catch (Exception e) {
			if (FAILED_SET_PLACED_BY.add(state.getBlock()))
				SchematicCannon.LOGGER.warn("Failed to set up the printed block {} at {}, not logged again for this block",
					state, pos.toShortString(), e);
		}
	}

	/**
	 * Whether the water of the block would evaporate there (e.g. in the Nether), with the hiss and smoke of a water
	 * bucket emptied there.
	 */
	private static boolean evaporates(Level world, BlockState state, BlockPos target) {
		if (!world.environmentAttributes()
			.getValue(EnvironmentAttributes.WATER_EVAPORATES, target) || !state.getFluidState()
				.is(Fluids.WATER))
			return false;
		world.playSound(null, target, SoundEvents.FIRE_EXTINGUISH, SoundSource.BLOCKS, 0.5F,
			2.6F + (world.getRandom().nextFloat() - world.getRandom().nextFloat()) * 0.8F);
		if (world instanceof ServerLevel serverLevel)
			serverLevel.sendParticles(ParticleTypes.LARGE_SMOKE, target.getX() + .5, target.getY() + .5,
				target.getZ() + .5, 8, .25, .25, .25, 0);
		return true;
	}

	private static void scheduleFluidTick(Level world, BlockPos pos, BlockState state) {
		FluidState fluid = state.getFluidState();
		if (!fluid.isEmpty())
			world.scheduleTick(pos, fluid.getType(), fluid.getType()
				.getTickDelay(world));
	}

}
