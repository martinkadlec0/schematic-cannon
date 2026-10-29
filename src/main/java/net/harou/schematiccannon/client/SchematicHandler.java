package net.harou.schematiccannon.client;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4fc;

import com.mojang.blaze3d.vertex.PoseStack;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.client.gui.GuiTextures;
import net.harou.schematiccannon.client.outline.AABBOutline;
import net.harou.schematiccannon.client.render.ModBufferSource;
import net.harou.schematiccannon.client.render.ModRenderTypes;
import net.harou.schematiccannon.client.screen.ToolSelectionScreen;
import net.harou.schematiccannon.client.tools.DeployTool;
import net.harou.schematiccannon.client.tools.SchematicToolBase;
import net.harou.schematiccannon.client.tools.ToolType;
import net.harou.schematiccannon.network.SchematicPlacePacket;
import net.harou.schematiccannon.network.SchematicSyncPacket;
import net.harou.schematiccannon.registry.ModBlocks;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.harou.schematiccannon.schematic.SchematicItem;
import net.harou.schematiccannon.schematic.SchematicPlacement;
import net.harou.schematiccannon.schematic.level.SchematicLevel;
import net.harou.schematiccannon.util.Lang;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Vec3i;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Client state of the schematic in the player's main hand: preview, tools and syncing placement to the server.
 */
public class SchematicHandler {

	private static final int SYNC_DELAY = 10;
	/** Downloads that answer within this many ticks show no indicator, so it does not flicker */
	private static final int DOWNLOAD_INDICATOR_DELAY = 5;
	private static final int OUTLINE_COLOR = 0x6886c5;
	private static final int INVALID_OUTLINE_COLOR = 0xd04040;

	/** The cache key of the shown schematic's source */
	private String displayedSchematic;
	/** Deployed, but the template is still downloading */
	private boolean waitingForTemplate;
	private final ActionBarMessages messages = new ActionBarMessages();
	private final PendingSyncs pendingSyncs = new PendingSyncs();

	/** Why the server would not print the schematic at serverCheckedPlacement, null if it would */
	@Nullable
	private Component serverPlacementProblem;
	/** What the server's answer is for; it doesn't count for anything else, e.g. once the schematic was moved or turned */
	@Nullable
	private SchematicPlacement serverCheckedPlacement;
	/** Why the deployed schematic may not be printed: the source's client check (see {@link ClientPlacementChecks}), else the server's */
	@Nullable
	private Component deployedProblem;
	/** Why the schematic may not be deployed where the deploy tool would put it, from the client check */
	@Nullable
	private Component previewProblem;
	private SchematicTransformation transformation;
	private AABB bounds;
	private boolean deployed;
	private boolean active;
	private SchematicToolBase currentTool;

	private int syncCooldown;
	private int activeHotbarSlot;
	private ItemStack activeSchematicItem;
	private AABBOutline outline;

	/**
	 * The preview built last. It is kept when the schematic is put away, so selecting it again shows it right away.
	 */
	@Nullable
	private Preview preview;
	/** Whether the preview is of the shown schematic, and not one kept from before */
	private boolean previewShown;
	private ToolSelectionScreen selectionScreen;
	private boolean toolMenuKeyDown;
	private boolean creative;

	/**
	 * A schematic's blocks placed in a level of their own, as they are and mirrored, with the renderers drawing them.
	 * The mirrored ones are only built once they are shown.
	 */
	private class Preview {
		final StructureTemplate template;
		final Level level;
		final Map<Mirror, SchematicRenderer> renderers = new EnumMap<>(Mirror.class);

		Preview(StructureTemplate template, Level level, SchematicLevel placed) {
			this.template = template;
			this.level = level;
			renderers.put(Mirror.NONE, new SchematicRenderer(placed, SchematicHandler.this::getLocalToWorld));
		}

		SchematicRenderer renderer(Mirror mirror) {
			return renderers.computeIfAbsent(mirror, $ -> {
				Vec3i size = template.getSize();
				BlockPos pos = mirror == Mirror.FRONT_BACK ? BlockPos.ZERO.east(size.getX() - 1)
					: BlockPos.ZERO.south(size.getZ() - 1);
				SchematicLevel mirrored = new SchematicLevel(level);
				template.placeInWorld(mirrored, pos, pos, new StructurePlaceSettings().setMirror(mirror),
					mirrored.getRandom(), Block.UPDATE_CLIENTS);
				return new SchematicRenderer(mirrored, SchematicHandler.this::getLocalToWorld);
			});
		}
	}

	public SchematicHandler() {
		currentTool = ToolType.DEPLOY;
		showTools(List.of(ToolType.DEPLOY), ToolType.DEPLOY);
		transformation = new SchematicTransformation();
	}

	public void tick() {
		Minecraft mc = Minecraft.getInstance();
		LocalPlayer player = mc.player;
		pendingSyncs.tick(player.getInventory());
		ItemStack stack = mc.gameMode.getPlayerMode() == GameType.SPECTATOR ? null : findBlueprintInHand(player);
		int slot = player.getInventory()
			.getSelectedSlot();

		// Switched to another item, slot or schematic: the previous one keeps its pending changes. The same stack can
		// become another schematic, as a tool of another mod may change it in place.
		if (active && (stack == null || slot != activeHotbarSlot || player.isCreative() != creative
			|| !SchematicItem.getSource(stack)
				.cacheKey(stack)
				.equals(displayedSchematic)))
			deactivate(true);
		if (stack == null)
			return;
		if (active && stack != activeSchematicItem) {
			// The server corrected an outdated size (see SchematicDownloads): shown again, keeping a change of ours
			if (!showsSizeOf(stack))
				deactivate(true);
			// Another stack of the same schematic, e.g. a copy swapped into the slot, shows its own placement, as does a
			// placement set elsewhere, e.g. by a command. A stack the server replaced has the shown placement, as ours was
			// synced (see PendingSyncs); while a change of ours is not, it wins.
			else if (syncCooldown == 0 && !showsPlacementOf(stack))
				deactivate(false);
		}

		// The client stack is replaced whenever the server syncs it
		activeSchematicItem = stack;
		if (!active)
			init(player, stack, slot);
		transformation.tick();
		if (waitingForTemplate)
			tickDownload();

		boolean keyDown = mc.gui.screen() == null && ModKeys.TOOL_MENU.isDown();
		if (keyDown != toolMenuKeyDown)
			onToolMenuKey(keyDown);

		if (syncCooldown > 0)
			syncCooldown--;
		if (syncCooldown == 1)
			sync();

		selectionScreen.update();
		currentTool.updateSelection();
		updatePlacementProblem();
	}

	/**
	 * Checks where the schematic is deployed and where the deploy tool would put it, which may both be shown at once, and
	 * shows the problem with the one the player is placing.
	 */
	private void updatePlacementProblem() {
		BlockPos previewTarget = currentTool instanceof DeployTool deployTool ? deployTool.getDeployTarget() : null;
		previewProblem = previewTarget == null ? null : checkOnClient(transformation.anchorFor(previewTarget));
		// The client check covers the schematic while it moves, the server's answer the synced placement
		Component deployedClientProblem = deployed ? checkOnClient(transformation.getAnchor()) : null;
		deployedProblem = deployedClientProblem != null ? deployedClientProblem
			: deployed && serverPlacementProblem != null && transformation.getPlacement()
				.equals(serverCheckedPlacement)
				? serverPlacementProblem : null;

		// Not known before the template is here
		messages.tick(waitingForTemplate ? null : previewTarget != null ? previewProblem : deployedProblem);
	}

	@Nullable
	private Component checkOnClient(BlockPos anchor) {
		// Runs every tick, so nothing is worked out for a source without a check
		if (!ClientPlacementChecks.hasCheck(activeSchematicItem))
			return null;
		return ClientPlacementChecks.check(activeSchematicItem, transformation.placementAt(anchor)
			.worldBounds(activeSchematicItem.get(ModDataComponents.SCHEMATIC_BOUNDS)));
	}

	private void init(LocalPlayer player, ItemStack stack, int slot) {
		loadSettings(stack);
		displayedSchematic = SchematicItem.getSource(stack)
			.cacheKey(stack);
		// Selecting the schematic again retries a failed download; start it early, so it is there when deployed
		ClientSchematicCache cache = SchematicCannonClient.SCHEMATIC_CACHE;
		cache.clearFailure(displayedSchematic);
		StructureTemplate cached = cache.get(displayedSchematic, slot);
		// The stack's size is outdated, e.g. another copy got the file uploaded again: downloading it again makes the
		// server correct it (see SchematicDownloads)
		if (cached != null && !cached.getSize()
			.equals(stack.get(ModDataComponents.SCHEMATIC_BOUNDS))) {
			cache.invalidate(displayedSchematic);
			cache.get(displayedSchematic, slot);
		}
		activeHotbarSlot = slot;
		creative = player.isCreative();
		active = true;
		serverPlacementProblem = null;
		deployedProblem = null;
		previewProblem = null;
		messages.onSchematicShown();
		// Asks the server to check the placement, right away: it was just read from this stack, and a later sync could
		// land on another copy of the schematic swapped into the slot meanwhile
		if (deployed)
			sync();
		if (deployed) {
			setupRenderer();
			// Keeps the tool, e.g. when the schematic changed while it was being used
			List<SchematicToolBase> tools = ToolType.getTools(stack, creative);
			showTools(tools, tools.contains(currentTool) ? currentTool : ToolType.MOVE);
		} else
			showTools(List.of(ToolType.DEPLOY), ToolType.DEPLOY);
	}

	/**
	 * Puts the tools into the tool bar and equips the given one, or the first if it is not among them.
	 */
	private void showTools(List<SchematicToolBase> tools, SchematicToolBase equipped) {
		selectionScreen = new ToolSelectionScreen(tools, equipped, this::equip);
	}

	/**
	 * Shows the preview of the shown schematic once its template is here, building it unless it is the one kept.
	 */
	private void setupRenderer() {
		previewShown = false;
		Level clientWorld = Minecraft.getInstance().level;
		StructureTemplate schematic = SchematicCannonClient.SCHEMATIC_CACHE.get(displayedSchematic, activeHotbarSlot);
		// Until it is downloaded the outline shows the size, and the tools already work on it
		waitingForTemplate = schematic == null;
		if (schematic == null)
			return;
		if (schematic.getSize()
			.equals(Vec3i.ZERO))
			return;

		// Selected again, the preview is still there. Not after its schematic changed: the cache makes a new template
		// whenever it is downloaded again.
		if (preview == null || preview.template != schematic || preview.level != clientWorld) {
			dropPreview();
			SchematicLevel w = new SchematicLevel(clientWorld);
			try {
				schematic.placeInWorld(w, BlockPos.ZERO, BlockPos.ZERO, new StructurePlaceSettings(), w.getRandom(),
					Block.UPDATE_CLIENTS);
			} catch (Exception e) {
				Minecraft.getInstance().player.sendSystemMessage(Lang.translate("schematic.error"));
				SchematicCannon.LOGGER.error("Failed to load Schematic for Previewing", e);
				return;
			}
			preview = new Preview(schematic, clientWorld, w);
		}
		previewShown = true;
	}

	/**
	 * Builds the preview once the template arrived, and shows the download in the action bar while it takes long.
	 */
	private void tickDownload() {
		ClientSchematicCache cache = SchematicCannonClient.SCHEMATIC_CACHE;
		switch (cache.getStatus(displayedSchematic)) {
			case READY -> {
				setupRenderer();
				messages.clearDownloadMessage();
			}
			case FAILED -> {
				waitingForTemplate = false;
				messages.showDownloadMessage(Lang.translate("schematic.downloadFailed")
					.withStyle(ChatFormatting.RED), ActionBarMessages.EVENT_TICKS);
			}
			case DOWNLOADING -> {
				// Asks again, in case the download was dropped, e.g. by a cache reset
				cache.get(displayedSchematic, activeHotbarSlot);
				// Lasts while the download is running
				if (cache.getDownloadTicks(displayedSchematic) > DOWNLOAD_INDICATOR_DELAY)
					messages.showDownloadMessage(Lang.translate("schematic.downloading",
						(int) (cache.getProgress(displayedSchematic) * 100)), 2);
			}
		}
	}

	/**
	 * Maps the preview's schematic coordinates to the world, like the transformation applied when rendering.
	 */
	private Matrix4fc getLocalToWorld() {
		PoseStack ms = new PoseStack();
		transformation.applyTransformations(ms, Vec3.ZERO, 1);
		return ms.last()
			.pose();
	}

	/**
	 * Frees the kept preview, which holds on to the level it was built in and to buffers on the GPU.
	 */
	private void dropPreview() {
		previewShown = false;
		if (preview == null)
			return;
		preview.renderers.values()
			.forEach(SchematicRenderer::close);
		preview = null;
	}

	/**
	 * Stops showing the schematic.
	 *
	 * @param syncPending send placement changes that are still waiting for the sync delay
	 */
	private void deactivate(boolean syncPending) {
		if (syncPending && syncCooldown > 0) {
			// The selected slot may hold another item by now
			int slot = findActiveItemSlot();
			if (slot != -1)
				sync(slot);
		}
		active = false;
		waitingForTemplate = false;
		toolMenuKeyDown = false;
		syncCooldown = 0;
		activeSchematicItem = null;
		displayedSchematic = null;
		// The preview is kept for when its schematic is shown again
		previewShown = false;
	}

	/**
	 * Drops all state of the current world, e.g. on disconnect.
	 */
	public void reset() {
		deactivate(false);
		dropPreview();
		pendingSyncs.clear();
	}

	/**
	 * The preview holds on to the level it was built in.
	 */
	public void onLevelChange() {
		deactivate(true);
		dropPreview();
	}

	/**
	 * Submits the schematic preview to the world's render queue, so it is drawn together with entities.
	 */
	public void renderSchematic(PoseStack ms, SubmitNodeCollector collector, CameraRenderState cameraState, Vec3 camera,
		float pt) {
		if (!active || !deployed || !previewShown)
			return;

		ms.pushPose();
		transformation.applyTransformations(ms, camera, pt);
		boolean lr = transformation.getScaleLR()
			.getValue(pt) < 0;
		boolean fb = transformation.getScaleFB()
			.getValue(pt) < 0;
		// Mirrored both ways is drawn as a half turn of the unmirrored one, see SchematicTransformation
		Mirror mirror = lr && !fb ? Mirror.LEFT_RIGHT : fb && !lr ? Mirror.FRONT_BACK : Mirror.NONE;
		preview.renderer(mirror)
			.render(ms, collector, cameraState, camera, pt);
		ms.popPose();
	}

	/**
	 * Draws outlines and tool overlays on top of the world.
	 */
	public void renderOverlays(PoseStack ms, ModBufferSource buffer, Vec3 camera, float pt) {
		if (!active)
			return;

		ms.pushPose();
		currentTool.renderTool(ms, buffer, camera, pt);
		ms.popPose();

		ms.pushPose();
		transformation.applyTransformations(ms, camera, pt);
		currentTool.renderOnSchematic(ms, buffer, pt);
		ms.popPose();
	}

	/**
	 * Draws the schematic's bounds in the pose's coordinates, for the tools.
	 *
	 * @param faces     whether the faces are drawn too, checkered
	 * @param highlight the face drawn stronger than the others, if any
	 */
	public void renderOutline(PoseStack ms, ModBufferSource buffer, int color, boolean faces,
		@Nullable Direction highlight, float pt) {
		outline.getParams()
			.colored(color)
			.lineWidth(1 / 16f)
			.withFaceTexture(faces ? ModRenderTypes.CHECKERED : null)
			.highlightFace(highlight);
		outline.render(ms, buffer, Vec3.ZERO, pt);
	}

	public void updateRenderers() {
		if (preview != null)
			preview.renderers.values()
				.forEach(SchematicRenderer::update);
	}

	public void renderOverlay(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		if (!active)
			return;
		float pt = deltaTracker.getGameTimeDeltaPartialTick(false);
		renderHotbarSlotOverlay(graphics);
		selectionScreen.renderPassive(graphics, pt);
	}

	private void renderHotbarSlotOverlay(GuiGraphicsExtractor graphics) {
		int x = graphics.guiWidth() / 2 - 88;
		int y = graphics.guiHeight() - 19;
		x += 20 * activeHotbarSlot;
		GuiTextures.SCHEMATIC_SLOT.render(graphics, x, y);
		// Upstream drew the highlight behind the hotbar items; the 2D HUD has no depth, so draw the item again on top
		Minecraft mc = Minecraft.getInstance();
		graphics.item(mc.player, activeSchematicItem, x, y, activeHotbarSlot + 1);
		graphics.itemDecorations(mc.font, activeSchematicItem, x, y);
	}

	public boolean onUse() {
		if (!active)
			return false;
		Minecraft mc = Minecraft.getInstance();
		if (mc.player.isShiftKeyDown())
			return false;
		if (mc.hitResult instanceof BlockHitResult blockHitResult
			&& mc.level.getBlockState(blockHitResult.getBlockPos())
				.is(ModBlocks.SCHEMATICANNON))
			return false;
		return currentTool.handleRightClick();
	}

	private void onToolMenuKey(boolean pressed) {
		toolMenuKeyDown = pressed;
		if (pressed && !selectionScreen.focused)
			selectionScreen.focused = true;
		if (!pressed && selectionScreen.focused) {
			selectionScreen.focused = false;
			selectionScreen.onClose();
		}
	}

	/**
	 * Whether the mouse wheel is used for the tools right now, so vanilla must not get it.
	 */
	public boolean wantsScroll() {
		return active && (selectionScreen.focused || ModKeys.sprintKeyDown() && currentTool.usesMouseWheel());
	}

	public boolean mouseScrolled(int delta) {
		if (!active)
			return false;

		if (selectionScreen.focused) {
			selectionScreen.cycle(delta);
			return true;
		}
		if (ModKeys.sprintKeyDown())
			return currentTool.handleMouseWheel(delta);
		return false;
	}

	@Nullable
	private ItemStack findBlueprintInHand(Player player) {
		ItemStack stack = player.getMainHandItem();
		return SchematicItem.isValid(stack) ? stack : null;
	}

	public void markDirty() {
		syncCooldown = SYNC_DELAY;
	}

	public void sync() {
		if (activeSchematicItem != null)
			sync(activeHotbarSlot);
	}

	private void sync(int slot) {
		SchematicPlacement placement = transformation.getPlacement();
		int syncId = ThreadLocalRandom.current()
			.nextInt();
		ClientPlayNetworking.send(new SchematicSyncPacket(slot, deployed, placement, syncId));
		ItemStack stack = Minecraft.getInstance().player.getInventory()
			.getItem(slot);
		if (SchematicItem.isValid(stack))
			pendingSyncs.sent(slot, stack, syncId, deployed, placement);
	}

	/**
	 * The inventory slot of the schematic this handler showed, or -1 if it is gone. A stack the server replaced is only
	 * recognised in its hotbar slot: elsewhere a schematic with the same cache key may be a copy (see the cloning
	 * recipe), whose own placement must not be overwritten.
	 */
	private int findActiveItemSlot() {
		Inventory inventory = Minecraft.getInstance().player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++)
			if (inventory.getItem(i) == activeSchematicItem)
				return i;
		return showsSchematic(inventory.getItem(activeHotbarSlot)) ? activeHotbarSlot : -1;
	}

	/**
	 * Whether the shown schematic's cache key matches.
	 */
	public boolean showsSchematic(Predicate<String> keys) {
		return active && displayedSchematic != null && keys.test(displayedSchematic);
	}

	private boolean showsSchematic(ItemStack stack) {
		return SchematicItem.isValid(stack) && displayedSchematic.equals(SchematicItem.getSource(stack)
			.cacheKey(stack));
	}

	public void equip(SchematicToolBase tool) {
		this.currentTool = tool;
		currentTool.init();
	}

	public void loadSettings(ItemStack blueprint) {
		StructurePlaceSettings settings = SchematicItem.getSettings(blueprint);
		transformation = new SchematicTransformation();

		deployed = blueprint.getOrDefault(ModDataComponents.SCHEMATIC_DEPLOYED, false);
		BlockPos anchor = blueprint.getOrDefault(ModDataComponents.SCHEMATIC_ANCHOR, BlockPos.ZERO);
		Vec3i size = blueprint.get(ModDataComponents.SCHEMATIC_BOUNDS);
		bounds = new AABB(0, 0, 0, size.getX(), size.getY(), size.getZ());
		outline = new AABBOutline(bounds);
		transformation.init(anchor, settings, bounds);
	}

	/**
	 * Deploys the schematic where the transformation has it, e.g. after a tool moved it there, and has that synced.
	 */
	public void deploy() {
		if (!active)
			return;
		activeSchematicItem.set(ModDataComponents.SCHEMATIC_DEPLOYED, true);
		activeSchematicItem.set(ModDataComponents.SCHEMATIC_ANCHOR, transformation.getAnchor());
		markDirty();
		if (!deployed)
			showTools(ToolType.getTools(activeSchematicItem, creative), ToolType.MOVE);
		deployed = true;
		// The server checks the new placement once it is synced
		serverPlacementProblem = null;
		setupRenderer();
	}

	public String getCurrentSchematicName() {
		return activeSchematicItem != null ? SchematicItem.getSource(activeSchematicItem)
			.displayName(activeSchematicItem)
			.getString() : "-";
	}

	public void printInstantly() {
		// The server prints this stack, so it needs the placement that is shown, which may not be synced yet
		ItemStack print = activeSchematicItem.copy();
		print.set(ModDataComponents.SCHEMATIC_DEPLOYED, true);
		transformation.getPlacement()
			.applyTo(print);
		ClientPlayNetworking.send(new SchematicPlacePacket(print));
		// Undeploy, keeping the placement for the next deploy
		deployed = false;
		sync();
		// Shown again undeployed on the next tick
		deactivate(false);
	}

	public boolean isActive() {
		return active;
	}

	public AABB getBounds() {
		return bounds;
	}

	public SchematicTransformation getTransformation() {
		return transformation;
	}

	public boolean isDeployed() {
		return deployed;
	}

	public ItemStack getActiveSchematicItem() {
		return activeSchematicItem;
	}

	/** Whether the preview has the stack's size */
	private boolean showsSizeOf(ItemStack stack) {
		Vec3i size = stack.get(ModDataComponents.SCHEMATIC_BOUNDS);
		return size != null && size.getX() == bounds.getXsize() && size.getY() == bounds.getYsize()
			&& size.getZ() == bounds.getZsize();
	}

	/** Whether the stack is placed where the preview shows it */
	private boolean showsPlacementOf(ItemStack stack) {
		if (stack.getOrDefault(ModDataComponents.SCHEMATIC_DEPLOYED, false) != deployed)
			return false;
		return !deployed || SchematicPlacement.of(stack)
			.equals(transformation.getPlacement());
	}

	/**
	 * The server's check of the synced placement, shown with a red outline and the reason in the action bar. Only an
	 * answer for the placement shown now counts: not for an earlier one, or another copy of the schematic.
	 */
	public void onPlacementChecked(String key, SchematicPlacement checked, @Nullable Component problem) {
		if (active && deployed && key.equals(displayedSchematic) && checked.equals(transformation.getPlacement())) {
			serverPlacementProblem = problem;
			serverCheckedPlacement = checked;
		}
	}

	/**
	 * Shows a tool's message in the action bar for a while, e.g. a value the player just changed with it. It comes
	 * before the download and placement problems, see {@link ActionBarMessages}.
	 */
	public void showToolMessage(Component message) {
		messages.showToolMessage(message);
	}

	/**
	 * Color of the deployed schematic's outline.
	 */
	public int getOutlineColor() {
		return deployedProblem != null ? INVALID_OUTLINE_COLOR : OUTLINE_COLOR;
	}

	/**
	 * Color of the outline the deploy tool shows at the cursor.
	 */
	public int getPreviewOutlineColor() {
		return previewProblem != null ? INVALID_OUTLINE_COLOR : OUTLINE_COLOR;
	}

}
