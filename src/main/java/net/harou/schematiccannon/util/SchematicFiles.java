package net.harou.schematiccannon.util;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.fabricmc.loader.api.FabricLoader;
import net.harou.schematiccannon.SchematicCannon;

public class SchematicFiles {
	// Absolute, so anything resolved against these paths is absolute as well. Same folders as Create uses.
	public static final Path SCHEMATICS_DIR = FabricLoader.getInstance()
		.getGameDir()
		.toAbsolutePath()
		.normalize()
		.resolve("schematics");
	public static final Path UPLOADED_SCHEMATICS_DIR = SCHEMATICS_DIR.resolve("uploaded");

	public static void createFolderIfMissing(Path path) {
		try {
			Files.createDirectories(path);
		} catch (IOException e) {
			SchematicCannon.LOGGER.warn("Could not create Folder: {}", path);
		}
	}

	/**
	 * The file of an uploaded schematic: the file of that name directly in the owner's folder in
	 * {@link #UPLOADED_SCHEMATICS_DIR}. Null if the names lead anywhere else, e.g. with ".." or through more folders.
	 *
	 * @throws java.nio.file.InvalidPathException if a name can't be part of a path
	 */
	@Nullable
	public static Path uploadedFile(String owner, String name) {
		Path ownerDir = UPLOADED_SCHEMATICS_DIR.resolve(owner)
			.normalize();
		Path file = ownerDir.resolve(name)
			.normalize();
		return UPLOADED_SCHEMATICS_DIR.equals(ownerDir.getParent()) && ownerDir.equals(file.getParent()) ? file : null;
	}

	/**
	 * Where a file is written until it is complete, see {@link #moveIn}. Next to the file, so moving it in stays on one
	 * file system.
	 */
	public static Path partFile(Path file) {
		return file.resolveSibling(file.getFileName() + ".part");
	}

	/**
	 * Replaces the file with its complete copy, at once where the file system allows it: a crash while writing never
	 * leaves half a file, nor takes the previous one with it.
	 */
	public static void moveIn(Path partFile, Path file) throws IOException {
		try {
			Files.move(partFile, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(partFile, file, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	public static String findFirstValidFilename(String name, Path folderPath, String extension) {
		int index = 0;
		String filename;
		do {
			filename = slug(name) + ((index == 0) ? "" : "_" + index) + "." + extension;
			index++;
		} while (Files.exists(folderPath.resolve(filename)));
		return filename;
	}

	public static String slug(String name) {
		return name.toLowerCase(Locale.ROOT)
			.replaceAll("\\W+", "_");
	}

	private SchematicFiles() {
	}
}
