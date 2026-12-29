package net.harou.schematiccannon.client.render;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;

import net.harou.schematiccannon.SchematicCannon;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.pipeline.variant.BlockRenderPipelineVariant;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlas;

/**
 * Render types of schematic previews that vanilla has no match for.
 */
public class PreviewRenderTypes {

	/**
	 * Vanilla's pipeline for translucent blocks that are not terrain (see
	 * {@link RenderPipelines#block(RenderPipelines.BlockParameters)}), but without writing depth. With classic
	 * transparency the translucent blocks of a preview are drawn before the translucent terrain: writing depth, the
	 * preview's water or glass would hide all water and glass of the world behind it, e.g. everything around a player
	 * standing in the preview's water. The quads of the preview are sorted back to front, so they don't need the depth
	 * among themselves.
	 * <p>
	 * The game compiles it when it is first drawn with.
	 */
	private static final RenderPipeline TRANSLUCENT_PIPELINE = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
		.withLocation(SchematicCannon.asResource("pipeline/schematic_preview_translucent"))
		.withBindGroupLayout(BindGroupLayouts.PROJECTION)
		.withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
		.withBindGroupLayout(BindGroupLayouts.FOG)
		.withBindGroupLayout(BindGroupLayouts.SAMPLER0)
		.withBindGroupLayout(BindGroupLayouts.SAMPLER2)
		.withVertexBinding(0, DefaultVertexFormat.BLOCK)
		.withPrimitiveTopology(PrimitiveTopology.QUADS)
		.withVertexShader("core/block")
		.withFragmentShader("core/block")
		.withShaderDefine("ALPHA_CUTOUT", BlockRenderPipelineVariant.TRANSLUCENT.alphaCutoutThreshold())
		.withColorTargetState(BlockRenderPipelineVariant.TRANSLUCENT.nonOitColorTargetState())
		.withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
		.build();

	/**
	 * Like {@link net.minecraft.client.renderer.rendertype.RenderTypes#translucentMovingBlock()} otherwise, also drawn
	 * with vanilla's pipelines under improved transparency, which don't write depth either
	 */
	private static final RenderType TRANSLUCENT = RenderType.create("schematic_preview_translucent", RenderSetup.builder(
		stage -> stage == null ? TRANSLUCENT_PIPELINE
			: RenderPipelines.block(new RenderPipelines.BlockParameters(BlockRenderPipelineVariant.TRANSLUCENT, stage)))
		.useLightmap()
		.withTexture("Sampler0", TextureAtlas.LOCATION_BLOCKS, () -> RenderSystem.getSamplerCache()
			.getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.NEAREST, true))
		.sortOnUpload()
		.createRenderSetup());

	public static RenderType translucent() {
		return TRANSLUCENT;
	}

}
