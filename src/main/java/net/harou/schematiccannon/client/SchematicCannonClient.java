package net.harou.schematiccannon.client;

import com.mojang.blaze3d.vertex.PoseStack;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.model.loading.v1.ModelLoadingPlugin;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelSubmitContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.item.v1.ItemComponentTooltipProviderRegistry;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.client.gui.ItemDescriptions;
import net.harou.schematiccannon.client.gui.TooltipHelper;
import net.harou.schematiccannon.client.outline.Outliner;
import net.harou.schematiccannon.client.render.ModBufferSource;
import net.harou.schematiccannon.client.render.SchematicMeshRenderer;
import net.harou.schematiccannon.client.screen.SchematicEditScreen;
import net.harou.schematiccannon.client.screen.SchematicTableScreen;
import net.harou.schematiccannon.client.screen.SchematicannonScreen;
import net.harou.schematiccannon.network.ConfigSyncPacket;
import net.harou.schematiccannon.network.SchematicCacheResetPacket;
import net.harou.schematiccannon.network.SchematicDownloadPacket;
import net.harou.schematiccannon.network.SchematicPlacementPacket;
import net.harou.schematiccannon.registry.ModBlockEntityTypes;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.harou.schematiccannon.registry.ModMenuTypes;
import net.harou.schematiccannon.schematic.source.SchematicSources;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.core.WritableRegistry;
import net.minecraft.client.core.registries.BuiltInClientRegistries;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.phys.Vec3;

public class SchematicCannonClient implements ClientModInitializer {

	public static final ClientSchematicLoader SCHEMATIC_SENDER = new ClientSchematicLoader();
	public static final ClientSchematicCache SCHEMATIC_CACHE = new ClientSchematicCache();
	public static final SchematicHandler SCHEMATIC_HANDLER = new SchematicHandler();
	public static final SchematicAndPenHandler SCHEMATIC_AND_PEN_HANDLER = new SchematicAndPenHandler();

	@Override
	public void onInitializeClient() {
		// Have to be registered while the mod is initialized
		SchematicMeshRenderer.register();
		ModKeys.register();
		ItemDescriptions.register();
		// Tooltips are built from the components, so the lines hang on the marker every schematic item has; the
		// schematic's source adds them (see SchematicSource#addToTooltip), wrapped here as tooltips don't wrap long lines
		ItemComponentTooltipProviderRegistry.addLast(ModDataComponents.SCHEMATIC,
			marker -> (context, tooltip, flag, components) -> SchematicSources.get(components)
				.addToTooltip(components, line -> TooltipHelper.wrap(line, tooltip)));

		WritableRegistry<MenuScreens.ScreenConstructor<?, ?>> menuScreens =
			(WritableRegistry<MenuScreens.ScreenConstructor<?, ?>>) BuiltInClientRegistries.MENU_SCREEN;
		MenuScreens.register(menuScreens, ModMenuTypes.SCHEMATICANNON, SchematicannonScreen::new);
		MenuScreens.register(menuScreens, ModMenuTypes.SCHEMATIC_TABLE, SchematicTableScreen::new);
		BlockEntityRenderers.register(
			(WritableRegistry<BlockEntityRendererProvider<?, ?>>) BuiltInClientRegistries.BLOCK_ENTITY_RENDERER,
			ModBlockEntityTypes.SCHEMATICANNON, SchematicannonRenderer::new);
		ModelLoadingPlugin.register(SchematicannonRenderer::registerModels);

		ClientPlayNetworking.registerGlobalReceiver(ConfigSyncPacket.TYPE, (packet, context) -> packet.apply());
		ClientPlayNetworking.registerGlobalReceiver(SchematicDownloadPacket.TYPE,
			(packet, context) -> SCHEMATIC_CACHE.onPart(packet));
		ClientPlayNetworking.registerGlobalReceiver(SchematicPlacementPacket.TYPE,
			(packet, context) -> SCHEMATIC_HANDLER.onPlacementChecked(packet.key(), packet.placement(), packet.reason()
				.orElse(null)));
		ClientPlayNetworking.registerGlobalReceiver(SchematicCacheResetPacket.TYPE, (packet, context) -> {
			SCHEMATIC_CACHE.invalidate(packet::matches);
			// Shown again with the new template on the next tick
			if (SCHEMATIC_HANDLER.showsSchematic(packet::matches))
				SCHEMATIC_HANDLER.onLevelChange();
		});

		ClientPlayConnectionEvents.DISCONNECT.register(
			(handler, client) -> client.execute(SchematicCannonClient::resetSession));
		// A server can send the client back to configuration without a disconnect (e.g. a proxy switching servers): the
		// world that follows is another one too. Called from the network thread.
		ClientConfigurationConnectionEvents.START.register(
			(handler, client) -> client.execute(SchematicCannonClient::resetSession));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
			SCHEMATIC_HANDLER.onLevelChange();
			SCHEMATIC_AND_PEN_HANDLER.reset();
		});
		ClientTickEvents.END_CLIENT_TICK.register(SchematicCannonClient::onTick);
		LevelRenderEvents.COLLECT_SUBMITS.register(SchematicCannonClient::onRenderSchematic);
		LevelRenderEvents.COLLECT_SUBMITS.register(SchematicCannonClient::onRenderOverlays);
		HudElementRegistry.attachElementAfter(VanillaHudElements.HOTBAR, SchematicCannon.asResource("schematic_tools"),
			SCHEMATIC_HANDLER::renderOverlay);

		ResourceLoader.get(PackType.CLIENT_RESOURCES)
			.registerReloadListener(SchematicCannon.asResource("schematic_renderers"),
				(ResourceManagerReloadListener) resourceManager -> SCHEMATIC_HANDLER.updateRenderers());
	}

	/** Drops everything that belongs to the server the client was playing on */
	private static void resetSession() {
		SCHEMATIC_SENDER.cancelUploads();
		SCHEMATIC_CACHE.clear();
		SCHEMATIC_HANDLER.reset();
		SCHEMATIC_AND_PEN_HANDLER.reset();
		Outliner.getInstance()
			.clear();
	}

	private static void onTick(Minecraft mc) {
		if (mc.level == null || mc.player == null)
			return;
		SCHEMATIC_SENDER.tick();
		SCHEMATIC_CACHE.tick();
		SCHEMATIC_AND_PEN_HANDLER.tick();
		SCHEMATIC_HANDLER.tick();
		Outliner.getInstance()
			.tickOutlines();
	}

	private static void onRenderSchematic(LevelSubmitContext context) {
		CameraRenderState cameraState = context.levelState().cameraRenderState;
		SCHEMATIC_HANDLER.renderSchematic(context.poseStack(), context.submitNodeCollector(), cameraState, cameraState.pos,
			context.levelState().worldPartialTicks);
	}

	private static void onRenderOverlays(LevelSubmitContext context) {
		PoseStack ms = context.poseStack();
		ModBufferSource buffer = ModBufferSource.getInstance();
		buffer.begin();
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float pt = context.levelState().worldPartialTicks;

		SCHEMATIC_HANDLER.renderOverlays(ms, buffer, camera, pt);
		Outliner.getInstance()
			.renderOutlines(ms, buffer, camera, pt);
		buffer.submit(context.submitNodeCollector());
	}

	/**
	 * Called by the input mixins when the "Use" key or button is pressed. Returns true if the press was consumed.
	 */
	public static boolean onUse() {
		if (Minecraft.getInstance().gui.screen() != null)
			return false;
		return SCHEMATIC_HANDLER.onUse() || SCHEMATIC_AND_PEN_HANDLER.onUse();
	}

	/**
	 * Called by the mouse handler mixin before vanilla gets the scroll event.
	 */
	public static boolean wantsScroll() {
		return Minecraft.getInstance().gui.screen() == null
			&& (SCHEMATIC_HANDLER.wantsScroll() || SCHEMATIC_AND_PEN_HANDLER.wantsScroll());
	}

	/**
	 * Called by the mouse handler mixin with whole scroll steps.
	 */
	public static void onMouseScrolled(int delta) {
		if (!SCHEMATIC_HANDLER.mouseScrolled(delta))
			SCHEMATIC_AND_PEN_HANDLER.mouseScrolled(delta);
	}

	public static void openSchematicEditScreen() {
		Minecraft.getInstance()
			.gui.setScreen(new SchematicEditScreen());
	}

}
