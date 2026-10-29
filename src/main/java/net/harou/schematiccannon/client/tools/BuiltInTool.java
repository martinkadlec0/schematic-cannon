package net.harou.schematiccannon.client.tools;

import java.util.ArrayList;
import java.util.List;

import net.harou.schematiccannon.client.ModKeys;
import net.harou.schematiccannon.client.gui.Icons;
import net.harou.schematiccannon.util.Lang;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

/**
 * A tool of this mod: its name and description come from its lang keys, its icon from the icon atlas.
 */
abstract class BuiltInTool extends SchematicToolBase {

	private final String langId;
	private final Icons icon;

	/**
	 * @param name the tool's part of its lang keys
	 */
	BuiltInTool(String name, Icons icon) {
		this.langId = "schematic.tool." + name;
		this.icon = icon;
	}

	@Override
	public Component getDisplayName() {
		return Lang.translate(langId);
	}

	@Override
	public List<Component> getDescription() {
		List<Component> lines = new ArrayList<>();
		for (int i = 0; i < 4; i++)
			lines.add(Lang.translate(langId + ".description." + i, ModKeys.getSprintKeyName(),
				ModKeys.getUseKeyName()));
		return lines;
	}

	@Override
	public void renderIcon(GuiGraphicsExtractor graphics, int x, int y, int color) {
		icon.render(graphics, x, y, color);
	}

}
