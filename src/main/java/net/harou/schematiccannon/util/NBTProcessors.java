package net.harou.schematiccannon.util;

import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.SignText;

/**
 * Strips block entity / item data that players should not be able to smuggle into the world through schematics.
 */
public final class NBTProcessors {

	private NBTProcessors() {
	}

	/**
	 * The data of a sign that is safe to print: a copy that can't run commands with operator permissions. Null if the
	 * sign is to be printed blank, because its text has click events or can't be decoded.
	 *
	 * @param data the saved data of a sign block entity
	 */
	@Nullable
	public static CompoundTag processSign(CompoundTag data, HolderLookup.Provider registries) {
		for (String key : List.of("front_text", "back_text")) {
			if (!data.contains(key))
				continue;
			SignText text = data.read(key, SignText.CODEC, registries.createSerializationContext(NbtOps.INSTANCE))
				.orElse(null);
			if (text == null)
				return null;
			for (boolean filtered : new boolean[] { false, true })
				for (Component component : text.getMessages(filtered))
					if (textComponentHasClickEvent(component))
						return null;
		}
		CompoundTag copy = data.copy();
		// Lets signs run commands and resolve selectors with operator permissions
		copy.remove("allow_op_features");
		return copy;
	}

	public static boolean textComponentHasClickEvent(Component component) {
		for (Component sibling : component.getSiblings())
			if (textComponentHasClickEvent(sibling))
				return true;
		return component.getStyle()
			.getClickEvent() != null;
	}

	/**
	 * The item the cannon puts into an item frame or onto an armor stand in place of the schematic's item: without its
	 * unsafe components, see {@link #withUnsafeComponentsDiscarded}. Maps, written books and enchanted books are
	 * nothing without theirs (a schematic has the number of a map, not what is on it, and in another world that number
	 * is another map), so their blank item stands in for them: it shows where one belongs, and exists in survival.
	 */
	public static ItemStack asPrinted(ItemStack stack) {
		if (stack.is(Items.FILLED_MAP))
			return new ItemStack(Items.MAP, stack.getCount());
		if (stack.is(Items.WRITTEN_BOOK))
			return new ItemStack(Items.WRITABLE_BOOK, stack.getCount());
		if (stack.is(Items.ENCHANTED_BOOK))
			return new ItemStack(Items.BOOK, stack.getCount());
		return withUnsafeComponentsDiscarded(stack);
	}

	/**
	 * Drops the unsafe components the stack adds or removes. Default components of the item stay untouched.
	 */
	public static ItemStack withUnsafeComponentsDiscarded(ItemStack stack) {
		DataComponentPatch patch = stack.getComponentsPatch();
		if (patch.isEmpty())
			return stack;
		return new ItemStack(stack.typeHolder(), stack.getCount(), patch.forget(NBTProcessors::isUnsafeItemComponent));
	}

	public static boolean isUnsafeItemComponent(DataComponentType<?> component) {
		return !component.equals(DataComponents.ENCHANTMENTS) && !component.equals(DataComponents.POTION_CONTENTS)
			&& !component.equals(DataComponents.DAMAGE) && !component.equals(DataComponents.CUSTOM_NAME);
	}

}
