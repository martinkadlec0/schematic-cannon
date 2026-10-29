package net.harou.schematiccannon.network;

import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import net.harou.schematiccannon.ModConfig;
import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.schematic.SchematicItem;
import net.harou.schematiccannon.schematic.SchematicPrinter;
import net.harou.schematiccannon.util.BlockHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.piston.PistonHeadBlock;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Creative mode: print the whole schematic instantly.
 */
public record SchematicPlacePacket(ItemStack stack) implements ServerboundPacket {

	public static final Type<SchematicPlacePacket> TYPE = new Type<>(SchematicCannon.asResource("place_schematic"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SchematicPlacePacket> STREAM_CODEC =
		ItemStack.validatedStreamCodec(ItemStack.OPTIONAL_UNTRUSTED_STREAM_CODEC)
			.map(SchematicPlacePacket::new, SchematicPlacePacket::stack);

	@Override
	public void handle(ServerPlayer player) {
		if (!player.isCreative())
			return;

		Level level = player.level();
		SchematicPrinter printer = new SchematicPrinter();
		printer.loadSchematic(stack, level, !player.canUseGameMasterBlocks());
		// Without a size there is no schematic, e.g. its file is gone; printed with air, its bounds (never empty) would
		// still clear the blocks at the anchor
		if (!printer.isLoaded() || printer.isErrored() || Vec3i.ZERO.equals(printer.getSchematicSize()))
			return;

		boolean includeAir = ModConfig.get().creativePrintIncludesAir;
		boolean frozen = SchematicItem.isFrozenPrint(stack);
		// What was placed or cleared, not blocks that were already in place: once all of it is there, a frozen print is
		// settled and a normal one updates its neighbors, like the cannon's
		LongLinkedOpenHashSet placed = new LongLinkedOpenHashSet();

		while (printer.advanceCurrentPos()) {
			if (!printer.shouldPlaceCurrent(level))
				continue;

			if (printer.isPrintingEntities()) {
				level.addFreshEntity(printer.getCurrentEntity());
				continue;
			}

			BlockPos pos = printer.getCurrentTarget();
			BlockState state = printer.getCurrentBlockState();
			if (printer.isPrintingFluids()) {
				if (BlockHelper.placeSchematicFluid(level, state, pos, frozen))
					placed.add(pos.asLong());
				continue;
			}

			if (state.isAir() && !includeAir || state.getBlock() instanceof PistonHeadBlock)
				continue;
			// The head of a bed and the upper half of a door or plant come with the foot or lower half, like when
			// placed by hand. Placed on their own they would add another half beyond themselves (a bed's head another
			// head, over whatever is there), and a crop printed young has no upper half yet.
			if (BlockHelper.isPlacedByOtherHalf(state))
				continue;

			CompoundTag data = BlockHelper.prepareBlockEntityData(level, state, printer.getCurrentBlockEntity());
			if (BlockHelper.placeSchematicBlock(level, state, pos, ItemStack.EMPTY, data, frozen))
				placed.add(pos.asLong());
		}

		for (long pos : placed)
			if (frozen)
				BlockHelper.settleSchematicBlock(level, BlockPos.of(pos));
			else
				BlockHelper.updateSchematicNeighbors(level, BlockPos.of(pos));
	}

	@Override
	public Type<SchematicPlacePacket> type() {
		return TYPE;
	}
}
