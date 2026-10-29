package net.harou.schematiccannon.schematic;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.stream.LongStream;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.cannon.MaterialChecklist;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.harou.schematiccannon.schematic.level.SchematicLevel;
import net.harou.schematiccannon.util.BlockHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.block.BaseTorchBlock;
import net.minecraft.world.level.block.BasePressurePlateBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BaseCoralPlantTypeBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BrushableBlock;
import net.minecraft.world.level.block.DiodeBlock;
import net.minecraft.world.level.block.FaceAttachedHorizontalDirectionalBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.GrindstoneBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.WoolCarpetBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public class SchematicPrinter {

	public enum PrintStage {
		BLOCKS, DEFERRED_BLOCKS,
		/** Fluid sources and the water of waterlogged blocks, once all blocks are there to hold them */
		FLUIDS, ENTITIES
	}

	private boolean schematicLoaded;
	private boolean isErrored;
	private SchematicLevel blockReader;
	private BlockPos schematicAnchor;
	/** Of the loaded schematic, see {@link #getSchematicSize} */
	private Vec3i schematicSize = Vec3i.ZERO;

	private BlockPos currentPos;
	private int printingEntityIndex;
	private PrintStage printStage;
	private final Deque<BlockPos> deferredBlocks = new ArrayDeque<>();
	private final Deque<BlockPos> fluidBlocks = new ArrayDeque<>();

	public SchematicPrinter() {
		printingEntityIndex = -1;
		printStage = PrintStage.BLOCKS;
	}

	/**
	 * Reads what clients need for rendering the cannon.
	 */
	public void read(ValueInput input) {
		currentPos = input.read("CurrentPos", BlockPos.CODEC)
			.orElse(null);
		schematicAnchor = input.read("Anchor", BlockPos.CODEC)
			.orElse(null);
		schematicLoaded = schematicAnchor != null;
	}

	/**
	 * Writes what clients need for rendering the cannon.
	 */
	public void write(ValueOutput output) {
		output.storeNullable("CurrentPos", BlockPos.CODEC, currentPos);
		output.storeNullable("Anchor", BlockPos.CODEC, schematicAnchor);
	}

	/**
	 * @param filterOperatorEntities leaves out what only operators may create, see
	 *                               {@link SchematicLevel#filterOperatorEntities}
	 */
	public void loadSchematic(ItemStack blueprint, Level originalWorld, boolean filterOperatorEntities) {
		if (!blueprint.has(ModDataComponents.SCHEMATIC_ANCHOR) || !blueprint.has(ModDataComponents.SCHEMATIC_DEPLOYED))
			return;

		StructureTemplate activeTemplate = SchematicItem.loadSchematic(originalWorld, blueprint);
		schematicSize = activeTemplate.getSize();
		StructurePlaceSettings settings = SchematicItem.getSettings(blueprint);

		schematicAnchor = blueprint.get(ModDataComponents.SCHEMATIC_ANCHOR);
		blockReader = new SchematicLevel(schematicAnchor, originalWorld);
		blockReader.filterOperatorEntities = filterOperatorEntities;

		try {
			activeTemplate.placeInWorld(blockReader, schematicAnchor, schematicAnchor, settings,
				blockReader.getRandom(), Block.UPDATE_CLIENTS);
		} catch (Exception e) {
			SchematicCannon.LOGGER.error("Failed to load Schematic for Printing", e);
			schematicLoaded = true;
			isErrored = true;
			return;
		}

		BlockPos extraBounds = StructureTemplate.calculateRelativePosition(settings, BlockPos.ZERO.offset(activeTemplate.getSize())
			.offset(-1, -1, -1));
		blockReader.setBounds(BoundingBox.encapsulating(blockReader.getBounds(), new BoundingBox(extraBounds)));

		printingEntityIndex = -1;
		printStage = PrintStage.BLOCKS;
		deferredBlocks.clear();
		fluidBlocks.clear();
		BoundingBox bounds = blockReader.getBounds();
		currentPos = new BlockPos(bounds.minX() - 1, bounds.minY(), bounds.minZ());
		schematicLoaded = true;
	}

	public void resetSchematic() {
		schematicLoaded = false;
		schematicAnchor = null;
		isErrored = false;
		currentPos = null;
		blockReader = null;
		printingEntityIndex = -1;
		printStage = PrintStage.BLOCKS;
		deferredBlocks.clear();
		fluidBlocks.clear();
	}

	public boolean isLoaded() {
		return schematicLoaded;
	}

	/**
	 * The size of the loaded schematic. The size stored on the stack may be outdated, e.g. after its file was uploaded
	 * again.
	 */
	public Vec3i getSchematicSize() {
		return schematicSize;
	}

	/**
	 * The schematic's block at the current target. In the fluid stage it is the fluid source or waterlogged block whose
	 * fluid is placed, see {@link BlockHelper#placeSchematicFluid}.
	 */
	public BlockState getCurrentBlockState() {
		return blockReader.getBlockState(getCurrentTarget());
	}

	public boolean isPrintingFluids() {
		return printStage == PrintStage.FLUIDS;
	}

	public boolean isPrintingEntities() {
		return printStage == PrintStage.ENTITIES;
	}

	public boolean isErrored() {
		return isErrored;
	}

	public BlockPos getCurrentTarget() {
		if (!isLoaded() || isErrored())
			return null;
		return schematicAnchor.offset(currentPos);
	}

	public boolean isWorldEmpty() {
		return blockReader.getAllPositions()
			.isEmpty();
	}

	/** The schematic's block entity at the current target, null if the block has none */
	@Nullable
	public BlockEntity getCurrentBlockEntity() {
		return blockReader.getBlockEntity(getCurrentTarget());
	}

	/** The schematic's entity of the current target, in the entity stage */
	public Entity getCurrentEntity() {
		return blockReader.getEntityList()
			.get(printingEntityIndex);
	}

	@FunctionalInterface
	public interface PlacementPredicate {
		boolean shouldPlace(BlockPos target, BlockState blockState, BlockEntity blockEntity, BlockState toReplace,
			BlockState toReplaceOther, boolean isNormalCube);
	}

	/**
	 * For the creative instant print: everything is placed, fluids replacing whatever is in their way like blocks.
	 */
	public boolean shouldPlaceCurrent(Level world) {
		return shouldPlaceCurrent(world, (a, b, c, d, e, f) -> true, true);
	}

	public boolean shouldPlaceCurrent(Level world, PlacementPredicate predicate) {
		return shouldPlaceCurrent(world, predicate, false);
	}

	private boolean shouldPlaceCurrent(Level world, PlacementPredicate predicate, boolean fluidsReplaceBlocks) {
		if (world == null)
			return false;

		// Like blocks, not into chunks that are not loaded (where it can't be told either whether the entity is there
		// already) or beyond the world border
		if (printStage == PrintStage.ENTITIES)
			return world.isLoaded(getCurrentTarget()) && world.getWorldBorder()
				.isWithinBounds(getCurrentTarget()) && !isInWorld(world, printingEntityIndex);
		if (printStage == PrintStage.FLUIDS)
			return shouldPlaceFluid(world, getCurrentTarget(), fluidsReplaceBlocks);

		return shouldPlaceBlock(world, predicate, getCurrentTarget());
	}

	/**
	 * Whether the schematic's entity is in the world already, e.g. from an earlier print of the schematic. Printed
	 * again, an item frame or painting would knock itself and the one already there off the wall, and an armor stand
	 * would stand inside the other. The same kind of entity in the same place counts, whatever it holds or shows.
	 * <p>
	 * Entities of a schematic may share their place, e.g. villagers in one cell: each needs one of its own in the world,
	 * so the second is only there once the world has two.
	 *
	 * @param index of the entity in the schematic's list
	 */
	private boolean isInWorld(Level world, int index) {
		List<Entity> entities = blockReader.getEntityList();
		Entity entity = entities.get(index);
		int sharing = 1;
		for (Entity before : entities.subList(0, index))
			if (before.getType() == entity.getType() && isInSamePlace(entity, before))
				sharing++;
		return world.getEntities(entity.getType(), entity.getBoundingBox(), present -> isInSamePlace(entity, present))
			.size() >= sharing;
	}

	private static boolean isInSamePlace(Entity entity, Entity present) {
		if (entity instanceof HangingEntity hanging && present instanceof HangingEntity presentHanging)
			return hanging.getPos()
				.equals(presentHanging.getPos()) && hanging.getDirection() == presentHanging.getDirection();
		return entity.position()
			.closerThan(present.position(), 0.1);
	}

	/**
	 * Whether the fluid of the schematic block is still missing where it fits, see {@link BlockHelper#fluidFits}.
	 */
	public boolean shouldPlaceFluid(Level world, BlockPos pos, boolean replaceBlocks) {
		return world.isLoaded(pos) && world.getWorldBorder()
			.isWithinBounds(pos) && BlockHelper.fluidFits(world, pos, blockReader.getBlockState(pos), replaceBlocks);
	}

	public boolean shouldPlaceBlock(Level world, PlacementPredicate predicate, BlockPos pos) {
		// Check this first, reading blocks of an unloaded chunk would load it
		if (!world.isLoaded(pos))
			return false;
		if (!world.getWorldBorder()
			.isWithinBounds(pos))
			return false;

		BlockState state = BlockHelper.setZeroAge(blockReader.getBlockState(pos));
		BlockEntity blockEntity = blockReader.getBlockEntity(pos);
		BlockState toReplace = world.getBlockState(pos);
		if (BlockHelper.getPlacedState(toReplace) == BlockHelper.getPlacedState(state))
			return false;

		BlockPos otherPos = null;
		if (state.hasProperty(BlockStateProperties.BED_PART) && state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)
			&& state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT)
			otherPos = pos.relative(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
		if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
			&& state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER)
			otherPos = pos.above();
		if (otherPos != null && !world.isLoaded(otherPos))
			return false;
		BlockState toReplaceOther = otherPos == null ? null : world.getBlockState(otherPos);

		if (toReplace.getDestroySpeed(world, pos) == -1
			|| (toReplaceOther != null && toReplaceOther.getDestroySpeed(world, otherPos) == -1))
			return false;

		boolean isNormalCube = state.isRedstoneConductor(blockReader, pos);
		return predicate.shouldPlace(pos, state, blockEntity, toReplace, toReplaceOther, isNormalCube);
	}

	public ItemRequirement getCurrentRequirement() {
		if (printStage == PrintStage.ENTITIES)
			return ItemRequirement.of(blockReader.getEntityList()
				.get(printingEntityIndex));

		BlockPos target = getCurrentTarget();
		if (printStage == PrintStage.FLUIDS)
			return ItemRequirement.ofFluid(blockReader.getBlockState(target));
		return ItemRequirement.of(BlockHelper.setZeroAge(blockReader.getBlockState(target)),
			blockReader.getBlockEntity(target));
	}

	public int markAllBlockRequirements(MaterialChecklist checklist, Level world, PlacementPredicate predicate) {
		int blocksToPlace = 0;
		for (BlockPos localPos : blockReader.getAllPositions()) {
			BlockPos pos = localPos.offset(schematicAnchor);
			if (world.isOutsideBuildHeight(pos))
				continue;
			if (!world.isLoaded(pos)) {
				checklist.warnBlockNotLoaded();
				continue;
			}
			BlockState required = BlockHelper.setZeroAge(blockReader.getBlockState(pos));
			// The bucket for the fluid, in addition to a waterlogged block itself. The cannon's rules see the fluid going
			// into an empty spot, as it never replaces anything, which leaves the ones that also stop fluids (e.g. next to
			// the cannon).
			ItemRequirement bucket = ItemRequirement.ofFluid(required);
			if ((BlockHelper.isFluidSource(required) || BlockHelper.isWaterlogged(required)) && !bucket.isInvalid()
				&& needsFluid(world, predicate, pos, required) && predicate.shouldPlace(pos, required.getFluidState()
					.createLegacyBlock(), null, Blocks.AIR.defaultBlockState(), null, false)) {
				checklist.require(bucket);
				blocksToPlace++;
			}
			if (!shouldPlaceBlock(world, predicate, pos))
				continue;
			BlockEntity requiredBE = blockReader.getBlockEntity(pos);
			ItemRequirement requirement = ItemRequirement.of(required, requiredBE);
			if (requirement.isEmpty())
				continue;
			if (requirement.isInvalid())
				continue;
			checklist.require(requirement);
			blocksToPlace++;
		}
		return blocksToPlace;
	}

	/**
	 * Whether the cannon will place the fluid. Like {@link #shouldPlaceFluid}, but for a waterlogged block that isn't there
	 * yet, also whether the cannon will place the block first (not when another block stays in its way).
	 */
	private boolean needsFluid(Level world, PlacementPredicate predicate, BlockPos pos, BlockState state) {
		if (!BlockHelper.isWaterlogged(state))
			return shouldPlaceFluid(world, pos, false);
		BlockState current = world.getBlockState(pos);
		if (BlockHelper.getPlacedState(current) == BlockHelper.getPlacedState(state))
			return !BlockHelper.isWaterlogged(current);
		return BlockHelper.isPlacedByOtherHalf(state) || shouldPlaceBlock(world, predicate, pos);
	}

	public void markAllEntityRequirements(MaterialChecklist checklist, Level world) {
		List<Entity> entities = blockReader.getEntityList();
		for (int i = 0; i < entities.size(); i++) {
			ItemRequirement requirement = ItemRequirement.of(entities.get(i));
			if (requirement.isEmpty() || requirement.isInvalid() || isInWorld(world, i))
				continue;
			checklist.require(requirement);
		}
	}

	public boolean advanceCurrentPos() {
		List<Entity> entities = blockReader.getEntityList();

		do {
			if (printStage == PrintStage.BLOCKS) {
				while (tryAdvanceCurrentPos()) {
					// Left for a later stage
				}
			}

			if (printStage == PrintStage.DEFERRED_BLOCKS) {
				if (deferredBlocks.isEmpty()) {
					printStage = PrintStage.FLUIDS;
				} else {
					currentPos = deferredBlocks.removeFirst();
				}
			}

			if (printStage == PrintStage.FLUIDS) {
				if (fluidBlocks.isEmpty()) {
					printStage = PrintStage.ENTITIES;
				} else {
					currentPos = fluidBlocks.removeFirst();
				}
			}

			if (printStage == PrintStage.ENTITIES) {
				if (printingEntityIndex + 1 < entities.size()) {
					printingEntityIndex++;
					currentPos = entities.get(printingEntityIndex)
						.blockPosition()
						.subtract(schematicAnchor);
				} else {
					// Reached end of printing
					return false;
				}
			}
		} while (!blockReader.getBounds()
			.isInside(currentPos));

		// More things available to print
		return true;
	}

	/**
	 * Moves to the next position of the block stage: along x, then z, then up a layer.
	 *
	 * @return whether the block there is left for a later stage: deferred blocks, fluids
	 */
	private boolean tryAdvanceCurrentPos() {
		BoundingBox bounds = blockReader.getBounds();
		int x = currentPos.getX() + 1;
		int y = currentPos.getY();
		int z = currentPos.getZ();
		if (x > bounds.maxX()) {
			x = bounds.minX();
			z++;
		}
		if (z > bounds.maxZ()) {
			z = bounds.minZ();
			y++;
		}
		currentPos = new BlockPos(x, y, z);

		// End of blocks reached
		if (y > bounds.maxY()) {
			printStage = PrintStage.DEFERRED_BLOCKS;
			return false;
		}

		BlockState state = blockReader.getBlockState(getCurrentTarget());
		// Fluids go in once all blocks are there to hold them; a waterlogged block is printed dry first
		if (BlockHelper.isFluidSource(state) || BlockHelper.isWaterlogged(state))
			fluidBlocks.add(currentPos);
		if (BlockHelper.isFluidSource(state))
			return true;
		if (shouldDeferBlock(state) || standsOnDeferredBlock(state)) {
			deferredBlocks.add(currentPos);
			return true;
		}
		return false;
	}

	/**
	 * Whether the block at the current target is a falling block (sand, gravel, concrete powder) resting on a block that
	 * is placed after all others, e.g. a torch or a rail, maybe with more falling blocks in between. Printed before it,
	 * it would fall. Deferred blocks are placed from the bottom up, so it comes after what it rests on.
	 */
	private boolean standsOnDeferredBlock(BlockState state) {
		if (!isFallingBlock(state))
			return false;
		BlockPos.MutableBlockPos below = getCurrentTarget().mutable();
		BlockState support;
		do
			support = blockReader.getBlockState(below.move(Direction.DOWN));
		while (isFallingBlock(support));
		return shouldDeferBlock(support);
	}

	private static boolean isFallingBlock(BlockState state) {
		return state.getBlock() instanceof FallingBlock || state.getBlock() instanceof BrushableBlock;
	}

	/**
	 * Blocks that need a supporting block are placed after all other blocks. So are blocks that hold water without being
	 * waterlogged (kelp, seagrass): their water could flow out of the unfinished build otherwise.
	 */
	public static boolean shouldDeferBlock(BlockState state) {
		Block block = state.getBlock();
		if (state.hasProperty(BlockStateProperties.HANGING))
			return true;
		if (!state.getFluidState()
			.isEmpty() && !state.hasProperty(BlockStateProperties.WATERLOGGED) && !(block instanceof LiquidBlock)
			&& !BlockHelper.isFluidSource(state))
			return true;
		if (block instanceof LadderBlock || block instanceof BaseTorchBlock || block instanceof SignBlock
			|| block instanceof BasePressurePlateBlock || block instanceof BaseRailBlock || block instanceof DiodeBlock
			|| block instanceof RedstoneWireBlock || block instanceof WoolCarpetBlock)
			return true;
		if (block instanceof FaceAttachedHorizontalDirectionalBlock && !(block instanceof GrindstoneBlock))
			return true;
		return block == Blocks.BELL || block == Blocks.COCOA || block == Blocks.FLOWER_POT
			|| block == Blocks.MOSS_CARPET || block == Blocks.PALE_MOSS_CARPET || block == Blocks.BAMBOO_SAPLING
			|| block == Blocks.BIG_DRIPLEAF || block == Blocks.VINE || block == Blocks.TWISTING_VINES_PLANT
			|| block == Blocks.TWISTING_VINES || block == Blocks.WEEPING_VINES_PLANT || block == Blocks.WEEPING_VINES
			|| block == Blocks.CAKE
			|| block instanceof BaseCoralPlantTypeBlock || state.is(BlockTags.CAVE_VINES) || state.is(BlockTags.BANNERS)
			|| state.is(BlockTags.BEDS) || state.is(BlockTags.DOORS);
	}

	/**
	 * Where the world has the schematic's block, whoever placed it. Compared by block, not by state, which changes once
	 * a block is placed (wire computes its power, a lamp goes out). Chunks that are not loaded are not read, which would
	 * load them: their positions are all taken. Not those outside the world, where nothing is ever placed.
	 *
	 * @param withAir also where both have air, i.e. where the print may have cleared a block
	 */
	public LongStream matchingPositions(Level world, boolean withAir) {
		Stream<BlockPos> positions = withAir ? BlockPos.betweenClosedStream(blockReader.getBounds())
			: blockReader.getAllPositions()
				.stream();
		return positions.map(pos -> pos.offset(schematicAnchor))
			.filter(pos -> {
				BlockState wanted = blockReader.getBlockState(pos);
				if (wanted.is(Blocks.STRUCTURE_VOID) || wanted.isAir() && !withAir || !world.isInValidBounds(pos))
					return false;
				return !world.isLoaded(pos) || world.getBlockState(pos)
					.is(wanted.getBlock());
			})
			.mapToLong(BlockPos::asLong);
	}

	public void sendBlockUpdates(Level level) {
		BoundingBox bounds = blockReader.getBounds();
		BlockPos.betweenClosedStream(bounds.inflatedBy(1))
			.filter(pos -> !bounds.isInside(pos))
			.filter(pos -> level.isLoaded(pos.offset(schematicAnchor)) && level.getFluidState(pos.offset(schematicAnchor))
				.is(Fluids.WATER))
			.forEach(pos -> level.scheduleTick(pos.offset(schematicAnchor), Fluids.WATER, Fluids.WATER.getTickDelay(level)));
	}

}
