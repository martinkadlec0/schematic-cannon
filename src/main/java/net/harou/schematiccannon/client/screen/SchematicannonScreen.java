package net.harou.schematiccannon.client.screen;

import static net.minecraft.ChatFormatting.BLUE;
import static net.minecraft.ChatFormatting.GRAY;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.harou.schematiccannon.client.ModKeys;
import net.harou.schematiccannon.cannon.SchematicannonBlockEntity;
import net.harou.schematiccannon.cannon.SchematicannonBlockEntity.ReplaceMode;
import net.harou.schematiccannon.cannon.SchematicannonMenu;
import net.harou.schematiccannon.client.gui.BaseContainerScreen;
import net.harou.schematiccannon.client.gui.GuiTextures;
import net.harou.schematiccannon.client.gui.Icons;
import net.harou.schematiccannon.client.gui.TooltipHelper;
import net.harou.schematiccannon.client.gui.TooltipHelper.Palette;
import net.harou.schematiccannon.client.gui.widget.IconButton;
import net.harou.schematiccannon.client.gui.widget.Indicator;
import net.harou.schematiccannon.client.gui.widget.Indicator.State;
import net.harou.schematiccannon.network.ConfigureSchematicannonPacket;
import net.harou.schematiccannon.network.ConfigureSchematicannonPacket.Option;
import net.harou.schematiccannon.registry.ModItems;
import net.harou.schematiccannon.util.Lang;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

public class SchematicannonScreen extends BaseContainerScreen<SchematicannonMenu> {

	private static final GuiTextures BG_BOTTOM = GuiTextures.SCHEMATICANNON_BOTTOM;
	private static final GuiTextures BG_TOP = GuiTextures.SCHEMATICANNON_TOP;
	// Dark ink on the paper background
	private static final int STATUS_COLOR = 0xFF2B2D3C;

	private final Component listPrinter = Lang.translate("gui.schematicannon.listPrinter");
	private static final String GUNPOWDER_LEVEL = "gui.schematicannon.gunpowderLevel";
	private static final String SHOTS_REMAINING = "gui.schematicannon.shotsRemaining";
	private static final String SHOW_SETTINGS = "gui.schematicannon.showOptions";
	private static final String SHOTS_REMAINING_WITH_BACKUP = "gui.schematicannon.shotsRemainingWithBackup";

	private static final String SLOT_GUNPOWDER = "gui.schematicannon.slot.gunpowder";
	private static final String SLOT_LIST_PRINTER = "gui.schematicannon.slot.listPrinter";
	private static final String SLOT_SCHEMATIC = "gui.schematicannon.slot.schematic";

	private final Component optionEnabled = Lang.translate("gui.schematicannon.optionEnabled");
	private final Component optionDisabled = Lang.translate("gui.schematicannon.optionDisabled");

	/**
	 * A placement option of the cannon.
	 *
	 * @param key     its name and description are translated from {@code gui.schematicannon.option.<key>}
	 * @param enabled whether the cannon has it on
	 */
	private record Setting(IconButton button, String key, BooleanSupplier enabled) {
	}

	/** The buttons of the settings panel, which are only visible while it is shown */
	private List<Setting> settings;

	protected IconButton playButton;
	protected Indicator playIndicator;
	protected IconButton pauseButton;
	protected Indicator pauseIndicator;
	protected IconButton resetButton;
	protected Indicator resetIndicator;

	private boolean showSettings;

	private final ItemStack renderedItem = new ItemStack(ModItems.SCHEMATICANNON);

	public SchematicannonScreen(SchematicannonMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, BG_TOP.getWidth(),
			BG_TOP.getHeight() + BG_BOTTOM.getHeight() + 2 + GuiTextures.PLAYER_INVENTORY.getHeight());
	}

	@Override
	protected void init() {
		setWindowOffset(-11, 0);
		super.init();

		int x = leftPos;
		int y = topPos;

		// Play Pause Stop
		playButton = new IconButton(x + 75, y + 85, Icons.I_PLAY, () -> sendOptionUpdate(Option.PLAY, true));
		playIndicator = new Indicator(x + 75, y + 79);
		pauseButton = new IconButton(x + 93, y + 85, Icons.I_PAUSE, () -> sendOptionUpdate(Option.PAUSE, true));
		pauseIndicator = new Indicator(x + 93, y + 79);
		resetButton = new IconButton(x + 111, y + 85, Icons.I_STOP, () -> sendOptionUpdate(Option.STOP, true));
		resetIndicator = new Indicator(x + 111, y + 79);
		addRenderableWidgets(playButton, playIndicator, pauseButton, pauseIndicator, resetButton, resetIndicator);

		addRenderableWidget(new IconButton(x + 180, y + 111, Icons.I_CONFIRM, this::onClose));

		IconButton showSettingsButton = new IconButton(x + 8, y + 111, Icons.I_PLACEMENT_SETTINGS, () -> {
			showSettings = !showSettings;
			settings.forEach(setting -> setting.button.setVisible(showSettings));
		});
		showSettingsButton.setToolTip(Lang.translate(SHOW_SETTINGS));
		addRenderableWidget(showSettingsButton);

		settings = List.of(
			replaceSetting(ReplaceMode.DONT_REPLACE, Option.DONT_REPLACE, Icons.I_DONT_REPLACE, "dontReplaceSolid"),
			replaceSetting(ReplaceMode.REPLACE_SOLID, Option.REPLACE_SOLID, Icons.I_REPLACE_SOLID, "replaceWithSolid"),
			replaceSetting(ReplaceMode.REPLACE_ANY, Option.REPLACE_ANY, Icons.I_REPLACE_ANY, "replaceWithAny"),
			replaceSetting(ReplaceMode.REPLACE_EMPTY, Option.REPLACE_EMPTY, Icons.I_REPLACE_EMPTY, "replaceWithEmpty"),
			new Setting(new IconButton(x + 111, y + 111, Icons.I_SKIP_MISSING,
				() -> sendOptionUpdate(Option.SKIP_MISSING, !menu.contentHolder.options.skipMissing())),
				"skipMissing", () -> menu.contentHolder.options.skipMissing()),
			new Setting(new IconButton(x + 135, y + 111, Icons.I_SKIP_BLOCK_ENTITIES,
				() -> sendOptionUpdate(Option.SKIP_BLOCK_ENTITIES, !menu.contentHolder.options.replaceBlockEntities())),
				"skipBlockEntities", () -> !menu.contentHolder.options.replaceBlockEntities()));
		for (Setting setting : settings) {
			setting.button.setVisible(showSettings);
			addRenderableWidget(setting.button);
		}
		containerTick();
	}

	/**
	 * One of the four settings for which blocks the cannon replaces; the cannon has exactly one of them on.
	 */
	private Setting replaceSetting(ReplaceMode mode, Option option, Icons icon, String key) {
		IconButton button = new IconButton(leftPos + 33 + mode.ordinal() * 18, topPos + 111, icon, () -> {
			if (menu.contentHolder.options.replaceMode() != mode)
				sendOptionUpdate(option, true);
		});
		return new Setting(button, key, () -> menu.contentHolder.options.replaceMode() == mode);
	}

	@Override
	protected void containerTick() {
		super.containerTick();

		SchematicannonBlockEntity be = menu.contentHolder;

		// The hovered setting says more while the tooltip key is held
		boolean detailed = ModKeys.tooltipKeyDown();
		for (Setting setting : settings) {
			IconButton button = setting.button;
			boolean enabled = setting.enabled.getAsBoolean();
			String key = "gui.schematicannon.option." + setting.key;
			button.green = enabled;
			button.setToolTip(Lang.translate(key));
			List<Component> tip = button.getToolTip();
			tip.add(TooltipHelper.holdShift(detailed));
			if (detailed && button.isHovered()) {
				tip.add((enabled ? optionEnabled : optionDisabled).plainCopy()
					.withStyle(enabled ? ChatFormatting.DARK_GREEN : ChatFormatting.RED));
				tip.addAll(TooltipHelper.cutTextComponent(Lang.translate(key + ".description"), Palette.ALL_GRAY));
			}
		}

		playIndicator.state = State.OFF;
		pauseIndicator.state = State.OFF;
		resetIndicator.state = State.OFF;

		switch (be.state) {
		case PAUSED -> {
			pauseIndicator.state = State.YELLOW;
			playButton.active = true;
			pauseButton.active = false;
			resetButton.active = true;
		}
		case RUNNING -> {
			playIndicator.state = State.GREEN;
			playButton.active = false;
			pauseButton.active = true;
			resetButton.active = true;
		}
		case STOPPED -> {
			resetIndicator.state = State.RED;
			playButton.active = true;
			pauseButton.active = false;
			resetButton.active = false;
		}
		}
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor graphics) {
		super.extractBackground(graphics);
		int invX = getLeftOfCentered(GuiTextures.PLAYER_INVENTORY.getWidth());
		int invY = topPos + BG_TOP.getHeight() + BG_BOTTOM.getHeight() + 2;
		renderPlayerInventory(graphics, invX, invY);

		int x = leftPos;
		int y = topPos;

		BG_TOP.render(graphics, x, y);
		BG_BOTTOM.render(graphics, x, y + BG_TOP.getHeight());
		GuiTextures.SCHEMATIC_TITLE.render(graphics, x, y - 2);

		SchematicannonBlockEntity be = menu.contentHolder;
		GuiTextures.SCHEMATICANNON_PROGRESS.renderPartial(graphics, x + 44, y + 64, Math.min(be.schematicProgress, 1));
		GuiTextures.SCHEMATICANNON_FUEL.renderPartial(graphics, x + 36, y + 19,
			be.remainingFuel / (float) be.getShotsPerGunpowder());
		GuiTextures.SCHEMATICANNON_CHECKLIST_PROGRESS.renderPartial(graphics, x + 154, y + 20, be.bookPrintingProgress);

		if (!be.inventory.getItem(0)
			.isEmpty())
			GuiTextures.SCHEMATICANNON_HIGHLIGHT.render(graphics, x + 10, y + 60);

		renderScaledItem(graphics, renderedItem, x + BG_TOP.getWidth(), y + BG_TOP.getHeight() + BG_BOTTOM.getHeight() - 48,
			5);

		graphics.text(font, title, x + (BG_TOP.getWidth() - 8 - font.width(title)) / 2, y + 2, 0xFF505050, false);

		Component msg = Lang.translate("schematicannon.status." + be.statusMsg);
		int stringWidth = font.width(msg);

		if (be.missingItem != null) {
			stringWidth += 16;
			graphics.item(be.missingItem, x + 128, y + 49);
		}

		graphics.text(font, msg, x + 103 - stringWidth / 2, y + 53, STATUS_COLOR, false);

		if ("schematicErrored".equals(be.statusMsg))
			graphics.text(font, Lang.translate("schematicannon.status.schematicErroredCheckLogs"),
				x + 103 - stringWidth / 2, y + 65, STATUS_COLOR, false);
	}

	@Override
	protected void renderForeground(GuiGraphicsExtractor graphics) {
		SchematicannonBlockEntity be = menu.contentHolder;
		int mouseX = graphics.mouseX();
		int mouseY = graphics.mouseY();

		GuiTextures fuel = GuiTextures.SCHEMATICANNON_FUEL;
		if (isHovering(36, 19, fuel.getWidth(), fuel.getHeight(), mouseX, mouseY))
			graphics.setComponentTooltipForNextFrame(font, getFuelLevelTooltip(be), mouseX, mouseY);

		SlotWidget hoveredSlot = getHoveredSlot();
		if (hoveredSlot != null && !hoveredSlot.slot()
			.hasItem()) {
			String key = switch (hoveredSlot.slot().index) {
			case 0 -> SLOT_SCHEMATIC;
			case 2 -> SLOT_LIST_PRINTER;
			case 4 -> SLOT_GUNPOWDER;
			default -> null;
			};
			if (key != null)
				graphics.setComponentTooltipForNextFrame(font,
					TooltipHelper.cutTextComponent(Lang.translate(key), Palette.GRAY_AND_BLUE), mouseX, mouseY);
		}

		if (be.missingItem != null && isHovering(128, 49, 16, 16, mouseX, mouseY))
			graphics.setTooltipForNextFrame(font, be.missingItem, mouseX, mouseY);

		if (isHovering(112, 19, 16, 16, mouseX, mouseY))
			graphics.setTooltipForNextFrame(font, listPrinter, mouseX, mouseY);

		super.renderForeground(graphics);
	}

	protected List<Component> getFuelLevelTooltip(SchematicannonBlockEntity be) {
		int shotsLeft = be.remainingFuel;
		int shotsLeftWithItems = shotsLeft + be.inventory.getItem(4)
			.getCount() * be.getShotsPerGunpowder();
		List<Component> tooltip = new ArrayList<>();

		int fillPercent = (int) ((be.remainingFuel / (float) be.getShotsPerGunpowder()) * 100);
		tooltip.add(Lang.translate(GUNPOWDER_LEVEL, fillPercent));
		tooltip.add(Lang.translate(SHOTS_REMAINING, Component.literal(Integer.toString(shotsLeft))
				.withStyle(BLUE))
			.withStyle(GRAY));
		if (shotsLeftWithItems != shotsLeft)
			tooltip.add(Lang.translate(SHOTS_REMAINING_WITH_BACKUP, Component.literal(Integer.toString(shotsLeftWithItems))
					.withStyle(BLUE))
				.withStyle(GRAY));

		return tooltip;
	}

	protected void sendOptionUpdate(Option option, boolean set) {
		ClientPlayNetworking.send(new ConfigureSchematicannonPacket(option, set));
	}

}
