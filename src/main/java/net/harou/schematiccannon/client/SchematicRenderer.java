package net.harou.schematiccannon.client;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.client.render.PreviewRenderTypes;
import net.harou.schematiccannon.client.render.SchematicMesh;
import net.harou.schematiccannon.schematic.level.SchematicLevel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.util.ARGB;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Util;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;

/**
 * Renders a schematic preview. Block models are tessellated once per render layer into a {@link SchematicMesh}, block
 * entities are drawn through their renderers.
 */
public class SchematicRenderer implements AutoCloseable {

	private final Map<ChunkSectionLayer, SchematicMesh> meshes = new EnumMap<>(ChunkSectionLayer.class);
	private final SchematicLevel schematic;
	private final BlockPos anchor;
	private final List<BlockEntity> renderedBlockEntities = new ArrayList<>();
	private boolean changed;
	private boolean ambientOcclusion;
	private boolean cutoutLeaves;

	/** How the preview was turned and scaled in the frame before; the meshes are uploaded once that stays the same */
	private final Matrix3f lastTurn = new Matrix3f();

	// Grass, foliage and water colors come from the biomes where the schematic is shown
	private static final long TINT_REDRAW_DELAY_MS = 300;
	private final Supplier<Matrix4fc> localToWorld;
	/** The biome colors the meshes were drawn with; empty if nothing in the schematic takes one */
	private final List<Tint> tints = new ArrayList<>();
	private final Matrix4f tintedAt = new Matrix4f();
	private final Matrix4f movedTo = new Matrix4f();
	private long movedAt;

	/**
	 * A biome color looked up while drawing the meshes.
	 *
	 * @param pos in the schematic's level, see {@link BlockPos#asLong()}
	 */
	private record Tint(long pos, ColorResolver resolver, int color) {
	}

	/**
	 * @param localToWorld where the schematic is shown, for biome tints
	 */
	public SchematicRenderer(SchematicLevel world, Supplier<Matrix4fc> localToWorld) {
		this.anchor = world.anchor;
		this.schematic = world;
		this.localToWorld = localToWorld;
		this.changed = true;
		world.getRenderedBlockEntities()
			.forEach(renderedBlockEntities::add);
	}

	public void update() {
		changed = true;
	}

	public void render(PoseStack ms, SubmitNodeCollector collector, CameraRenderState cameraState, Vec3 camera,
		float pt) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.options.ambientOcclusion()
			.get() != ambientOcclusion || mc.options.cutoutLeaves()
				.get() != cutoutLeaves)
			changed = true;
		checkMoved();
		if (changed)
			redraw();
		changed = false;

		Matrix3f turn = ms.last()
			.pose()
			.get3x3(new Matrix3f());
		boolean standsStill = turn.equals(lastTurn, 0);
		lastTurn.set(turn);
		for (SchematicMesh mesh : meshes.values())
			mesh.submit(ms, collector, standsStill);

		renderBlockEntities(ms, collector, cameraState, camera, pt);
	}

	/**
	 * Redraws with the new biome tints once the schematic stopped moving, not on every step of a move, and only if a
	 * color is different there.
	 */
	private void checkMoved() {
		if (tints.isEmpty())
			return;
		Matrix4fc current = localToWorld.get();
		if (current.equals(tintedAt, 1e-3f))
			return;
		if (!current.equals(movedTo, 1e-3f)) {
			movedTo.set(current);
			movedAt = Util.getMillis();
		} else if (Util.getMillis() - movedAt > TINT_REDRAW_DELAY_MS) {
			if (tintsDifferAt(current))
				changed = true;
			else
				tintedAt.set(current);
		}
	}

	private boolean tintsDifferAt(Matrix4fc localToWorld) {
		RenderLevel level =
			new RenderLevel(schematic, Minecraft.getInstance().level, new Matrix4f(localToWorld), anchor, tints);
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		for (Tint tint : tints)
			if (level.tintAt(pos.set(tint.pos()), tint.resolver()) != tint.color())
				return true;
		return false;
	}

	private void renderBlockEntities(PoseStack ms, SubmitNodeCollector collector, CameraRenderState cameraState,
		Vec3 camera, float pt) {
		var dispatcher = Minecraft.getInstance()
			.getBlockEntityRenderDispatcher();
		renderedBlockEntities.removeIf(blockEntity -> {
			BlockEntityRenderer<BlockEntity, BlockEntityRenderState> renderer = dispatcher.getRenderer(blockEntity);
			if (renderer == null)
				return false;
			BlockPos pos = blockEntity.getBlockPos();
			ms.pushPose();
			ms.translate(pos.getX(), pos.getY(), pos.getZ());
			try {
				BlockEntityRenderState state = renderer.createRenderState();
				renderer.extractRenderState(blockEntity, state, pt, camera, null);
				state.lightCoords = LightCoordsUtil.FULL_BRIGHT;
				renderer.submit(state, ms, collector, cameraState);
				return false;
			} catch (Exception e) {
				// Some renderers expect a real level, don't try them again
				SchematicCannon.LOGGER.debug("Could not render block entity in schematic preview", e);
				return true;
			} finally {
				ms.popPose();
			}
		});
	}

	protected void redraw() {
		close();
		tints.clear();

		Minecraft mc = Minecraft.getInstance();
		BlockStateModelSet models = mc.getModelManager()
			.getBlockStateModelSet();
		ambientOcclusion = mc.options.ambientOcclusion()
			.get();
		cutoutLeaves = mc.options.cutoutLeaves()
			.get();
		ModelBlockRenderer blockRenderer = new ModelBlockRenderer(ambientOcclusion, true, mc.getBlockColors());
		FluidRenderer fluidRenderer = new FluidRenderer(mc.getModelManager()
			.getFluidStateModelSet());
		BlockQuadOutput output = (x, y, z, quad, instance) -> putBlockQuad(getMesh(quad.materialInfo()
			.layer()), x, y, z, quad, instance);
		BlockQuadOutput solidOutput =
			(x, y, z, quad, instance) -> putBlockQuad(getMesh(ChunkSectionLayer.SOLID), x, y, z, quad, instance);
		tintedAt.set(localToWorld.get());
		movedTo.set(tintedAt);
		BlockAndTintGetter level = new RenderLevel(schematic, mc.level, new Matrix4f(tintedAt), anchor, tints);
		BlockPos.MutableBlockPos mutableBlockPos = new BlockPos.MutableBlockPos();
		BoundingBox bounds = schematic.getBounds();

		schematic.renderMode = true;
		for (BlockPos localPos : BlockPos.betweenClosed(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(),
			bounds.maxY(), bounds.maxZ())) {
			BlockPos pos = mutableBlockPos.setWithOffset(localPos, anchor);
			BlockState state = schematic.getBlockState(pos);
			// Water and lava, also of waterlogged blocks; vanilla passes the position within the chunk section, which
			// is not where the block is in the schematic
			FluidState fluid = state.getFluidState();
			if (!fluid.isEmpty())
				fluidRenderer.tesselate(level, pos, (layer, x, y, z, quad, tint, brightness, light) -> putFluidQuad(
					getMesh(layer), localPos.getX(), localPos.getY(), localPos.getZ(), quad, tint, brightness, light), state,
					fluid);
			if (state.getRenderShape() != RenderShape.MODEL)
				continue;
			blockRenderer.tesselateBlock(ModelBlockRenderer.forceOpaque(cutoutLeaves, state) ? solidOutput : output,
				localPos.getX(), localPos.getY(), localPos.getZ(), level, pos, state, models.get(state), state.getSeed(pos));
		}
		schematic.renderMode = false;
	}

	/**
	 * Where the layer's vertices are written.
	 */
	private VertexConsumer getMesh(ChunkSectionLayer layer) {
		return meshes.computeIfAbsent(layer, $ -> new SchematicMesh(switch (layer) {
			case SOLID -> RenderTypes.solidMovingBlock();
			case CUTOUT -> RenderTypes.cutoutMovingBlock();
			case TRANSLUCENT -> PreviewRenderTypes.translucent();
		}))
			.vertices();
	}

	/**
	 * Writes a quad of the block model at the position, with the tint and shading the block renderer worked out: what
	 * {@link VertexConsumer#putBakedQuad} does for a pose.
	 */
	private static void putBlockQuad(VertexConsumer mesh, float x, float y, float z, BakedQuad quad,
		QuadInstance instance) {
		int lightEmission = quad.materialInfo()
			.lightEmission();
		for (int vertex = 0; vertex < 4; vertex++)
			putVertex(mesh, x, y, z, quad, vertex, ARGB.scaleRGB(instance.getColor(), instance.getBrightness(vertex)),
				instance.overlayCoords(), instance.getLightCoordsWithEmission(vertex, lightEmission));
	}

	/**
	 * Writes a quad of the fluid in the block at the position. These quads have no material.
	 *
	 * @param brightness the shading of the face, from 0 to 255
	 */
	private static void putFluidQuad(VertexConsumer mesh, float x, float y, float z, BakedQuad quad, int tint,
		int brightness, int light) {
		int color = ARGB.scaleRGB(tint, brightness);
		for (int vertex = 0; vertex < 4; vertex++)
			putVertex(mesh, x, y, z, quad, vertex, color, OverlayTexture.NO_OVERLAY, light);
	}

	private static void putVertex(VertexConsumer mesh, float x, float y, float z, BakedQuad quad, int vertex, int color,
		int overlay, int light) {
		Vector3fc position = quad.position(vertex);
		long uv = quad.packedUV(vertex);
		Vector3fc normal = quad.direction()
			.getUnitVec3f();
		mesh.addVertex(position.x() + x, position.y() + y, position.z() + z, color, UVPair.unpackU(uv),
			UVPair.unpackV(uv), overlay, light, normal.x(), normal.y(), normal.z());
	}

	/**
	 * Frees the meshes' buffers on the GPU.
	 */
	@Override
	public void close() {
		meshes.values()
			.forEach(SchematicMesh::close);
		meshes.clear();
	}

	/**
	 * Client-side view of the schematic for block tessellation: full bright, tinted by the biomes of the real level.
	 *
	 * @param tints gets the biome colors that are looked up
	 */
	private record RenderLevel(SchematicLevel schematic, BlockAndTintGetter level, Matrix4fc localToWorld,
		BlockPos anchor, List<Tint> tints) implements BlockAndTintGetter {
		@Override
		public CardinalLighting cardinalLighting() {
			return level.cardinalLighting();
		}

		@Override
		public int getBlockTint(BlockPos pos, ColorResolver color) {
			int tint = tintAt(pos, color);
			tints.add(new Tint(pos.asLong(), color, tint));
			return tint;
		}

		/**
		 * The biome color where the schematic's position is shown in the real level.
		 */
		int tintAt(BlockPos pos, ColorResolver color) {
			Vector3f world = localToWorld.transformPosition(pos.getX() - anchor.getX() + .5f,
				pos.getY() - anchor.getY() + .5f, pos.getZ() - anchor.getZ() + .5f, new Vector3f());
			return level.getBlockTint(BlockPos.containing(world.x, world.y, world.z), color);
		}

		@Override
		public LevelLightEngine getLightEngine() {
			return LevelLightEngine.EMPTY;
		}

		@Override
		public int getBrightness(LightLayer layer, BlockPos pos) {
			return 15;
		}

		@Override
		public BlockEntity getBlockEntity(BlockPos pos) {
			return schematic.getBlockEntity(pos);
		}

		@Override
		public BlockState getBlockState(BlockPos pos) {
			return schematic.getBlockState(pos);
		}

		@Override
		public FluidState getFluidState(BlockPos pos) {
			return schematic.getFluidState(pos);
		}

		@Override
		public int getHeight() {
			return schematic.getHeight();
		}

		@Override
		public int getMinY() {
			return schematic.getMinY();
		}
	}

}
