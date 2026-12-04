package com.mekaflow.forge.net;

import com.mekaflow.forge.client.ClientStockCache;
import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.util.function.Supplier;

/**
 * Lightweight S2C hello sent after login when both sides have MekaFlow installed.
 *
 * <p>The client uses this packet to switch from Mode B (local ME terminal cache) to Mode A
 * (live server query). A disconnect resets the flag through the client event handler.</p>
 */
public record ServerHelloPacket(int protocolVersion) {

    private static final Logger LOGGER = LogUtils.getLogger();

    public static void encode(ServerHelloPacket packet, FriendlyByteBuf buffer) {
        buffer.writeInt(packet.protocolVersion());
    }

    public static ServerHelloPacket decode(FriendlyByteBuf buffer) {
        return new ServerHelloPacket(buffer.readInt());
    }

    public void handle(Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        try {
            if (protocolVersion == MekaFlowNetwork.PROTOCOL_VERSION) {
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> ClientStockCache.setServerModPresent(true));
            } else {
                LOGGER.warn("MekaFlow server protocol {} does not match client protocol {}; "
                                + "falling back to the local ME terminal cache",
                        protocolVersion, MekaFlowNetwork.PROTOCOL_VERSION);
            }
        } finally {
            context.setPacketHandled(true);
        }
    }
}
