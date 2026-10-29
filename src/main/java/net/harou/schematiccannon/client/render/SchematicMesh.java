package net.harou.schematiccannon.client.render;

import java.nio.ByteBuffer;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.lwjgl.system.MemoryUtil;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.CompactVectorArray;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.vertex.VertexFormat;

import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;

/**
 * The blocks of a schematic preview in one render layer. While the preview stands still they are drawn from a vertex
 * buffer on the GPU, so their vertices are not written again each frame. Only the order of a translucent layer's quads
 * is still worked out again whenever the camera moves, under classic transparency.
 * <p>
 * The block shader takes the vertex positions as relative to the camera, for the fog, before it applies the model-view
 * matrix. So the buffer holds the vertices turned and scaled like the preview, and only the preview's translation is
 * applied when drawing, as the model offset. While the preview turns or flips, the vertices are written into the
 * frame's buffer instead, like any other custom geometry.
 */
public class SchematicMesh implements AutoCloseable {

	private final RenderType renderType;
	private final VertexRecorder vertices = new VertexRecorder();

	@Nullable
	private GpuBuffer vertexBuffer;
	/** How the vertices in the buffer are turned and scaled */
	private final Matrix3f uploadedTurn = new Matrix3f();
	private int indexCount;

	// Classic transparency draws the quads back to front
	/** The centers of the quads in the buffer */
	@Nullable
	private CompactVectorArray centroids;
	@Nullable
	private GpuBuffer sortedIndices;
	/** What the indices are sorted for: the preview's translation and the projection's order */
	private final Vector3f sortedAt = new Vector3f();
	@Nullable
	private VertexSorting sortedBy;

	public SchematicMesh(RenderType renderType) {
		this.renderType = renderType;
	}

	/**
	 * Where the blocks are tessellated into, in the schematic's coordinates.
	 */
	public VertexRecorder vertices() {
		return vertices;
	}

	/**
	 * Submits the mesh at the pose for this frame.
	 *
	 * @param standsStill the pose is turned and scaled like in the frame before, so a buffer uploaded for it is used for
	 *                    more than this frame
	 */
	public void submit(PoseStack ms, SubmitNodeCollector collector, boolean standsStill) {
		if (vertices.isEmpty())
			return;
		if (!standsStill) {
			collector.submitCustomGeometry(ms, renderType, vertices::renderInto);
			return;
		}

		Matrix4f pose = ms.last()
			.pose();
		Matrix3f turn = pose.get3x3(new Matrix3f());
		if (vertexBuffer == null || !turn.equals(uploadedTurn, 0))
			upload(turn);
		// The phases vanilla draws custom geometry of the render type in
		collector.submitCustom(
			renderType.hasBlending() ? SubmitRenderPhases.TRANSLUCENT_CUSTOM_GEOMETRY : SubmitRenderPhases.SOLID,
			new SchematicMeshRenderer.Submit(this, new Vector3f(pose.m30(), pose.m31(), pose.m32())));
	}

	private void upload(Matrix3f turn) {
		close();
		uploadedTurn.set(turn);
		PoseStack turned = new PoseStack();
		turned.mulPose(new Matrix4f().set3x3(turn));

		// The same bytes the frame's buffer would get, but for the translation
		VertexFormat format = renderType.format();
		try (ByteBufferBuilder bytes = ByteBufferBuilder.exactlySized(vertices.vertexCount() * format.getVertexSize())) {
			BufferBuilder builder = new BufferBuilder(bytes, renderType.primitiveTopology(), format);
			vertices.renderInto(turned.last(), builder);
			try (MeshData mesh = builder.buildOrThrow()) {
				indexCount = mesh.drawState()
					.indexCount();
				if (renderType.sortOnUpload()) {
					centroids = new CompactVectorArray(vertices.vertexCount() / 4);
					MeshData.decodeQuadCentroids(mesh.vertexBuffer(), vertices.vertexCount(), format, centroids, 0);
				}
				vertexBuffer = RenderSystem.getDevice()
					.createBuffer(() -> "Schematic preview vertex buffer", GpuBuffer.USAGE_VERTEX, mesh.vertexBuffer());
			}
		}
	}

	/**
	 * The index buffer drawing the quads back to front, as vanilla sorts the quads of a translucent render type when it
	 * uploads the frame's buffer. Sorted again only when the preview moved relative to the camera.
	 *
	 * @param offset  the preview's translation, relative to the camera
	 * @param sorting the order of the projection
	 */
	GpuBuffer sortedIndices(Vector3fc offset, VertexSorting sorting) {
		if (sortedIndices != null && sorting == sortedBy && sortedAt.equals(offset, 0))
			return sortedIndices;

		CompactVectorArray points = new CompactVectorArray(centroids.size());
		for (int i = 0; i < points.size(); i++)
			points.set(i, centroids.getX(i) + offset.x(), centroids.getY(i) + offset.y(), centroids.getZ(i) + offset.z());
		IndexType type = sortedIndexType();
		ByteBuffer data = MemoryUtil.memAlloc(indexCount * type.bytes);
		try {
			new MeshData.SortState(points, type).writeSortedIndexBuffer(data, sorting);
			data.flip();
			GpuDevice device = RenderSystem.getDevice();
			if (sortedIndices == null)
				sortedIndices = device.createBuffer(() -> "Schematic preview index buffer",
					GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, data);
			else
				device.createCommandEncoder()
					.writeToBuffer(sortedIndices.slice(), data);
		} finally {
			MemoryUtil.memFree(data);
		}
		sortedAt.set(offset);
		sortedBy = sorting;
		return sortedIndices;
	}

	IndexType sortedIndexType() {
		return IndexType.least(vertices.vertexCount());
	}

	RenderType renderType() {
		return renderType;
	}

	GpuBuffer vertexBuffer() {
		return vertexBuffer;
	}

	int indexCount() {
		return indexCount;
	}

	/**
	 * Frees the buffers on the GPU.
	 */
	@Override
	public void close() {
		if (vertexBuffer != null)
			vertexBuffer.close();
		if (sortedIndices != null)
			sortedIndices.close();
		vertexBuffer = null;
		sortedIndices = null;
		centroids = null;
	}

}
