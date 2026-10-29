package net.harou.schematiccannon.network;

import java.util.Optional;

import net.harou.schematiccannon.SchematicCannon;
import net.harou.schematiccannon.schematic.SchematicPlacement;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * The server's check of a synced placement, see
 * {@link net.harou.schematiccannon.schematic.source.SchematicSource#validatePlacement}. The client shows an invalid
 * placement while the schematic is being placed.
 *
 * @param key       cache key of the schematic's source, so answers for another schematic are ignored
 * @param placement the placement that was checked, so answers for an earlier placement (or another copy of the
 *                  schematic) are ignored
 * @param reason    why the placement is invalid, empty if it is valid
 */
public record SchematicPlacementPacket(String key, SchematicPlacement placement, Optional<Component> reason)
	implements CustomPacketPayload {

	public static final Type<SchematicPlacementPacket> TYPE = new Type<>(SchematicCannon.asResource("schematic_placement"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SchematicPlacementPacket> STREAM_CODEC =
		StreamCodec.composite(
			ByteBufCodecs.STRING_UTF8, SchematicPlacementPacket::key,
			SchematicPlacement.STREAM_CODEC, SchematicPlacementPacket::placement,
			ComponentSerialization.OPTIONAL_STREAM_CODEC, SchematicPlacementPacket::reason,
			SchematicPlacementPacket::new
		);

	@Override
	public Type<SchematicPlacementPacket> type() {
		return TYPE;
	}
}
