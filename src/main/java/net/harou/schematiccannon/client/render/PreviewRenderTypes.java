package net.harou.schematiccannon.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;

import net.harou.schematiccannon.SchematicCannon;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlas;

/**
 * Render types of schematic previews that vanilla has no match for.
 */
public class PreviewRenderTypes {

	/**
	 * Vanilla's pipeline for translucent blocks that are not terrain, but without writing depth. With classic
	 * transparency the translucent blocks of a preview are drawn before the translucent terrain: writing depth, the
	 * preview's water or glass would hide all water and glass of the world behind it, e.g. everything around a player
	 * standing in the preview's water. The quads of the preview are sorted back to front, so they don't need the depth
	 * among themselves.
	 */
	private static final RenderPipeline TRANSLUCENT_PIPELINE = RenderPipelines.register(RenderPipeline.builder(
		RenderPipelines.BLOCK_SNIPPET)
		.withLocation(SchematicCannon.asResource("pipeline/schematic_preview_translucent"))
		.withShaderDefine("ALPHA_CUTOUT", 0.1F)
		.withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
		.withDepthStencilState(new DepthStencilState(DepthStencilState.DEFAULT.depthTest(), false))
		.build());

	/** Like {@link net.minecraft.client.renderer.rendertype.RenderTypes#translucentMovingBlock()} otherwise */
	private static final RenderType TRANSLUCENT = RenderType.create("schematic_preview_translucent", RenderSetup.builder(
		TRANSLUCENT_PIPELINE)
		.useLightmap()
		.withTexture("Sampler0", TextureAtlas.LOCATION_BLOCKS, () -> RenderSystem.getSamplerCache()
			.getSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE, FilterMode.LINEAR, FilterMode.NEAREST, true))
		.sortOnUpload()
		.setOitPipelines(RenderPipelines.OIT_TRANSLUCENT_BLOCK)
		.createRenderSetup());

	/**
	 * Registers the pipelines. Has to run while the mod is initialized, before the game compiles its pipelines.
	 */
	public static void init() {
	}

	public static RenderType translucent() {
		return TRANSLUCENT;
	}

}
