package net.harou.schematiccannon.schematic;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.jetbrains.annotations.Nullable;

import net.harou.schematiccannon.ModConfig;
import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.registry.ModItems;
import net.harou.schematiccannon.schematic.SchematicExport.SchematicExportResult;
import net.harou.schematiccannon.schematic.source.FileSchematicSource;
import net.harou.schematiccannon.table.SchematicTableBlockEntity;
import net.harou.schematiccannon.util.BlockHelper;
import net.harou.schematiccannon.util.Lang;
import net.harou.schematiccannon.util.SchematicFiles;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

public class ServerSchematicLoader {

	/** The running uploads by their id, see {@link #uploadId} */
	private final Map<String, Upload> activeUploads = new HashMap<>();

	private static class Upload {
		final Level world;
		final BlockPos tablePos;
		final OutputStream stream;
		/** The file being written; it replaces the uploaded file once complete, see {@link SchematicFiles#partFile} */
		final Path partFile;
		final long totalBytes;
		/** What the table took for the upload, given back if it is cancelled */
		final ItemStack consumed;
		long bytesUploaded;
		int idleTime;

		Upload(Level world, BlockPos tablePos, OutputStream stream, Path partFile, long totalBytes,
			ItemStack consumed) {
			this.world = world;
			this.tablePos = tablePos;
			this.stream = stream;
			this.partFile = partFile;
			this.totalBytes = totalBytes;
			this.consumed = consumed;
		}
	}

	public void tick() {
		int timeout = ModConfig.get().schematicIdleTimeout;
		for (String upload : List.copyOf(activeUploads.keySet()))
			if (activeUploads.get(upload).idleTime++ > timeout) {
				SchematicCannon.LOGGER.warn("Schematic Upload timed out: " + upload);
				cancelUpload(upload);
			}
	}

	/**
	 * Removes what a crash left of uploads that were running, which nothing else would: only a new upload of the same
	 * name writes over it. Called before the server takes uploads.
	 */
	public void deleteUnfinishedUploads() {
		Path dir = SchematicFiles.UPLOADED_SCHEMATICS_DIR;
		if (!Files.isDirectory(dir))
			return;
		// The folders of the players, and their files
		try (Stream<Path> files = Files.walk(dir, 2)) {
			for (Path file : files.filter(file -> file.getFileName()
				.toString()
				.endsWith(".part"))
				.toList())
				Files.deleteIfExists(file);
		} catch (IOException e) {
			SchematicCannon.LOGGER.error("Error deleting unfinished schematic uploads", e);
		}
	}

	public void shutdown() {
		// Close open streams
		List.copyOf(activeUploads.keySet())
			.forEach(this::cancelUpload);
	}

	public void handleNewUpload(ServerPlayer player, String schematic, long size, BlockPos pos) {
		String id = uploadId(player, schematic);
		Path uploadPath = resolveUploadPath(player, schematic);
		if (uploadPath == null)
			return;

		// Too big
		if (!validateSchematicSizeOnServer(player, size))
			return;

		// Skip existing Uploads
		if (activeUploads.containsKey(id))
			return;

		// The table needs an empty schematic and room for the result, like the client checks
		if (!player.isWithinBlockInteractionRange(pos, 4))
			return;
		SchematicTableBlockEntity table = getTable(player.level(), pos);
		if (table == null || !table.canStartUpload())
			return;

		try {
			if (!makeRoomFor(player.level()
				.getServer(), uploadPath))
				return;

			// Written next to it and moved in once complete: until then a schematic with this name (e.g. a copy put
			// into a cannon) still loads the previous file
			Path partFile = SchematicFiles.partFile(uploadPath);
			OutputStream stream = Files.newOutputStream(partFile);
			// The table takes its item and shows the upload
			activeUploads.put(id,
				new Upload(player.level(), pos, stream, partFile, size, table.startUpload(schematic)));
		} catch (IOException e) {
			SchematicCannon.LOGGER.error("Exception Thrown when starting Upload: {}", id, e);
		}
	}

	private boolean validateSchematicSizeOnServer(ServerPlayer player, long size) {
		long maxFileSize = ModConfig.get().maxTotalSchematicSize;
		if (size > maxFileSize * 1000) {
			player.sendSystemMessage(Lang.translate("schematics.uploadTooLarge")
				.append(Component.literal(" (" + size / 1000 + " KB).")));
			player.sendSystemMessage(Lang.translate("schematics.maxAllowedSize")
				.append(Component.literal(" " + maxFileSize + " KB")));
			return false;
		}
		return true;
	}

	public void handleWriteRequest(ServerPlayer player, String schematic, byte[] data) {
		String id = uploadId(player, schematic);
		Upload upload = activeUploads.get(id);
		if (upload == null)
			return;
		upload.bytesUploaded += data.length;

		// Size Validations
		if (data.length > ModConfig.get().maxSchematicPacketSize) {
			SchematicCannon.LOGGER.warn("Oversized Upload Packet received: {}", id);
			cancelUpload(id);
			return;
		}

		if (upload.bytesUploaded > upload.totalBytes) {
			SchematicCannon.LOGGER.warn("Received more data than Expected: {}", id);
			cancelUpload(id);
			return;
		}

		try {
			upload.stream.write(data);
			upload.idleTime = 0;

			SchematicTableBlockEntity table = getTable(upload.world, upload.tablePos);
			if (table == null)
				return;
			table.setUploadProgress((float) ((double) upload.bytesUploaded / upload.totalBytes));

		} catch (IOException e) {
			SchematicCannon.LOGGER.error("Exception Thrown when uploading Schematic: {}", id, e);
			cancelUpload(id);
		}
	}

	private void cancelUpload(String id) {
		Upload upload = activeUploads.remove(id);
		if (upload == null)
			return;

		try {
			upload.stream.close();
			// The uploaded file itself was never touched
			Files.deleteIfExists(upload.partFile);
			SchematicCannon.LOGGER.warn("Cancelled Schematic Upload: {}", id);
		} catch (IOException e) {
			SchematicCannon.LOGGER.error("Exception Thrown when cancelling Upload: {}", id, e);
		}

		SchematicTableBlockEntity table = getTable(upload.world, upload.tablePos);
		if (table != null) {
			table.finishUpload();
			table.giveBack(upload.consumed);
		}
	}

	/**
	 * The uploads of a player who left can't go on: their tables are free again right away, and a new upload of the
	 * same file doesn't run into what is left of the old one.
	 */
	public void cancelUploads(ServerPlayer player) {
		String prefix = ownerId(player) + "/";
		for (String upload : List.copyOf(activeUploads.keySet()))
			if (upload.startsWith(prefix))
				cancelUpload(upload);
	}

	@Nullable
	private static SchematicTableBlockEntity getTable(Level world, BlockPos pos) {
		return world.getBlockEntity(pos) instanceof SchematicTableBlockEntity table ? table : null;
	}

	public void handleFinishedUpload(ServerPlayer player, String schematic) {
		String id = uploadId(player, schematic);
		Upload upload = activeUploads.get(id);
		if (upload == null)
			return;

		try {
			upload.stream.close();
			activeUploads.remove(id);
			SchematicFiles.moveIn(upload.partFile, SchematicFiles.UPLOADED_SCHEMATICS_DIR.resolve(id));

			SchematicCannon.LOGGER.info("New Schematic Uploaded: " + id);
			// Schematics of an earlier upload with this name now load the new file
			invalidate(player.level()
				.getServer(), ownerId(player), schematic);

			SchematicTableBlockEntity table = getTable(upload.world, upload.tablePos);
			if (table == null)
				return;
			table.finishUpload();
			if (table.inventory.getItem(1)
				.isEmpty())
				table.inventory.setItem(1, SchematicItem.create(upload.world, schematic, ownerId(player)));

		} catch (IOException e) {
			SchematicCannon.LOGGER.error("Exception Thrown when finishing Upload: {}", id, e);
		}
	}

	public void handleInstantSchematic(ServerPlayer player, String schematic, BlockPos pos, BlockPos bounds) {
		ServerLevel world = player.level();
		String playerName = player.getGameProfile()
			.name();
		Path uploadPath = resolveUploadPath(player, schematic);
		if (uploadPath == null)
			return;

		// Not holding S&Q
		if (!player.getMainHandItem()
			.is(ModItems.SCHEMATIC_AND_PEN))
			return;

		// The area comes from the client: only save loaded chunks, never load or generate any
		BlockPos end = pos.offset(bounds)
			.offset(-1, -1, -1);
		// At least partly inside the world's height
		if (bounds.getX() <= 0 || bounds.getY() <= 0 || bounds.getZ() <= 0 || pos.getY() > world.getMaxY()
			|| end.getY() < world.getMinY()) {
			SchematicCannon.LOGGER.warn("Rejected instant schematic with invalid bounds: {}/{}", playerName, schematic);
			return;
		}
		// The server may have less of the area loaded than the client, which saved its own file already
		if (!BlockHelper.isLoaded(world, BoundingBox.fromCorners(pos, end))) {
			Lang.sendStatus(player, Lang.translate("schematicAndPen.not_loaded").withStyle(ChatFormatting.RED));
			return;
		}

		if (!makeRoomFor(world.getServer(), uploadPath))
			return;

		SchematicExportResult result = SchematicExport.saveSchematic(uploadPath.getParent(), schematic, true, world,
			pos, end);
		if (result != null) {
			invalidate(world.getServer(), ownerId(player), schematic);
			player.setItemInHand(InteractionHand.MAIN_HAND,
				SchematicItem.create(world, schematic, ownerId(player)));
		} else
			Lang.sendStatus(player, Lang.translate("schematicAndPen.instant_failed").withStyle(ChatFormatting.RED));
	}

	/**
	 * Uploads are stored per player by UUID, which stays the same when the player changes their name.
	 */
	private static String ownerId(ServerPlayer player) {
		return player.getUUID()
			.toString();
	}

	/**
	 * Identifies the upload of a file by a player; also where it is stored in the upload folder.
	 */
	private static String uploadId(ServerPlayer player, String schematic) {
		return ownerId(player) + "/" + schematic;
	}

	/**
	 * Returns the path for the player's upload, or null if the name is not an .nbt file inside their folder.
	 */
	@Nullable
	private Path resolveUploadPath(ServerPlayer player, String schematic) {
		String playerName = player.getGameProfile()
			.name();
		Path uploadPath;
		try {
			uploadPath = SchematicFiles.uploadedFile(ownerId(player), schematic);
		} catch (InvalidPathException e) {
			SchematicCannon.LOGGER.warn("Attempted Schematic Upload with an invalid name: {}/{}", playerName, schematic);
			return null;
		}

		if (uploadPath == null) {
			SchematicCannon.LOGGER.warn("Attempted Schematic Upload with path traversal: {}/{}", playerName, schematic);
			return null;
		}
		if (!schematic.endsWith(".nbt")) {
			SchematicCannon.LOGGER.warn("Attempted Schematic Upload with non-supported Format: {}/{}", playerName,
				schematic);
			return null;
		}
		SchematicFiles.createFolderIfMissing(uploadPath.getParent());
		return uploadPath;
	}

	/**
	 * Tells clients that an uploaded file changed or is gone, so they drop what they downloaded of it.
	 */
	private static void invalidate(MinecraftServer server, String owner, String file) {
		SchematicDownloads.invalidate(server, FileSchematicSource.cacheKey(owner, file), false);
	}

	/**
	 * Makes sure the player's folder may take the file: it replaces an upload of the same name, or there is room for
	 * one more, if need be after deleting the oldest upload.
	 *
	 * @return false if the oldest upload could not be deleted
	 */
	private boolean makeRoomFor(MinecraftServer server, Path uploadPath) {
		if (Files.exists(uploadPath))
			return true;
		Path dir = uploadPath.getParent();
		try (Stream<Path> stream = Files.list(dir)) {
			// Uploads in progress (.part) don't count
			List<Path> files = stream.filter(file -> !Files.isDirectory(file) && file.getFileName()
				.toString()
				.endsWith(".nbt"))
				.toList();
			if (files.size() < ModConfig.get().maxSchematics)
				return true;
			// A file whose time can't be read counts as the oldest
			Path oldest = files.stream()
				.min(Comparator.comparingLong((Path file) -> file.toFile()
					.lastModified()))
				.orElseThrow();
			Files.delete(oldest);
			invalidate(server, dir.getFileName()
				.toString(), oldest.getFileName()
					.toString());
			return true;
		} catch (IOException e) {
			SchematicCannon.LOGGER.error("Error deleting oldest schematic", e);
			return false;
		}
	}

}
