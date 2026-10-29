package net.harou.schematiccannon.schematic;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.stream.LongStream;

import com.mojang.serialization.Codec;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;

/**
 * The blocks a frozen print placed so far, which are settled once it is over. The cannon saves them with every save of
 * its chunk while it prints, and a large print places far too many to write each position every time: they are kept as
 * one bit per block of the 16x16x16 sections the print reached.
 */
public class FrozenBlocks {

	private static final int WORDS = SectionPos.SECTION_BLOCK_COUNT / Long.SIZE;

	/** Saved as one section after the other: its position, then its bits */
	public static final Codec<FrozenBlocks> CODEC = Codec.LONG_STREAM.xmap(FrozenBlocks::new, FrozenBlocks::save);

	/** From the bottom up, the way the cannon prints */
	private static final Comparator<Long> BOTTOM_UP = Comparator.<Long>comparingInt(section -> SectionPos.y(section))
		.thenComparingInt(section -> SectionPos.z(section))
		.thenComparingInt(section -> SectionPos.x(section));

	/** The bits of each section by its position; a block's bit counts along x, then z, then y */
	private final Long2ObjectMap<long[]> sections = new Long2ObjectOpenHashMap<>();

	public FrozenBlocks() {
	}

	private FrozenBlocks(LongStream saved) {
		long[] values = saved.toArray();
		for (int i = 0; i < values.length; i += 1 + WORDS)
			sections.put(values[i], Arrays.copyOfRange(values, i + 1, i + 1 + WORDS));
	}

	private LongStream save() {
		return sections.long2ObjectEntrySet()
			.stream()
			.flatMapToLong(section -> LongStream.concat(LongStream.of(section.getLongKey()),
				Arrays.stream(section.getValue())));
	}

	public void add(BlockPos pos) {
		long section = SectionPos.asLong(pos);
		long[] bits = sections.get(section);
		if (bits == null) {
			bits = new long[WORDS];
			sections.put(section, bits);
		}
		int bit = SectionPos.sectionRelative(pos.getY()) << 8 | SectionPos.sectionRelative(pos.getZ()) << 4
			| SectionPos.sectionRelative(pos.getX());
		bits[bit >> 6] |= 1L << (bit & 63);
	}

	public boolean isEmpty() {
		return sections.isEmpty();
	}

	public void clear() {
		sections.clear();
	}

	/**
	 * The positions as {@link BlockPos#asLong()}, section by section from the bottom up, and in each section in the
	 * order the cannon prints: along x, then z, then y.
	 */
	public LongStream positions() {
		return sections.keySet()
			.longStream()
			.boxed()
			.sorted(BOTTOM_UP)
			.flatMapToLong(section -> positions(section, sections.get((long) section)));
	}

	private static LongStream positions(long section, long[] bits) {
		int x = SectionPos.sectionToBlockCoord(SectionPos.x(section));
		int y = SectionPos.sectionToBlockCoord(SectionPos.y(section));
		int z = SectionPos.sectionToBlockCoord(SectionPos.z(section));
		return BitSet.valueOf(bits)
			.stream()
			.mapToLong(bit -> BlockPos.asLong(x + (bit & 15), y + (bit >> 8), z + (bit >> 4 & 15)));
	}

}
