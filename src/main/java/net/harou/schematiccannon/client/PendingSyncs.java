package net.harou.schematiccannon.client;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.harou.schematiccannon.schematic.SchematicItem;
import net.harou.schematiccannon.schematic.SchematicPlacement;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/**
 * The placements synced to the server that it hasn't answered yet, by inventory slot. Until its answer to the latest
 * arrives, the stack in the slot is kept at that placement, see {@link #tick}.
 */
class PendingSyncs {

	/** How long the answer to a sync is waited for, e.g. in case the server had another item in the slot */
	private static final int ANSWER_TIMEOUT = 200;

	private final Int2ObjectMap<PendingSync> pendingSyncs = new Int2ObjectOpenHashMap<>();

	/** The latest sync of a slot's schematic, until the server's answer to it arrives */
	private static class PendingSync {
		/** The schematic's cache key */
		String schematic;
		/** Of all syncs since the last answer, the latest last */
		final IntList ids = new IntArrayList();
		boolean deployed;
		SchematicPlacement placement;
		int ticksLeft;

		void applyTo(ItemStack stack) {
			stack.set(ModDataComponents.SCHEMATIC_DEPLOYED, deployed);
			placement.applyTo(stack);
		}
	}

	/**
	 * Notes a sync that was sent for the schematic in the slot, and puts its placement on the stack.
	 *
	 * @param stack  the schematic in the slot
	 * @param syncId the id sent with the sync
	 */
	void sent(int slot, ItemStack stack, int syncId, boolean deployed, SchematicPlacement placement) {
		String schematic = SchematicItem.getSource(stack)
			.cacheKey(stack);
		PendingSync pending = pendingSyncs.computeIfAbsent(slot, s -> new PendingSync());
		// Earlier ids were for another schematic swapped into the slot, whose stack must not get this placement
		if (!schematic.equals(pending.schematic))
			pending.ids.clear();
		pending.schematic = schematic;
		pending.ids.add(syncId);
		pending.deployed = deployed;
		pending.placement = placement;
		pending.ticksLeft = ANSWER_TIMEOUT;
		// Same as the server does, so a re-init before its answer arrives shows this placement; without the id, which
		// tells the answer apart
		pending.applyTo(stack);
	}

	/**
	 * Keeps the placements of our syncs on their stacks until the server answers the latest. It answers in order, each
	 * with the id of the sync (see {@link ModDataComponents#SCHEMATIC_SYNC_ID}); a stack with an earlier id is the answer
	 * to an earlier sync, which would show where the schematic was a moment ago, so it gets the latest placement again.
	 * Stacks with other ids are not ours: another copy swapped into the slot, or a placement set elsewhere after the
	 * answer, e.g. by a command.
	 */
	void tick(Inventory inventory) {
		pendingSyncs.int2ObjectEntrySet()
			.removeIf(entry -> {
				PendingSync pending = entry.getValue();
				ItemStack stack = inventory.getItem(entry.getIntKey());
				Integer syncId = stack.get(ModDataComponents.SCHEMATIC_SYNC_ID);
				if (syncId != null && syncId == pending.ids.getInt(pending.ids.size() - 1))
					return true;
				if (syncId != null && pending.ids.contains(syncId.intValue()))
					pending.applyTo(stack);
				return --pending.ticksLeft <= 0;
			});
	}

	void clear() {
		pendingSyncs.clear();
	}

}
