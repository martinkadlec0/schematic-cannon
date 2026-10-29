package net.harou.schematiccannon.table;

import org.jetbrains.annotations.Nullable;

import net.fabricmc.fabric.api.menu.v1.ExtendedMenuProvider;
import net.harou.schematiccannon.foundation.MenuOpenData;
import net.harou.schematiccannon.foundation.SyncedBlockEntity;
import net.harou.schematiccannon.registry.ModBlockEntityTypes;
import net.harou.schematiccannon.registry.ModItems;
import net.harou.schematiccannon.util.Lang;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Clearable;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public class SchematicTableBlockEntity extends SyncedBlockEntity
	implements ExtendedMenuProvider<MenuOpenData>, Clearable {

	public SchematicTableInventory inventory;
	/** The file being uploaded, null if there is none */
	@Nullable
	public String uploadingSchematic;
	public float uploadingProgress;
	private boolean syncNeeded;

	public class SchematicTableInventory extends SimpleContainer {
		public SchematicTableInventory() {
			super(2);
		}

		@Override
		public void setChanged() {
			super.setChanged();
			SchematicTableBlockEntity.this.setChanged();
		}

		@Override
		public boolean canPlaceItem(int slot, ItemStack stack) {
			return slot == 0 && (stack.is(ModItems.EMPTY_SCHEMATIC) || stack.is(ModItems.SCHEMATIC_AND_PEN)
				|| stack.is(ModItems.SCHEMATIC));
		}
	}

	public SchematicTableBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntityTypes.SCHEMATIC_TABLE, pos, state);
		inventory = new SchematicTableInventory();
	}

	@Override
	protected void read(ValueInput input, boolean clientPacket) {
		// Only the slots that hold something are stored
		inventory.clearContent();
		ContainerHelper.loadAllItems(input.childOrEmpty("Inventory"), inventory.getItems());

		if (!clientPacket)
			return;
		uploadingSchematic = input.getString("Schematic")
			.orElse(null);
		uploadingProgress = input.getFloatOr("Progress", 0);
	}

	@Override
	protected void write(ValueOutput output, boolean clientPacket) {
		ContainerHelper.saveAllItems(output.child("Inventory"), inventory.getItems());

		if (clientPacket && isUploading()) {
			output.putString("Schematic", uploadingSchematic);
			output.putFloat("Progress", uploadingProgress);
		}
	}

	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		if (level != null)
			Containers.dropContents(level, pos, inventory);
	}

	@Override
	public void clearContent() {
		inventory.clearContent();
	}

	/**
	 * The upload state is synced from here and not where it changes: a block update is dropped while the chunk does
	 * not tick, which an upload can outlast, and this runs again once it does.
	 */
	public void tick() {
		if (syncNeeded) {
			syncNeeded = false;
			sendData();
		}
	}

	public boolean isUploading() {
		return uploadingSchematic != null;
	}

	/**
	 * Whether an upload can start: none is running, the input slot holds an item to write on and the output slot has
	 * room for the result.
	 */
	public boolean canStartUpload() {
		ItemStack input = inventory.getItem(0);
		ItemStack output = inventory.getItem(1);
		return !isUploading() && !input.isEmpty() && output.isEmpty();
	}

	/**
	 * @return the item the upload takes from the input slot
	 */
	public ItemStack startUpload(String schematic) {
		uploadingProgress = 0;
		uploadingSchematic = schematic;
		syncNeeded = true;
		// Empty schematics stack, the others are single items
		return inventory.removeItem(0, 1);
	}

	/**
	 * Puts back what an upload that was not completed took, see {@link #startUpload}. Dropped if the input slot holds
	 * something else by now.
	 */
	public void giveBack(ItemStack stack) {
		ItemStack input = inventory.getItem(0);
		if (input.isEmpty())
			inventory.setItem(0, stack);
		else if (ItemStack.isSameItemSameComponents(input, stack)
			&& input.getCount() + stack.getCount() <= input.getMaxStackSize()) {
			input.grow(stack.getCount());
			inventory.setChanged();
		} else
			Containers.dropItemStack(level, worldPosition.getX() + .5, worldPosition.getY() + 1, worldPosition.getZ() + .5,
				stack);
	}

	public void setUploadProgress(float progress) {
		uploadingProgress = progress;
		syncNeeded = true;
	}

	public void finishUpload() {
		uploadingProgress = 0;
		uploadingSchematic = null;
		syncNeeded = true;
	}

	@Override
	public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
		return new SchematicTableMenu(id, inv, this);
	}

	@Override
	public MenuOpenData getScreenOpeningData(ServerPlayer player) {
		return MenuOpenData.of(this);
	}

	@Override
	public Component getDisplayName() {
		return Lang.translate("gui.schematicTable.title");
	}
}
