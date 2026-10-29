package net.harou.schematiccannon.schematic;

import io.netty.buffer.ByteBuf;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Where a schematic is placed in the world, and turned and mirrored how. A schematic item stores it in its anchor,
 * rotation and mirror components.
 */
public record SchematicPlacement(BlockPos anchor, Rotation rotation, Mirror mirror) {

	public static final StreamCodec<ByteBuf, SchematicPlacement> STREAM_CODEC = StreamCodec.composite(
		BlockPos.STREAM_CODEC, SchematicPlacement::anchor,
		Rotation.STREAM_CODEC, SchematicPlacement::rotation,
		ModDataComponents.MIRROR_STREAM_CODEC, SchematicPlacement::mirror,
		SchematicPlacement::new
	);

	/** The placement stored on the stack */
	public static SchematicPlacement of(ItemStack stack) {
		return new SchematicPlacement(stack.getOrDefault(ModDataComponents.SCHEMATIC_ANCHOR, BlockPos.ZERO),
			stack.getOrDefault(ModDataComponents.SCHEMATIC_ROTATION, Rotation.NONE),
			stack.getOrDefault(ModDataComponents.SCHEMATIC_MIRROR, Mirror.NONE));
	}

	/** Stores the placement on the stack */
	public void applyTo(ItemStack stack) {
		stack.set(ModDataComponents.SCHEMATIC_ANCHOR, anchor);
		stack.set(ModDataComponents.SCHEMATIC_ROTATION, rotation);
		stack.set(ModDataComponents.SCHEMATIC_MIRROR, mirror);
	}

	/**
	 * Where a schematic of the given size is in the world when placed like this, like
	 * {@link StructureTemplate#getBoundingBox} computes it.
	 */
	public BoundingBox worldBounds(Vec3i size) {
		BlockPos corner1 = StructureTemplate.transform(BlockPos.ZERO, mirror, rotation, BlockPos.ZERO);
		BlockPos corner2 = StructureTemplate.transform(BlockPos.ZERO.offset(size.offset(-1, -1, -1)), mirror, rotation,
			BlockPos.ZERO);
		return BoundingBox.fromCorners(corner1, corner2)
			.moved(anchor.getX(), anchor.getY(), anchor.getZ());
	}

}
