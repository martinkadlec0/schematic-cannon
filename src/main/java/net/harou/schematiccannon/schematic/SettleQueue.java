package net.harou.schematiccannon.schematic;

import java.util.stream.LongStream;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.harou.schematiccannon.util.BlockHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Blocks of a print waiting for what it skipped when it placed them, a limited number per tick so a large print doesn't
 * freeze the server: those of a frozen print are settled (see
 * {@link BlockHelper#settleSchematicBlock(Level, BlockPos)}), those of a normal print only update their neighbors (see
 * {@link BlockHelper#updateSchematicNeighbors}). Positions in unloaded chunks wait until they are loaded again.
 */
public class SettleQueue {

	/** What a queue runs at each of its positions */
	@FunctionalInterface
	public interface Action {
		void run(Level level, BlockPos pos);
	}

	/** Blocks settled per tick at most */
	public static final int PER_TICK = 1024;
	/** How often positions waiting for their chunk are tried again */
	private static final int RETRY_TICKS = 100;

	private final LongArrayList queue = new LongArrayList();
	/** The next position of the queue; settled ones are dropped all at once when the queue is done */
	private int head;
	private final LongArrayList waiting = new LongArrayList();
	private final Action action;

	public SettleQueue(Action action) {
		this.action = action;
	}

	public void addAll(LongStream positions) {
		positions.forEach(queue::add);
	}

	public boolean isEmpty() {
		return head >= queue.size() && waiting.isEmpty();
	}

	/** The positions still to settle, e.g. to save them */
	public LongStream positions() {
		return LongStream.concat(queue.longStream()
			.skip(head), waiting.longStream());
	}

	public void clear() {
		queue.clear();
		head = 0;
		waiting.clear();
	}

	/**
	 * Settles up to {@link #PER_TICK} blocks.
	 *
	 * @return whether blocks were settled (not only left waiting for their chunk), so the positions still to settle
	 *         changed
	 */
	public boolean tick(Level level) {
		if (head >= queue.size()) {
			queue.clear();
			head = 0;
			if (!waiting.isEmpty() && level.getGameTime() % RETRY_TICKS == 0) {
				queue.addAll(waiting);
				waiting.clear();
			}
		}
		int end = Math.min(queue.size(), head + PER_TICK);
		boolean settled = false;
		for (; head < end; head++) {
			long position = queue.getLong(head);
			BlockPos pos = BlockPos.of(position);
			if (level.isLoaded(pos)) {
				action.run(level, pos);
				settled = true;
			} else
				waiting.add(position);
		}
		return settled;
	}

}
