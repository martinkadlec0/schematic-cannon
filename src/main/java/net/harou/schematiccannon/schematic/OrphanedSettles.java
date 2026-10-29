package net.harou.schematiccannon.schematic;

import java.util.stream.LongStream;

import com.mojang.serialization.Codec;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.util.BlockHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Settling and neighbor updates left over by Schematicannons that were broken before they finished them. The cannon is
 * gone, so its level keeps the positions (saved with the world, like the cannon's own queues) and the server works
 * through them, still a limited number of blocks per tick.
 */
public class OrphanedSettles extends SavedData {

	/** Blocks of frozen prints */
	private static final SavedDataType<OrphanedSettles> SETTLES = type("orphaned_settles",
		BlockHelper::settleSchematicBlock);
	/** Blocks of normal prints */
	private static final SavedDataType<OrphanedSettles> UPDATES = type("orphaned_updates",
		BlockHelper::updateSchematicNeighbors);

	private final SettleQueue queue;

	private OrphanedSettles(SettleQueue.Action action, LongStream positions) {
		queue = new SettleQueue(action);
		queue.addAll(positions);
	}

	private static SavedDataType<OrphanedSettles> type(String name, SettleQueue.Action action) {
		Codec<OrphanedSettles> codec = Codec.LONG_STREAM.xmap(positions -> new OrphanedSettles(action, positions),
			orphaned -> orphaned.queue.positions());
		// Without a data fixer, which Fabric allows for mods' saved data
		return new SavedDataType<>(SchematicCannon.asResource(name), () -> new OrphanedSettles(action,
			LongStream.empty()), codec, null);
	}

	/** Blocks of a frozen print still to settle */
	public static void addSettles(ServerLevel level, LongStream positions) {
		add(SETTLES, level, positions);
	}

	/** Blocks of a normal print whose neighbors are still to update */
	public static void addUpdates(ServerLevel level, LongStream positions) {
		add(UPDATES, level, positions);
	}

	private static void add(SavedDataType<OrphanedSettles> type, ServerLevel level, LongStream positions) {
		OrphanedSettles orphaned = level.getDataStorage()
			.computeIfAbsent(type);
		orphaned.queue.addAll(positions);
		orphaned.setDirty();
	}

	public static void tick(MinecraftServer server) {
		for (ServerLevel level : server.getAllLevels()) {
			tick(SETTLES, level);
			tick(UPDATES, level);
		}
	}

	private static void tick(SavedDataType<OrphanedSettles> type, ServerLevel level) {
		OrphanedSettles orphaned = level.getDataStorage()
			.get(type);
		if (orphaned != null && !orphaned.queue.isEmpty() && orphaned.queue.tick(level))
			orphaned.setDirty();
	}

}
