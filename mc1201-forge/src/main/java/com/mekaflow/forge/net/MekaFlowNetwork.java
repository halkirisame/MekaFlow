package com.mekaflow.forge.net;

import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.forge.MekaFlowForge;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Network channel shared by the client-only and server-enhanced modes.
 *
 * <p>The channel deliberately accepts any remote version on both ends. A client with MekaFlow
 * must be able to join a server without MekaFlow, and a vanilla client must be able to join a
 * server with MekaFlow. Actual protocol compatibility is negotiated by {@link ServerHelloPacket}
 * after login instead of by disconnecting during channel negotiation.</p>
 */
public final class MekaFlowNetwork {

    public static final int PROTOCOL_VERSION = 1;
    public static final String PROTOCOL_VERSION_STRING = Integer.toString(PROTOCOL_VERSION);

    public static final ResourceLocation CHANNEL_NAME = Objects.requireNonNull(
            ResourceLocation.tryBuild(MekaFlowForge.MOD_ID, "main"),
            "Invalid MekaFlow channel name"
    );

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicInteger NEXT_REQUEST_ID = new AtomicInteger(1);

    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            CHANNEL_NAME,
            () -> PROTOCOL_VERSION_STRING,
            version -> true,
            version -> true
    );

    private static volatile boolean registered;
    private static volatile boolean registrationFailed;

    private MekaFlowNetwork() {
    }

    /**
     * Registers every packet exactly once. Safe to call from both physical sides.
     */
    public static synchronized void register() {
        if (registered || registrationFailed) {
            return;
        }
        try {
            CHANNEL.messageBuilder(ServerHelloPacket.class, 0, NetworkDirection.PLAY_TO_CLIENT)
                    .encoder(ServerHelloPacket::encode)
                    .decoder(ServerHelloPacket::decode)
                    .consumerMainThread(ServerHelloPacket::handle)
                    .add();

            CHANNEL.messageBuilder(QueryMeStockPacket.class, 1, NetworkDirection.PLAY_TO_SERVER)
                    .encoder(QueryMeStockPacket::encode)
                    .decoder(QueryMeStockPacket::decode)
                    .consumerNetworkThread(QueryMeStockPacket::handle)
                    .add();

            CHANNEL.messageBuilder(MeStockSnapshotPacket.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                    .encoder(MeStockSnapshotPacket::encode)
                    .decoder(MeStockSnapshotPacket::decode)
                    .consumerMainThread(MeStockSnapshotPacket::handle)
                    .add();

            registered = true;
            LOGGER.info("Registered MekaFlow network channel {} (protocol {})",
                    CHANNEL_NAME, PROTOCOL_VERSION);
        } catch (RuntimeException | LinkageError exception) {
            registrationFailed = true;
            LOGGER.error("Unable to register the MekaFlow network channel {}", CHANNEL_NAME, exception);
        }
    }

    public static SimpleChannel channel() {
        return CHANNEL;
    }

    /**
     * Sends a request for the given canonical resource keys and returns its request id.
     */
    public static int queryMeStock(Collection<String> canonicalKeys) {
        if (!registered) {
            LOGGER.warn("Not sending an ME stock query because the MekaFlow channel is not registered");
            return -1;
        }
        List<String> keys = canonicalKeys == null ? List.of() : new ArrayList<>(canonicalKeys);
        int requestId = nextRequestId();
        try {
            CHANNEL.sendToServer(new QueryMeStockPacket(requestId, keys));
            return requestId;
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to send ME stock query: {}", exception.getMessage());
            return -1;
        }
    }

    /**
     * Convenience overload for chart resources. Only canonical ids are transmitted.
     */
    public static int queryMeStockFor(Collection<ResourceKey> resources) {
        Objects.requireNonNull(resources, "resources");
        List<String> keys = new ArrayList<>(resources.size());
        for (ResourceKey resource : resources) {
            if (resource != null) {
                keys.add(resource.canonicalId());
            }
        }
        return queryMeStock(keys);
    }

    public static void sendServerHello(ServerPlayer player) {
        if (!registered || !canSendTo(player)) {
            return;
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new ServerHelloPacket(PROTOCOL_VERSION));
    }

    public static void sendSnapshot(ServerPlayer player, MeStockSnapshotPacket packet) {
        if (!registered || packet == null || !canSendTo(player)) {
            return;
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    /**
     * True when the remote side negotiated the MekaFlow channel. This is what keeps a
     * server-side install from sending payloads to a client that does not have the mod.
     */
    public static boolean canSendTo(ServerPlayer player) {
        return player != null
                && player.connection != null
                && CHANNEL.isRemotePresent(player.connection.connection);
    }

    public static int nextRequestId() {
        return NEXT_REQUEST_ID.getAndUpdate(current ->
                current == Integer.MAX_VALUE ? 1 : current + 1);
    }
}
