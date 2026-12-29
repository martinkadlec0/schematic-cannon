package net.harou.schematiccannon.schematic.source;

import java.lang.ref.SoftReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.harou.schematiccannon.util.Lang;
import net.harou.schematiccannon.util.SchematicFiles;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Schematics uploaded at the Schematic Table, read from the server's upload folder.
 */
public class FileSchematicSource implements SchematicSource {

	/** Parsed files kept at most; the least recently used goes first */
	private static final int MAX_PARSED = 8;

	/**
	 * A file as it was parsed. Held softly: parsed, a large schematic takes far more memory than its file, so it is
	 * dropped when memory runs short.
	 */
	private record Parsed(FileTime modified, long size, SoftReference<StructureTemplate> template) {
	}

	/**
	 * The files parsed last, so a schematic is not read, upgraded and parsed again for every preview a player asks for
	 * and every cannon that loads it. Only used while the file is unchanged.
	 */
	private final Map<Path, Parsed> parsed = new LinkedHashMap<>(16, 0.75f, true) {
		@Override
		protected boolean removeEldestEntry(Map.Entry<Path, Parsed> eldest) {
			return size() > MAX_PARSED;
		}
	};

	@Override
	public StructureTemplate load(ServerLevel level, ItemStack stack) {
		StructureTemplate t = StructureTemplate.EMPTY;
		String owner = stack.get(ModDataComponents.SCHEMATIC_OWNER);
		String schematic = stack.get(ModDataComponents.SCHEMATIC_FILE);

		if (owner == null || schematic == null || !schematic.endsWith(".nbt"))
			return t;

		try {
			Path path = SchematicFiles.uploadedFile(owner, schematic);
			if (path == null)
				return t;

			// Looked at before the file is read: if it changes meanwhile, the next load reads it again
			BasicFileAttributes file = Files.readAttributes(path, BasicFileAttributes.class);
			Parsed known = parsed.get(path);
			if (known != null && known.modified.equals(file.lastModifiedTime()) && known.size == file.size()) {
				StructureTemplate kept = known.template.get();
				if (kept != null)
					return kept;
			}

			CompoundTag nbt = NbtIo.readCompressed(path, NbtAccounter.create(0x20000000L));
			// Like vanilla structure loading: upgrade files saved by older versions
			nbt = DataFixTypes.STRUCTURE.updateToCurrentVersion(DataFixers.getDataFixer(), nbt,
				NbtUtils.getDataVersion(nbt, 500));
			t = StructureTemplate.load(level.holderLookup(Registries.BLOCK), nbt);
			parsed.put(path, new Parsed(file.lastModifiedTime(), file.size(), new SoftReference<>(t)));
		} catch (Exception e) {
			SchematicCannon.LOGGER.warn("Failed to read schematic", e);
		}

		return t;
	}

	@Override
	public String cacheKey(ItemStack stack) {
		return cacheKey(stack.get(ModDataComponents.SCHEMATIC_OWNER), stack.get(ModDataComponents.SCHEMATIC_FILE));
	}

	/**
	 * The cache key of an uploaded file, so the server can tell clients when the file changed.
	 */
	public static String cacheKey(String owner, String file) {
		return "file:" + owner + "/" + file;
	}

	@Override
	public Component displayName(DataComponentGetter stack) {
		String file = stack.get(ModDataComponents.SCHEMATIC_FILE);
		return file != null ? Component.literal(file) : Lang.translate("schematic.invalid");
	}

	/**
	 * The file name, or the warning of a schematic without a file (it needs the Schematic Table) in red.
	 */
	@Override
	public void addToTooltip(DataComponentGetter stack, Consumer<Component> tooltip) {
		if (stack.get(ModDataComponents.SCHEMATIC_FILE) == null)
			tooltip.accept(displayName(stack).copy()
				.withStyle(ChatFormatting.RED));
		else
			SchematicSource.super.addToTooltip(stack, tooltip);
	}

}
