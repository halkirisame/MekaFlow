package com.mekaflow.neoforge.net;

import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mojang.logging.LogUtils;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

/**
 * Lightweight S2C hello sent after login when both sides have MekaFlow installed.
 *
 * <p>The client uses this payload to switch from Mode B (local ME terminal cache) to Mode A
 * (live server query). A disconnect resets the flag through the client event handler.</p>
 */
public record ServerHelloPacket(int protocolVersion) implements CustomPacketPayload {

    public static final CustomPacketPayload.Type<ServerHelloPacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(
                    MekaFlowNeoForge.MOD_ID, "server_hello"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ServerHelloPacket> STREAM_CODEC =
            CustomPacketPayload.codec(ServerHelloPacket::encode, ServerHelloPacket::decode);

    private static final Logger LOGGER = LogUtils.getLogger();

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void encode(ServerHelloPacket packet, RegistryFriendlyByteBuf buffer) {
        buffer.writeInt(packet.protocolVersion());
    }

    public static ServerHelloPacket decode(RegistryFriendlyByteBuf buffer) {
        return new ServerHelloPacket(buffer.readInt());
    }

    public static void handle(ServerHelloPacket packet, IPayloadContext context) {
        if (packet.protocolVersion() == MekaFlowNetwork.PROTOCOL_VERSION) {
            ClientPacketHooks.dispatchServerHello(packet.protocolVersion());
        } else {
            LOGGER.warn("MekaFlow server protocol {} does not match client protocol {}; "
                            + "falling back to the local ME terminal cache",
                    packet.protocolVersion(), MekaFlowNetwork.PROTOCOL_VERSION);
        }
    }
}
