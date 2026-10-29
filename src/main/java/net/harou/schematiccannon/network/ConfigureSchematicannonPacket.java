package net.harou.schematiccannon.network;

import io.netty.buffer.ByteBuf;
import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.cannon.SchematicannonBlockEntity;
import net.harou.schematiccannon.cannon.SchematicannonBlockEntity.ReplaceMode;
import net.harou.schematiccannon.cannon.SchematicannonBlockEntity.State;
import net.harou.schematiccannon.cannon.SchematicannonMenu;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.util.ByIdMap;
import net.minecraft.server.level.ServerPlayer;

public record ConfigureSchematicannonPacket(Option option, boolean set) implements ServerboundPacket {

	public static final Type<ConfigureSchematicannonPacket> TYPE =
		new Type<>(SchematicCannon.asResource("configure_schematicannon"));
	public static final StreamCodec<ByteBuf, ConfigureSchematicannonPacket> STREAM_CODEC = StreamCodec.composite(
		Option.STREAM_CODEC, ConfigureSchematicannonPacket::option,
		ByteBufCodecs.BOOL, ConfigureSchematicannonPacket::set,
		ConfigureSchematicannonPacket::new
	);

	@Override
	public void handle(ServerPlayer player) {
		// Spectators can open the menu, but not use it
		if (player.isSpectator() || !(player.containerMenu instanceof SchematicannonMenu menu))
			return;

		SchematicannonBlockEntity be = menu.contentHolder;
		// Without a loaded schematic there is nothing to start or stop, and nothing would end the state again: the cannon
		// would show "running" for a schematic it doesn't load, e.g. one whose placement was refused
		if ((option == Option.PLAY || option == Option.PAUSE || option == Option.STOP) && !be.printer.isLoaded())
			return;
		switch (option) {
		case DONT_REPLACE -> be.options = be.options.withReplaceMode(ReplaceMode.DONT_REPLACE);
		case REPLACE_SOLID -> be.options = be.options.withReplaceMode(ReplaceMode.REPLACE_SOLID);
		case REPLACE_ANY -> be.options = be.options.withReplaceMode(ReplaceMode.REPLACE_ANY);
		case REPLACE_EMPTY -> be.options = be.options.withReplaceMode(ReplaceMode.REPLACE_EMPTY);
		case SKIP_MISSING -> be.options = be.options.withSkipMissing(set);
		case SKIP_BLOCK_ENTITIES -> be.options = be.options.withReplaceBlockEntities(set);
		case PLAY -> be.setState(State.RUNNING, "running");
		case PAUSE -> be.setState(State.PAUSED, "paused");
		case STOP -> be.setState(State.STOPPED, "stopped");
		}

		be.sendUpdate = true;
	}

	@Override
	public Type<ConfigureSchematicannonPacket> type() {
		return TYPE;
	}

	public enum Option {
		DONT_REPLACE, REPLACE_SOLID, REPLACE_ANY, REPLACE_EMPTY, SKIP_MISSING, SKIP_BLOCK_ENTITIES, PLAY, PAUSE, STOP;

		public static final StreamCodec<ByteBuf, Option> STREAM_CODEC =
			ByteBufCodecs.idMapper(ByIdMap.continuous(Option::ordinal, values(), ByIdMap.OutOfBoundsStrategy.ZERO),
				Option::ordinal);
	}
}
