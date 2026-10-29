package net.harou.schematiccannon.client.render;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;

import net.fabricmc.fabric.api.client.rendering.v1.FeatureRendererRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;

/**
 * Draws {@link SchematicMesh}es from their own vertex buffers, with the pipeline, textures and uniforms of their render
 * type: what {@link net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer} does with the vertices written
 * into the frame's buffer.
 */
public class SchematicMeshRenderer implements FeatureRenderer<SchematicMeshRenderer.Submit> {

	public static final FeatureRendererType<Submit> TYPE = FeatureRendererType.create("Schematic Cannon Preview");

	/** The draws of the groups prepared for this frame, by the group's index */
	private final List<List<Draw>> groups = new ArrayList<>();

	/**
	 * @param offset the translation of the mesh, relative to the camera
	 */
	public record Submit(SchematicMesh mesh, Vector3f offset) implements SubmitNode {
		@Override
		public FeatureRendererType<Submit> featureType() {
			return TYPE;
		}
	}

	/**
	 * @param sortedIndices drawing the quads back to front, null to draw them in the order of the vertex buffer
	 */
	private record Draw(SchematicMesh mesh, PreparedRenderType renderType, @Nullable GpuBuffer sortedIndices) {
	}

	/**
	 * Has to run before the game creates its renderers, i.e. while the mod is initialized.
	 */
	public static void register() {
		FeatureRendererRegistry.register(TYPE, SchematicMeshRenderer::new);
	}

	@Override
	public void prepareGroup(FeatureFrameContext context, List<Submit> submits, boolean strictlyOrdered) {
		boolean classicTransparency = !Minecraft.getInstance().gameRenderer.useImprovedTransparency();
		List<Draw> draws = new ArrayList<>(submits.size());
		for (Submit submit : submits) {
			SchematicMesh mesh = submit.mesh();
			RenderType renderType = mesh.renderType();
			PreparedRenderType prepared = renderType.prepare();
			// As RenderType#prepare writes them for the block render types, but with the translation of the mesh
			GpuBufferSlice transforms = RenderSystem.getDynamicUniforms()
				.writeTransform(RenderSystem.getModelViewMatrixCopy(), new Vector4f(1, 1, 1, 1), submit.offset(),
					new Matrix4f());
			// Quads are sorted when vanilla would sort them, see RenderTypeFeatureRenderer
			GpuBuffer sortedIndices = renderType.sortOnUpload() && classicTransparency
				? mesh.sortedIndices(submit.offset(), RenderSystem.getProjectionType()
					.vertexSorting())
				: null;
			if (sortedIndices == null)
				RenderSystem.getSequentialBuffer(renderType.primitiveTopology())
					.requestIndexCount(mesh.indexCount());
			draws.add(new Draw(mesh, new PreparedRenderType(prepared.name(), prepared.pipeline(),
				prepared.oitPipelineSet(), transforms, prepared.scissorState(), prepared.textures()), sortedIndices));
		}
		groups.add(draws);
	}

	@Override
	public void executeGroup(FeatureFrameContext context, @Nullable OitStage stage, RenderPass renderPass,
		int groupIndex, List<Submit> submits, boolean strictlyOrdered) {
		for (Draw draw : groups.get(groupIndex)) {
			SchematicMesh mesh = draw.mesh();
			PrimitiveTopology topology = mesh.renderType()
				.primitiveTopology();
			// The shared index buffer has its final size and type only now, see StagedVertexBuffer#getExecuteInfo
			StagedVertexBuffer.ExecuteInfo info = draw.sortedIndices() != null
				? new StagedVertexBuffer.ExecuteInfo(mesh.vertexBuffer(), draw.sortedIndices(), mesh.sortedIndexType(), 0,
					0, mesh.indexCount(), topology)
				: new StagedVertexBuffer.ExecuteInfo(mesh.vertexBuffer(), null, RenderSystem.getSequentialBuffer(topology)
					.type(), 0, 0, mesh.indexCount(), topology);
			if (stage != null)
				draw.renderType()
					.drawFromBufferOit(info, stage, renderPass);
			else
				draw.renderType()
					.drawFromBuffer(info, renderPass);
		}
	}

	@Override
	public void finishExecute(FeatureFrameContext context) {
		groups.clear();
	}

}
