package net.harou.schematiccannon.schematic.source;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.resources.Identifier;

/**
 * The registered {@link SchematicSource}s. Stacks without a source component use the {@link FileSchematicSource}, those
 * of an unregistered source the {@link UnknownSchematicSource}.
 */
public class SchematicSources {

	public static final Identifier FILE_ID = SchematicCannon.asResource("file");
	/** For stacks whose source is not registered, see {@link UnknownSchematicSource} */
	private static final SchematicSource UNKNOWN = new UnknownSchematicSource();

	private static final Map<Identifier, SchematicSource> SOURCES = new HashMap<>();

	static {
		register(FILE_ID, new FileSchematicSource());
	}

	public static void register(Identifier id, SchematicSource source) {
		if (SOURCES.putIfAbsent(id, source) != null)
			throw new IllegalArgumentException("Schematic source " + id + " is already registered");
	}

	public static SchematicSource get(DataComponentGetter stack) {
		SchematicSource source = SOURCES.get(getId(stack));
		return source != null ? source : UNKNOWN;
	}

	/**
	 * Whether the stack's source is registered. Schematics of a source that isn't (e.g. its mod was removed) are not
	 * valid, see {@link net.harou.schematiccannon.schematic.SchematicItem#isValid}.
	 */
	public static boolean isRegistered(DataComponentGetter stack) {
		return SOURCES.containsKey(getId(stack));
	}

	/**
	 * The starts of the cache keys a data pack reload can change, see {@link SchematicSource#reloadedCacheKeys()}.
	 */
	public static List<String> reloadedCacheKeys() {
		return SOURCES.values()
			.stream()
			.map(SchematicSource::reloadedCacheKeys)
			.flatMap(Optional::stream)
			.toList();
	}

	/**
	 * The id of the stack's source, the file source if it has none.
	 */
	public static Identifier getId(DataComponentGetter stack) {
		return stack.getOrDefault(ModDataComponents.SCHEMATIC_SOURCE, FILE_ID);
	}

}
