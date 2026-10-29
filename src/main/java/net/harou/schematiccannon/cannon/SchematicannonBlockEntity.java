package net.harou.schematiccannon.cannon;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import io.netty.buffer.ByteBuf;
import net.fabricmc.fabric.api.lookup.v1.block.BlockApiCache;
import net.fabricmc.fabric.api.menu.v1.ExtendedMenuProvider;
import net.fabricmc.fabric.api.transfer.v1.item.ItemStorage;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.storage.Storage;
import net.fabricmc.fabric.api.transfer.v1.storage.StorageView;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.harou.schematiccannon.ModConfig;
import net.harou.schematiccannon.foundation.MenuOpenData;
import net.harou.schematiccannon.foundation.SyncedBlockEntity;
import net.harou.schematiccannon.registry.ModBlockEntityTypes;
import net.harou.schematiccannon.registry.ModDataComponents;
import net.harou.schematiccannon.schematic.EntityPlacement;
import net.harou.schematiccannon.schematic.EntityPlacements;
import net.harou.schematiccannon.schematic.FrozenBlocks;
import net.harou.schematiccannon.schematic.ItemRequirement;
import net.harou.schematiccannon.schematic.OrphanedSettles;
import net.harou.schematiccannon.schematic.SchematicItem;
import net.harou.schematiccannon.schematic.SchematicPrinter;
import net.harou.schematiccannon.schematic.SettleQueue;
import net.harou.schematiccannon.schematic.source.PlacementResult;
import net.harou.schematiccannon.schematic.source.SchematicSource;
import net.harou.schematiccannon.util.BlockHelper;
import net.harou.schematiccannon.util.Lang;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.DataComponentGetter;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.ByIdMap;
import net.minecraft.world.Clearable;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.Bees;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

public class SchematicannonBlockEntity extends SyncedBlockEntity
	implements ExtendedMenuProvider<MenuOpenData>, Clearable {

	public static final int MAX_ANCHOR_DISTANCE = 256;
	/** Ticks until a cannon waiting for items or gunpowder looks through the attached inventories again */
	private static final int WAIT_RETRY_TICKS = 10;
	/** Ticks between the packets of a cannon whose target moves on without a shot, see {@link #targetMoved} */
	private static final int AIM_SYNC_TICKS = 10;
	/** Targets a tick goes through at most while they need no shot, e.g. blocks that are already there */
	private static final int MAX_SKIPS_PER_TICK = 1000;

	// Inventory
	public SchematicannonInventory inventory;

	public boolean sendUpdate;
	// The target moved on without anything else to tell clients: the cannon is skipping what is already built. Only
	// its aim changes, which is synced now and then instead of every tick
	private boolean targetMoved;
	private int aimSyncCooldown;
	// Sync
	public boolean dontUpdateChecklist;

	// Printer
	public SchematicPrinter printer;
	public ItemStack missingItem;
	public boolean positionNotLoaded;
	// Paused because of missing items, fuel or chunks, not by the player
	private boolean autoPaused;
	// The schematic the printer was loaded from
	private ItemStack loadedBlueprint = ItemStack.EMPTY;
	// Blocks are placed without updates and settled once the print is complete
	private boolean frozenPrint;
	// Where frozen shots of the print landed (saved); settled once the print is over, also when a restart doesn't
	// resume it, so nothing stays frozen
	private FrozenBlocks frozenPlaced = new FrozenBlocks();
	// The schematic frozenPlaced belongs to (saved), so a resumed print keeps adding to it
	private ItemStack frozenBlueprint = ItemStack.EMPTY;
	// Positions to settle (saved), a limited number each tick
	private final SettleQueue settleQueue = new SettleQueue(BlockHelper::settleSchematicBlock);
	// A normal print placed blocks (saved): it skips their neighbor updates, which are sent once it is over
	private boolean updatesPending;
	// It also cleared blocks (saved), so the places it left empty are updated too
	private boolean clearedBlocks;
	// Positions whose neighbors are to update (saved), a limited number each tick
	private final SettleQueue updateQueue = new SettleQueue(BlockHelper::updateSchematicNeighbors);
	// A schematic the cannon gave back into its input slot because the output slot was full; it is not loaded again
	// until it changes, e.g. when it is deployed again
	private ItemStack returnedBlueprint = ItemStack.EMPTY;
	// A schematic whose placement its source refused; checked again only once it is taken out (e.g. to move it) or
	// replaced, as the check may be costly
	private ItemStack rejectedBlueprint = ItemStack.EMPTY;
	// Until the next shot, or the next try of a cannon waiting for items or gunpowder
	private int printerCooldown;
	// After no gunpowder was found in the attached inventories, until they are looked through again
	private int fuelSearchCooldown;
	// The current fluid waits for the blocks still in the air, see waitForLandingBlocks
	private boolean waitingForBlocks;
	// The current target waits for gunpowder
	private boolean waitingForFuel;

	public BlockPos previousTarget;
	public List<LaunchedItem> flyingBlocks;
	public MaterialChecklist checklist;

	// Gui information
	public int remainingFuel;
	public float bookPrintingProgress;
	public float schematicProgress;
	public String statusMsg;
	public State state;
	public int blocksPlaced;
	public int blocksToPlace;

	// Settings
	public SchematicannonOptions options = SchematicannonOptions.DEFAULT;

	@Nullable
	private List<BlockApiCache<Storage<ItemVariant>, Direction>> storageCaches;

	// Render
	public boolean firstRenderTick;
	public float defaultYaw;

	public SchematicannonBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntityTypes.SCHEMATICANNON, pos, state);
		flyingBlocks = new LinkedList<>();
		inventory = new SchematicannonInventory(this);
		statusMsg = "idle";
		this.state = State.STOPPED;
		checklist = new MaterialChecklist();
		printer = new SchematicPrinter();
	}

	/**
	 * The inventories next to the cannon. Lookups are cached, they run every tick while printing.
	 */
	protected List<Storage<ItemVariant>> getAttachedStorages() {
		if (storageCaches == null) {
			storageCaches = new ArrayList<>(6);
			for (Direction direction : Direction.values())
				storageCaches.add(BlockApiCache.create(ItemStorage.SIDED, (ServerLevel) level,
					worldPosition.relative(direction)));
		}

		List<Storage<ItemVariant>> storages = new ArrayList<>(6);
		for (Direction direction : Direction.values()) {
			if (!level.isLoaded(worldPosition.relative(direction)))
				continue;
			Storage<ItemVariant> storage = storageCaches.get(direction.ordinal())
				.find(direction.getOpposite());
			if (storage != null)
				storages.add(storage);
		}
		return storages;
	}

	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		// The cannon can't settle once it is gone, so the server takes over
		settleFrozenPrint();
		if (level instanceof ServerLevel serverLevel) {
			queueNeighborUpdates();
			if (!settleQueue.isEmpty()) {
				OrphanedSettles.addSettles(serverLevel, settleQueue.positions());
				settleQueue.clear();
			}
			if (!updateQueue.isEmpty()) {
				OrphanedSettles.addUpdates(serverLevel, updateQueue.positions());
				updateQueue.clear();
			}
		}
		if (level != null)
			Containers.dropContents(level, pos, inventory);
	}

	@Override
	public void clearContent() {
		inventory.clearContent();
	}

	@Override
	protected void read(ValueInput input, boolean clientPacket) {
		if (!clientPacket) {
			inventory.clearContent();
			ContainerHelper.loadAllItems(input.childOrEmpty("Inventory"), inventory.getItems());
			returnedBlueprint = input.read("ReturnedSchematic", ItemStack.OPTIONAL_CODEC)
				.orElse(ItemStack.EMPTY);
			frozenBlueprint = input.read("FrozenSchematic", ItemStack.OPTIONAL_CODEC)
				.orElse(ItemStack.EMPTY);
			frozenPlaced = input.read("FrozenBlocks", FrozenBlocks.CODEC)
				.orElseGet(FrozenBlocks::new);
			settleQueue.clear();
			input.read("SettleQueue", Codec.LONG_STREAM)
				.ifPresent(settleQueue::addAll);
			updatesPending = input.getBooleanOr("UpdatesPending", false);
			clearedBlocks = input.getBooleanOr("ClearedBlocks", false);
			updateQueue.clear();
			input.read("UpdateQueue", Codec.LONG_STREAM)
				.ifPresent(updateQueue::addAll);
		}

		// Gui information
		statusMsg = input.getStringOr("Status", "idle");
		schematicProgress = input.getFloatOr("Progress", 0);
		bookPrintingProgress = input.getFloatOr("PaperProgress", 0);
		remainingFuel = input.getIntOr("RemainingFuel", 0);
		String stateString = input.getStringOr("State", "");
		state = stateString.isEmpty() ? State.STOPPED : State.valueOf(stateString);
		blocksPlaced = input.getIntOr("AmountPlaced", 0);
		blocksToPlace = input.getIntOr("AmountToPlace", 0);

		missingItem = input.read("MissingItem", ItemStack.CODEC)
			.orElse(null);

		// Settings
		options = input.read("Options", SchematicannonOptions.CODEC)
			.orElse(SchematicannonOptions.DEFAULT);

		// Printer & Flying Blocks
		if (clientPacket)
			input.child("Printer")
				.ifPresent(printer::read);
		input.childrenList("FlyingBlocks")
			.ifPresent(this::readFlyingBlocks);

		defaultYaw = input.getFloatOr("DefaultYaw", 0);
	}

	protected void readFlyingBlocks(ValueInput.ValueInputList list) {
		if (list.isEmpty())
			flyingBlocks.clear();

		boolean pastDead = false;
		int i = 0;

		for (ValueInput entry : list) {
			LaunchedItem launched = LaunchedItem.read(entry);
			BlockPos readBlockPos = launched.target;

			// Always write to Server block entity
			if (level == null || !level.isClientSide()) {
				flyingBlocks.add(launched);
				continue;
			}

			// Delete all Client side blocks that are now missing on the server
			while (!pastDead && !flyingBlocks.isEmpty() && !flyingBlocks.get(0).target.equals(readBlockPos))
				flyingBlocks.remove(0);

			pastDead = true;

			// Add new server side blocks
			if (i >= flyingBlocks.size())
				flyingBlocks.add(launched);

			// Don't do anything with existing
			i++;
		}
	}

	@Override
	protected void write(ValueOutput output, boolean clientPacket) {
		if (!clientPacket) {
			ContainerHelper.saveAllItems(output.child("Inventory"), inventory.getItems());
			output.store("ReturnedSchematic", ItemStack.OPTIONAL_CODEC, returnedBlueprint);
			// Also before the first frozen shot landed, so a resumed print is recognised
			if (!frozenBlueprint.isEmpty())
				output.store("FrozenSchematic", ItemStack.OPTIONAL_CODEC, frozenBlueprint);
			if (!frozenPlaced.isEmpty())
				output.store("FrozenBlocks", FrozenBlocks.CODEC, frozenPlaced);
			if (!settleQueue.isEmpty())
				output.store("SettleQueue", Codec.LONG_STREAM, settleQueue.positions());
			if (updatesPending)
				output.putBoolean("UpdatesPending", true);
			if (clearedBlocks)
				output.putBoolean("ClearedBlocks", true);
			if (!updateQueue.isEmpty())
				output.store("UpdateQueue", Codec.LONG_STREAM, updateQueue.positions());
		}

		// Gui information
		output.putFloat("Progress", schematicProgress);
		output.putFloat("PaperProgress", bookPrintingProgress);
		output.putInt("RemainingFuel", remainingFuel);
		output.putString("Status", statusMsg);
		output.putString("State", state.name());
		output.putInt("AmountPlaced", blocksPlaced);
		output.putInt("AmountToPlace", blocksToPlace);

		if (clientPacket && missingItem != null && !missingItem.isEmpty())
			output.store("MissingItem", ItemStack.CODEC, missingItem);

		// Settings
		output.store("Options", SchematicannonOptions.CODEC, options);

		// Printer & Flying Blocks
		if (clientPacket)
			printer.write(output.child("Printer"));

		ValueOutput.ValueOutputList flyingBlocksOutput = output.childrenList("FlyingBlocks");
		for (LaunchedItem b : flyingBlocks)
			b.write(flyingBlocksOutput.addChild(), clientPacket);

		output.putFloat("DefaultYaw", defaultYaw);
	}

	public void tick() {
		firstRenderTick = true;
		previousTarget = printer.getCurrentTarget();
		tickFlyingBlocks();

		if (level.isClientSide())
			return;

		checkBlueprint();
		// A stopped print is over once its shots still in the air have landed; started again before that, it goes on
		// where it was
		if (state == State.STOPPED && printer.isLoaded() && flyingBlocks.isEmpty())
			resetPrinter();

		if (printer.isLoaded())
			tickPaperPrinter();
		else
			loadBlueprint();
		// After the printer was set up, which may resume a frozen print
		tickSettling();
		if (fuelSearchCooldown > 0)
			fuelSearchCooldown--;
		if (state != State.STOPPED)
			refillFuelIfPossible();

		// Update Printer
		int skipsLeft = MAX_SKIPS_PER_TICK;
		while (skipsLeft-- > 0 && tickPrinter()) {
			// The target needed no shot, on to the next
		}

		schematicProgress = 0;
		if (blocksToPlace > 0)
			schematicProgress = (float) blocksPlaced / blocksToPlace;

		// Update Client block entity
		if (targetMoved && aimSyncCooldown-- <= 0)
			sendUpdate = true;
		if (sendUpdate) {
			sendUpdate = false;
			targetMoved = false;
			aimSyncCooldown = AIM_SYNC_TICKS;
			sendData();
		}
	}

	/**
	 * Stops printing when the schematic was taken out or replaced by another one. The print is over once its shots
	 * still in the air have landed, see {@link #tick} and {@link #resetPrinter}.
	 */
	protected void checkBlueprint() {
		ItemStack blueprint = inventory.getItem(SchematicannonInventory.SCHEMATIC_INPUT);
		if (blueprint.isEmpty()) {
			// Putting it back in loads it again, e.g. to print a returned schematic once more or check a placement again
			rejectedBlueprint = ItemStack.EMPTY;
			returnedBlueprint = ItemStack.EMPTY;
			// Nothing to compare the world with any more, e.g. the schematic couldn't be loaded again after a restart
			if (!printer.isLoaded()) {
				updatesPending = false;
				clearedBlocks = false;
			}
			boolean keepStatus = statusMsg.equals("finished") || statusMsg.equals("schematicErrored")
				|| statusMsg.equals("schematicExpired");
			if (state != State.STOPPED || !statusMsg.equals("idle") && !keepStatus) {
				state = State.STOPPED;
				autoPaused = false;
				if (!keepStatus)
					statusMsg = "idle";
				sendUpdate = true;
			}
			return;
		}
		if (printer.isLoaded() && !SchematicItem.isSame(blueprint, loadedBlueprint)) {
			if (state != State.STOPPED)
				sendUpdate = true;
			state = State.STOPPED;
			autoPaused = false;
		}
	}

	/**
	 * Loads the inserted schematic into the printer, unless the cannon has dealt with this very stack before.
	 */
	private void loadBlueprint() {
		ItemStack blueprint = inventory.getItem(SchematicannonInventory.SCHEMATIC_INPUT);
		if (!blueprint.isEmpty() && !SchematicItem.isSame(blueprint, returnedBlueprint)
			&& !SchematicItem.isSame(blueprint, rejectedBlueprint))
			initializePrinter(blueprint);
	}

	/**
	 * Moves on to the next target and fires at it, or waits for what the shot still needs.
	 *
	 * @return whether the target was skipped as it needs no shot, so the next one can follow within the same tick
	 */
	protected boolean tickPrinter() {
		ItemStack blueprint = inventory.getItem(SchematicannonInventory.SCHEMATIC_INPUT);
		if (blueprint.isEmpty())
			return false;

		// Skip if not Active
		if (state == State.STOPPED)
			return false;

		// Paused by the player; automatic pauses keep checking whether they can resume
		if (state == State.PAUSED && !autoPaused)
			return false;

		if (!printer.isLoaded())
			return false;

		// Cooldown from last shot
		if (printerCooldown > 0) {
			printerCooldown--;
			return false;
		}

		// Update Target
		if (missingItem == null && !positionNotLoaded && !waitingForBlocks && !waitingForFuel) {
			if (!printer.advanceCurrentPos()) {
				// Settling a frozen print needs all blocks to have landed
				if (flyingBlocks.isEmpty())
					finishedPrinting();
				return false;
			}
			targetMoved = true;
		}
		if (waitForLandingBlocks())
			return false;

		// Check block; positions outside the build height can never be loaded
		BlockPos currentTarget = printer.getCurrentTarget();
		if (level.isOutsideBuildHeight(currentTarget) || !level.getWorldBorder()
			.isWithinBounds(currentTarget))
			return true;
		if (!level.isLoaded(currentTarget)) {
			positionNotLoaded = true;
			autoPause("targetNotLoaded");
			return false;
		}
		if (positionNotLoaded) {
			positionNotLoaded = false;
			resume();
		}

		// Get item requirement
		ItemRequirement requirement = printer.getCurrentRequirement();
		// Fluids skip the block rules (they only fill air or waterlog a block already there), but not the distance
		if (requirement.isInvalid() || !printer.shouldPlaceCurrent(level, this::shouldPlace)
			|| printer.isPrintingFluids() && isNextToCannon(printer.getCurrentTarget())) {
			if (!statusMsg.equals("searching")) {
				statusMsg = "searching";
				sendUpdate = true;
			}
			// The block we waited for is not needed anymore, e.g. it was placed by hand
			waitingForFuel = false;
			if (missingItem != null) {
				missingItem = null;
				resume();
			}
			return true;
		}

		// Check fuel, only for a shot that is fired, so a print can finish on its last gunpowder. The target is kept.
		if (remainingFuel <= 0) {
			refillFuelIfPossible();
			if (remainingFuel <= 0) {
				waitingForFuel = true;
				autoPause("noGunpowder");
				printerCooldown = WAIT_RETRY_TICKS;
				return false;
			}
		}
		waitingForFuel = false;

		// Find item
		List<ItemRequirement.StackRequirement> requiredItems = requirement.getRequiredItems();
		List<ItemStack> taken = new ArrayList<>();
		if (!requirement.isEmpty()) {
			ItemRequirement.StackRequirement missing = grabItemsFromAttachedInventories(requiredItems, taken);
			if (missing != null) {
				if (options.skipMissing()) {
					statusMsg = "skipping";
					if (missingItem != null) {
						missingItem = null;
						resume();
					}
					return true;
				}

				if (missingItem == null || !ItemStack.matches(missingItem, missing.stack))
					sendUpdate = true;
				missingItem = missing.stack;
				autoPause("missingBlock");
				// Looking through the attached inventories is costly, so not again right away
				printerCooldown = WAIT_RETRY_TICKS;
				return false;
			}
		}

		// Success
		resume();
		ItemStack icon = requirement.isEmpty() || requiredItems.isEmpty() ? ItemStack.EMPTY : requiredItems.get(0).stack;
		BlockPos target = printer.getCurrentTarget();
		statusMsg = "placing";
		if (printer.isPrintingEntities()) {
			// The item couldn't be used, e.g. its stored mob can't be recreated: skipped like a block that can't be
			// placed, without a shot
			if (!launchSchematicEntity(target, icon, printer.getCurrentEntity(), taken)) {
				statusMsg = "skipping";
				return true;
			}
		} else if (printer.isPrintingFluids()) {
			LaunchedItem.ForBlockState fluid = new LaunchedItem.ForBlockState(getBlockPos(), target, icon,
				printer.getCurrentBlockState(), null, frozenPrint);
			fluid.fluid = true;
			flyingBlocks.add(fluid);
			blocksPlaced++;
			playFiringSound();
			taken.forEach(used -> giveBack(leftover(used)));
		} else {
			BlockState blockState = BlockHelper.setZeroAge(printer.getCurrentBlockState());
			if (blockState.getBlock() == Blocks.AIR)
				statusMsg = "clearing";
			launchBlock(target, icon, blockState,
				BlockHelper.prepareBlockEntityData(level, blockState, printer.getCurrentBlockEntity()));
			taken.forEach(used -> giveBack(leftover(used)));
		}

		printerCooldown = ModConfig.get().schematicannonDelay;
		remainingFuel -= 1;
		sendUpdate = true;
		missingItem = null;
		return false;
	}

	/**
	 * Fires the schematic's entity, or the one its {@link EntityPlacement} makes of the items taken for it.
	 *
	 * @return false if the placement could not create its entity; the items are given back
	 */
	private boolean launchSchematicEntity(BlockPos target, ItemStack icon, Entity entity, List<ItemStack> taken) {
		EntityPlacement placement = EntityPlacements.find(entity);
		if (placement == null) {
			launchEntity(target, icon, entity);
			return true;
		}
		// Everything taken for the requirement, maybe from several stacks, as one stack
		ItemStack consumed = taken.isEmpty() ? ItemStack.EMPTY : taken.get(0)
			.copyWithCount(taken.stream()
				.mapToInt(ItemStack::getCount)
				.sum());
		Entity created = placement.create((ServerLevel) level, consumed, entity);
		if (created == null) {
			taken.forEach(this::giveBack);
			return false;
		}
		launchEntity(target, consumed.copyWithCount(1), created);
		giveBack(placement.remainder(consumed));
		return true;
	}

	public int getShotsPerGunpowder() {
		return ModConfig.get().schematicannonShotsPerGunpowder;
	}

	/**
	 * Called every tick while a schematic is inserted but not loaded.
	 */
	protected void initializePrinter(ItemStack blueprint) {
		BlockPos anchor = blueprint.get(ModDataComponents.SCHEMATIC_ANCHOR);
		if (anchor == null) {
			stop("schematicInvalid");
			return;
		}

		if (!blueprint.getOrDefault(ModDataComponents.SCHEMATIC_DEPLOYED, false)) {
			stop("schematicNotPlaced");
			return;
		}

		if (!anchor.closerThan(getBlockPos(), MAX_ANCHOR_DISTANCE)) {
			stop("targetOutsideRange");
			return;
		}

		// Without a size it was never set up, e.g. put into the cannon by a command; or its source is gone (its mod was
		// removed): it stays in the cannon as it is
		Vec3i storedSize = blueprint.get(ModDataComponents.SCHEMATIC_BOUNDS);
		if (!SchematicItem.isValid(blueprint)) {
			stop("schematicInvalid");
			return;
		}

		SchematicSource source = SchematicItem.getSource(blueprint);
		BoundingBox box = SchematicItem.getWorldBounds(blueprint, storedSize);
		// A check that looks at the world could load or generate chunks, so it waits until the whole area is loaded
		boolean checkReadsWorld = source.placementCheckReadsWorld(blueprint);
		if (checkReadsWorld && !BlockHelper.isLoaded(level, box)) {
			stop("targetNotLoaded");
			return;
		}

		// Load blocks into reader
		printer.loadSchematic(blueprint, level, true);

		if (printer.isErrored() || printer.isWorldEmpty()) {
			state = State.STOPPED;
			statusMsg = printer.isErrored() ? "schematicErrored" : "schematicExpired";
			returnSchematic(blueprint);
			printer.resetSchematic();
			sendUpdate = true;
			return;
		}

		// The stored size may be outdated, e.g. after the file was uploaded again under the same name: the loaded
		// schematic is what gets printed, so its real size is checked
		Vec3i size = printer.getSchematicSize();
		if (!size.equals(storedSize)) {
			blueprint.set(ModDataComponents.SCHEMATIC_BOUNDS, size);
			setChanged();
			box = SchematicItem.getWorldBounds(blueprint, size);
			if (checkReadsWorld && !BlockHelper.isLoaded(level, box)) {
				printer.resetSchematic();
				stop("targetNotLoaded");
				return;
			}
		}
		PlacementResult placement = source.validatePlacement((ServerLevel) level, blueprint, box);
		// The reason is shown while placing the schematic, see SchematicSyncPacket
		if (!placement.isValid()) {
			printer.resetSchematic();
			rejectedBlueprint = blueprint.copy();
			stop("invalidPlacement");
			return;
		}

		// Frozen blocks of another schematic, e.g. of a print a restart didn't resume, are settled now; those of this
		// one only when the print is over
		if (!SchematicItem.isSame(blueprint, frozenBlueprint))
			settleFrozenPrint();
		// A frozen print that goes on after a restart. After a crash the world may hold blocks of it the cannon has no
		// record of (chunks are saved at different times): it skips them as built and never settles them. The neighbor
		// updates of a normal print at least start their fluids and redstone.
		else
			updatesPending = true;
		loadedBlueprint = blueprint.copy();
		frozenPrint = SchematicItem.isFrozenPrint(blueprint);
		frozenBlueprint = frozenPrint ? blueprint.copy() : ItemStack.EMPTY;
		missingItem = null;
		waitingForBlocks = false;
		waitingForFuel = false;
		autoPaused = false;
		state = State.PAUSED;
		statusMsg = "ready";
		updateChecklist();
		sendUpdate = true;
	}

	private void stop(String status) {
		if (state != State.STOPPED || !statusMsg.equals(status))
			setState(State.STOPPED, status);
	}

	/**
	 * Starts, pauses or stops the print, e.g. as the player asks.
	 *
	 * @param status shown in the cannon's screen
	 */
	public void setState(State state, String status) {
		this.state = state;
		autoPaused = false;
		statusMsg = status;
		sendUpdate = true;
	}

	/**
	 * Pauses until the reason is gone, unlike a pause by the player.
	 */
	private void autoPause(String status) {
		if (state == State.PAUSED && autoPaused && statusMsg.equals(status))
			return;
		state = State.PAUSED;
		autoPaused = true;
		statusMsg = status;
		sendUpdate = true;
	}

	private void resume() {
		state = State.RUNNING;
		autoPaused = false;
	}

	/**
	 * Replaces the schematic in the input slot with what its source gives back once it is done (by default an empty
	 * schematic). It goes to the output slot, or stays in the input slot when the output slot holds something else, so
	 * it is never dropped.
	 */
	private void returnSchematic(ItemStack blueprint) {
		ItemStack printed = SchematicItem.getSource(blueprint)
			.afterPrinting(blueprint);
		if (tryOutput(printed)) {
			inventory.setItem(SchematicannonInventory.SCHEMATIC_INPUT, ItemStack.EMPTY);
			returnedBlueprint = ItemStack.EMPTY;
		} else {
			inventory.setItem(SchematicannonInventory.SCHEMATIC_INPUT, printed);
			returnedBlueprint = printed.copy();
		}
	}

	/**
	 * Adds the stack to the output slot if it is empty or holds the same item with room left.
	 */
	private boolean tryOutput(ItemStack stack) {
		if (stack.isEmpty())
			return true;
		ItemStack output = inventory.getItem(SchematicannonInventory.SCHEMATIC_OUTPUT);
		if (output.isEmpty()) {
			inventory.setItem(SchematicannonInventory.SCHEMATIC_OUTPUT, stack);
			return true;
		}
		if (ItemStack.isSameItemSameComponents(output, stack)
			&& output.getCount() + stack.getCount() <= output.getMaxStackSize()) {
			output.grow(stack.getCount());
			inventory.setChanged();
			return true;
		}
		return false;
	}

	/**
	 * Puts items back into the attached inventories, e.g. what is left of an item used for an entity. Drops what does
	 * not fit.
	 */
	private void giveBack(ItemStack stack) {
		if (stack.isEmpty())
			return;
		long remaining = stack.getCount();
		try (Transaction transaction = Transaction.openOuter()) {
			for (Storage<ItemVariant> storage : getAttachedStorages()) {
				remaining -= storage.insert(ItemVariant.of(stack), remaining, transaction);
				if (remaining <= 0)
					break;
			}
			transaction.commit();
		}
		if (remaining > 0)
			Containers.dropItemStack(level, worldPosition.getX() + .5, worldPosition.getY() + 1, worldPosition.getZ() + .5,
				stack.copyWithCount((int) remaining));
	}

	/**
	 * What an item used for a block or fluid leaves behind: the empty bucket, or a modded fluid's own container.
	 */
	private static ItemStack leftover(ItemStack used) {
		ItemStackTemplate remainder = used.getItem()
			.getCraftingRemainder();
		if (remainder != null)
			return remainder.create()
				.copyWithCount(used.getCount());
		// A powder snow bucket has no remainder, vanilla hands the bucket back when the snow is placed
		return used.getItem() instanceof SolidBucketItem ? new ItemStack(Items.BUCKET, used.getCount()) : ItemStack.EMPTY;
	}

	/**
	 * Takes all required items from the attached inventories, or nothing if one of them is missing.
	 *
	 * @param taken receives the stacks that were taken
	 * @return the first requirement that could not be satisfied, or null if the items were taken
	 */
	@Nullable
	protected ItemRequirement.StackRequirement grabItemsFromAttachedInventories(
		List<ItemRequirement.StackRequirement> requiredItems, List<ItemStack> taken) {
		List<Storage<ItemVariant>> storages = getAttachedStorages();
		try (Transaction transaction = Transaction.openOuter()) {
			for (ItemRequirement.StackRequirement required : requiredItems) {
				long needed = required.stack.getCount();
				// Plain items first, so e.g. a filled shulker box or a named item is only used when nothing else is there
				for (boolean plain : new boolean[] { true, false })
					for (Storage<ItemVariant> storage : storages) {
						if (needed <= 0)
							break;
						needed -= extractMatching(storage, required::matches, plain, needed, transaction, taken);
					}
				if (needed > 0) {
					taken.clear();
					return required;
				}
			}
			transaction.commit();
			return null;
		}
	}

	private static long extractMatching(Storage<ItemVariant> storage, Predicate<ItemStack> predicate, boolean plain,
		long maxAmount, Transaction transaction, List<ItemStack> taken) {
		long extracted = 0;
		for (StorageView<ItemVariant> view : storage.nonEmptyViews()) {
			ItemVariant resource = view.getResource();
			if (resource.hasComponents() == plain || hasContents(resource) || !predicate.test(resource.toStack()))
				continue;
			long amount = view.extract(resource, maxAmount - extracted, transaction);
			if (amount > 0)
				taken.add(resource.toStack((int) amount));
			extracted += amount;
			if (extracted >= maxAmount)
				break;
		}
		return extracted;
	}

	private static boolean hasContents(ItemVariant resource) {
		ItemContainerContents container = resource.getComponents()
			.get(DataComponents.CONTAINER);
		BundleContents bundle = resource.getComponents()
			.get(DataComponents.BUNDLE_CONTENTS);
		Bees bees = resource.getComponents()
			.get(DataComponents.BEES);
		return container != null && container.nonEmptyItems()
			.iterator()
			.hasNext() || bundle != null && !bundle.isEmpty() || bees != null && !bees.bees()
				.isEmpty() || resource.getComponents()
					.has(DataComponents.BLOCK_ENTITY_DATA);
	}

	public void finishedPrinting() {
		settleFrozenPrint();
		if (options.replaceMode() == ReplaceMode.REPLACE_EMPTY)
			printer.sendBlockUpdates(level);
		returnSchematic(inventory.getItem(SchematicannonInventory.SCHEMATIC_INPUT));
		state = State.STOPPED;
		autoPaused = false;
		statusMsg = "finished";
		resetPrinter();
		level.playSound(null, worldPosition, SoundEvents.NOTE_BLOCK_BELL.value(), SoundSource.BLOCKS, 1, .7f);
		sendUpdate = true;
	}

	/**
	 * Ends a frozen print, also when it stops halfway: what it placed is settled over the next ticks, see
	 * {@link #tickSettling}. All its shots have landed by then, so the blocks settle with everything in place.
	 */
	private void settleFrozenPrint() {
		frozenPrint = false;
		frozenBlueprint = ItemStack.EMPTY;
		settleQueue.addAll(frozenPlaced.positions());
		frozenPlaced.clear();
	}

	/**
	 * Ends a normal print, also when it stops halfway: the neighbors of its blocks are updated over the next ticks, see
	 * {@link #tickSettling}. What it placed is not remembered: every block of the world that is the schematic's gets
	 * the update, which changes nothing for those that were there before. All its shots have landed by then.
	 */
	private void queueNeighborUpdates() {
		if (updatesPending && printer.isLoaded() && !printer.isErrored())
			updateQueue.addAll(printer.matchingPositions(level, clearedBlocks));
		updatesPending = false;
		clearedBlocks = false;
	}

	/**
	 * Runs the updates prints skipped, a limited number of blocks per tick, see {@link SettleQueue}.
	 */
	private void tickSettling() {
		// A frozen print that can't be resumed is over too: after a restart its schematic was taken out, its placement
		// rejected, or it is not valid any more (e.g. the mod of its source was removed). While its schematic is still
		// in the cannon, e.g. waiting for its area to load, it may. Shots saved in the air land first.
		if (!frozenPrint && !frozenPlaced.isEmpty() && flyingBlocks.isEmpty()) {
			ItemStack inserted = inventory.getItem(SchematicannonInventory.SCHEMATIC_INPUT);
			boolean mayResume = SchematicItem.isValid(inserted) && SchematicItem.isSame(inserted, frozenBlueprint)
				&& !SchematicItem.isSame(inserted, rejectedBlueprint) && !SchematicItem.isSame(inserted, returnedBlueprint);
			if (!mayResume)
				settleFrozenPrint();
		}
		// The queues are saved with the cannon: a stale one would go through the same blocks again after every restart
		if (!settleQueue.isEmpty() && settleQueue.tick(level))
			setChanged();
		if (!updateQueue.isEmpty() && updateQueue.tick(level))
			setChanged();
	}

	/**
	 * Ends the print. Called once its shots have landed (a cannon that is broken loses them), as what the print skipped
	 * is made up for now: a block landing later would find its neighbors reacting already, e.g. water flowing through
	 * the gap it was to close.
	 */
	protected void resetPrinter() {
		settleFrozenPrint();
		queueNeighborUpdates();
		printer.resetSchematic();
		missingItem = null;
		positionNotLoaded = false;
		waitingForBlocks = false;
		waitingForFuel = false;
		sendUpdate = true;
		schematicProgress = 0;
		blocksPlaced = 0;
		blocksToPlace = 0;
	}

	/** The cannon never builds this close to itself */
	private boolean isNextToCannon(BlockPos pos) {
		return pos.closerThan(getBlockPos(), 2f);
	}

	protected boolean shouldPlace(BlockPos pos, BlockState state, BlockEntity be, BlockState toReplace,
		BlockState toReplaceOther, boolean isNormalCube) {
		if (isNextToCannon(pos))
			return false;
		if (!options.replaceBlockEntities()
			&& (toReplace.hasBlockEntity() || (toReplaceOther != null && toReplaceOther.hasBlockEntity())))
			return false;

		if (shouldIgnoreBlockState(state, be))
			return false;

		boolean placingAir = state.isAir();
		boolean replacesSolid = toReplace.isRedstoneConductor(level, pos)
			|| toReplaceOther != null && toReplaceOther.isRedstoneConductor(level, pos);
		return switch (options.replaceMode()) {
		case DONT_REPLACE -> !placingAir && !replacesSolid;
		case REPLACE_SOLID -> !placingAir && (isNormalCube || !replacesSolid);
		case REPLACE_ANY -> !placingAir;
		case REPLACE_EMPTY -> true;
		};
	}

	/**
	 * Fluids wait until every block fired before them has landed. Shots fly longer the farther they go, so a fluid
	 * fired after the last wall block could otherwise land first and flow out through the gap still in the air.
	 */
	private boolean waitForLandingBlocks() {
		waitingForBlocks = printer.isPrintingFluids() && flyingBlocks.stream()
			.anyMatch(launched -> launched instanceof LaunchedItem.ForBlockState block && !block.fluid);
		return waitingForBlocks;
	}

	protected boolean shouldIgnoreBlockState(BlockState state, BlockEntity be) {
		// Block doesn't have a mapping (Water, lava, etc)
		if (state.getBlock() == Blocks.STRUCTURE_VOID)
			return true;

		ItemRequirement requirement = ItemRequirement.of(state, be);
		if (requirement.isEmpty())
			return false;
		if (requirement.isInvalid())
			return false;

		// Block doesn't need to be placed twice (Doors, beds, double plants)
		return BlockHelper.isPlacedByOtherHalf(state);
	}

	protected void tickFlyingBlocks() {
		flyingBlocks.removeIf(launched -> {
			if (!launched.update(level))
				return false;
			// Landed; frozen blocks are remembered for settling, if they were placed (a fluid may not fit any more)
			if (launched instanceof LaunchedItem.ForBlockState block && block.placed) {
				if (block.frozen)
					frozenPlaced.add(block.target);
				// Those of a normal print get their neighbor update once it is over
				else {
					updatesPending = true;
					clearedBlocks |= block.state.isAir();
				}
			}
			// Saved with the cannon: a restart would land the shot again, or leave its block frozen for good
			setChanged();
			return true;
		});
	}

	protected void refillFuelIfPossible() {
		if (remainingFuel > getShotsPerGunpowder()) {
			remainingFuel = getShotsPerGunpowder();
			sendUpdate = true;
			return;
		}

		if (remainingFuel > 0)
			return;

		ItemStack gunpowder = inventory.getItem(SchematicannonInventory.GUNPOWDER);
		if (!gunpowder.isEmpty()) {
			gunpowder.shrink(1);
			inventory.setChanged();
		} else {
			// Looking through the attached inventories is costly, so not every tick while there is none
			if (fuelSearchCooldown > 0)
				return;
			boolean externalGunpowderFound = false;
			try (Transaction transaction = Transaction.openOuter()) {
				for (Storage<ItemVariant> storage : getAttachedStorages()) {
					if (storage.extract(ItemVariant.of(Items.GUNPOWDER), 1, transaction) == 1) {
						transaction.commit();
						externalGunpowderFound = true;
						break;
					}
				}
			}
			if (!externalGunpowderFound) {
				fuelSearchCooldown = WAIT_RETRY_TICKS;
				return;
			}
		}

		remainingFuel += getShotsPerGunpowder();
		if (statusMsg.equals("noGunpowder")) {
			if (autoPaused)
				resume();
			statusMsg = "ready";
		}
		sendUpdate = true;
	}

	protected void tickPaperPrinter() {
		ItemStack paper = inventory.getItem(SchematicannonInventory.BOOK_INPUT);
		ItemStack output = inventory.getItem(SchematicannonInventory.BOOK_OUTPUT);
		boolean outputFull = output.getCount() >= output.getMaxStackSize() && !output.isEmpty();

		if (paper.isEmpty() || outputFull) {
			if (bookPrintingProgress != 0)
				sendUpdate = true;
			bookPrintingProgress = 0;
			dontUpdateChecklist = false;
			return;
		}

		if (bookPrintingProgress >= 1) {
			bookPrintingProgress = 0;

			if (!dontUpdateChecklist)
				updateChecklist();

			dontUpdateChecklist = true;
			inventory.removeItem(SchematicannonInventory.BOOK_INPUT, 1);
			ItemStack stack = checklist.createWrittenBook();
			stack.setCount(output.getCount() + 1);
			inventory.setItem(SchematicannonInventory.BOOK_OUTPUT, stack);
			sendUpdate = true;
			return;
		}

		bookPrintingProgress += 0.05f;
		sendUpdate = true;
	}

	protected void launchBlock(BlockPos target, ItemStack stack, BlockState state, @Nullable CompoundTag data) {
		if (!state.isAir())
			blocksPlaced++;
		flyingBlocks.add(new LaunchedItem.ForBlockState(this.getBlockPos(), target, stack, state, data, frozenPrint));
		playFiringSound();
	}

	protected void launchEntity(BlockPos target, ItemStack stack, Entity entity) {
		blocksPlaced++;
		flyingBlocks.add(new LaunchedItem.ForEntity(this.getBlockPos(), target, stack, entity));
		playFiringSound();
	}

	public void playFiringSound() {
		level.playSound(null, worldPosition, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.BLOCKS, .1f, 1.1f);
	}

	@Override
	public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
		return new SchematicannonMenu(id, inv, this);
	}

	@Override
	public MenuOpenData getScreenOpeningData(ServerPlayer player) {
		return MenuOpenData.of(this);
	}

	@Override
	public Component getDisplayName() {
		return Lang.translate("gui.schematicannon.title");
	}

	public void updateChecklist() {
		checklist.clear();

		if (printer.isLoaded() && !printer.isErrored()) {
			blocksToPlace = blocksPlaced;
			blocksToPlace += printer.markAllBlockRequirements(checklist, level, this::shouldPlace);
			printer.markAllEntityRequirements(checklist, level);
		}

		for (Storage<ItemVariant> storage : getAttachedStorages())
			for (StorageView<ItemVariant> view : storage.nonEmptyViews())
				if (!hasContents(view.getResource()))
					checklist.collect(view.getResource()
						.toStack((int) Math.min(Integer.MAX_VALUE, view.getAmount())));
		sendUpdate = true;
	}

	@Override
	protected void applyImplicitComponents(DataComponentGetter componentInput) {
		options = componentInput.getOrDefault(ModDataComponents.SCHEMATICANNON_OPTIONS, SchematicannonOptions.DEFAULT);
	}

	@Override
	protected void collectImplicitComponents(DataComponentMap.Builder components) {
		components.set(ModDataComponents.SCHEMATICANNON_OPTIONS, options);
	}

	public enum State {
		STOPPED, PAUSED, RUNNING
	}

	/**
	 * What the cannon may replace with the schematic's blocks. Saved and sent by its position in this list.
	 */
	public enum ReplaceMode {
		/** Nothing solid */
		DONT_REPLACE,
		/** Solid blocks only with solid blocks */
		REPLACE_SOLID,
		/** Any block with any block */
		REPLACE_ANY,
		/** Any block, also with the schematic's air: what is in its way is cleared */
		REPLACE_EMPTY;

		private static final IntFunction<ReplaceMode> BY_ID =
			ByIdMap.continuous(ReplaceMode::ordinal, values(), ByIdMap.OutOfBoundsStrategy.ZERO);
	}

	public record SchematicannonOptions(ReplaceMode replaceMode, boolean skipMissing, boolean replaceBlockEntities) {
		/** Missing blocks pause the print instead of being left out, so a build with gaps never counts as finished */
		public static final SchematicannonOptions DEFAULT =
			new SchematicannonOptions(ReplaceMode.REPLACE_ANY, false, false);

		public static final Codec<SchematicannonOptions> CODEC = RecordCodecBuilder.create(i -> i.group(
			Codec.intRange(0, 3).xmap(ReplaceMode.BY_ID::apply, ReplaceMode::ordinal).fieldOf("replace_mode")
				.forGetter(SchematicannonOptions::replaceMode),
			Codec.BOOL.fieldOf("skip_missing").forGetter(SchematicannonOptions::skipMissing),
			Codec.BOOL.fieldOf("replace_block_entities").forGetter(SchematicannonOptions::replaceBlockEntities)
		).apply(i, SchematicannonOptions::new));

		public static final StreamCodec<ByteBuf, SchematicannonOptions> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.INT.map(ReplaceMode.BY_ID::apply, ReplaceMode::ordinal), SchematicannonOptions::replaceMode,
			ByteBufCodecs.BOOL, SchematicannonOptions::skipMissing,
			ByteBufCodecs.BOOL, SchematicannonOptions::replaceBlockEntities,
			SchematicannonOptions::new
		);

		public SchematicannonOptions withReplaceMode(ReplaceMode replaceMode) {
			return new SchematicannonOptions(replaceMode, skipMissing, replaceBlockEntities);
		}

		public SchematicannonOptions withSkipMissing(boolean skipMissing) {
			return new SchematicannonOptions(replaceMode, skipMissing, replaceBlockEntities);
		}

		public SchematicannonOptions withReplaceBlockEntities(boolean replaceBlockEntities) {
			return new SchematicannonOptions(replaceMode, skipMissing, replaceBlockEntities);
		}
	}
}
