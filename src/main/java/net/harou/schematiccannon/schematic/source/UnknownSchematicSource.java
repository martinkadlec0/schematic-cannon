package net.harou.schematiccannon.schematic.source;

import java.util.function.Consumer;

import net.harou.schematiccannon.util.Lang;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Stands in for a source that is not registered, e.g. after the mod that made the schematic was removed. Such a
 * schematic is not valid (see {@link net.harou.schematiccannon.schematic.SchematicItem#isValid}): it can't be shown,
 * printed or copied, but it is kept as it is, so it works again once its mod is back.
 */
class UnknownSchematicSource implements SchematicSource {

	@Override
	public StructureTemplate load(ServerLevel level, ItemStack stack) {
		return new StructureTemplate();
	}

	@Override
	public String cacheKey(ItemStack stack) {
		return "unknown:" + SchematicSources.getId(stack);
	}

	@Override
	public Component displayName(DataComponentGetter stack) {
		return Lang.translate("schematic.unknownSource", SchematicSources.getId(stack)
			.toString());
	}

	@Override
	public void addToTooltip(DataComponentGetter stack, Consumer<Component> tooltip) {
		tooltip.accept(displayName(stack).copy()
			.withStyle(ChatFormatting.RED));
	}

}
