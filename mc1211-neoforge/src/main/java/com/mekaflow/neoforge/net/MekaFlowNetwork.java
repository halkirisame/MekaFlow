package com.mekaflow.neoforge.net;

import com.mekaflow.core.model.ResourceKey;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Network payloads shared by the client-only and server-enhanced modes.
 *
 * <p>Every payload is registered as {@code optional()}, so a client with MekaFlow can join a
 * server without MekaFlow and a vanilla client can join a server with MekaFlow. Protocol
 * compatibility is negotiated by {@link ServerHelloPacket} after login instead of failing
 * channel negotiation.</p>
 */
public final class MekaFlowNetwork {

    public static final int PROTOCOL_VERSION = 1;
    public static final String PROTOCOL_VERSION_STRING = Integer.toString(PROTOCOL_VERSION);

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicInteger NEXT_REQUEST_ID = new AtomicInteger(1);

    private static volatile boolean registered;

    private MekaFlowNetwork() {
    }

    /**
     * Registers every payload exactly once. Safe to call from both physical sides.
     */
    public static synchronized void register(RegisterPayloadHandlersEvent event) {
        if (registered) {
            return;
        }
        try {
            PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION_STRING).optional();
            registrar.playToClient(ServerHelloPacket.TYPE, ServerHelloPacket.STREAM_CODEC,
                    ServerHelloPacket::handle);
            registrar.playToServer(QueryMeStockPacket.TYPE, QueryMeStockPacket.STREAM_CODEC,
                    QueryMeStockPacket::handle);
            registrar.playToClient(MeStockSnapshotPacket.TYPE, MeStockSnapshotPacket.STREAM_CODEC,
                    MeStockSnapshotPacket::handle);
            registered = true;
            LOGGER.info("Registered MekaFlow payloads (protocol {})", PROTOCOL_VERSION);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.error("Unable to register the MekaFlow network payloads", exception);
        }
    }

    /**
     * Sends a request for the given canonical resource keys and returns its request id.
     */
    public static int queryMeStock(Collection<String> canonicalKeys) {
        if (!registered) {
            LOGGER.warn("Not sending an ME stock query because MekaFlow payloads are not registered");
            return -1;
        }
        if (!ClientPacketHooks.canSendToServer()) {
            return -1;
        }
        List<String> keys = canonicalKeys == null ? List.of() : new ArrayList<>(canonicalKeys);
        int requestId = nextRequestId();
        try {
            PacketDistributor.sendToServer(new QueryMeStockPacket(requestId, keys));
            return requestId;
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to send the MekaFlow ME stock query: {}",
                    exception.getMessage());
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
        try {
            PacketDistributor.sendToPlayer(player, new ServerHelloPacket(PROTOCOL_VERSION));
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to send the MekaFlow server hello to {}: {}",
                    player.getGameProfile().getName(), exception.getMessage());
        }
    }

    public static void sendSnapshot(ServerPlayer player, MeStockSnapshotPacket packet) {
        if (!registered || packet == null || !canSendTo(player)) {
            return;
        }
        try {
            PacketDistributor.sendToPlayer(player, packet);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to send a MekaFlow ME stock snapshot to {}: {}",
                    player.getGameProfile().getName(), exception.getMessage());
        }
    }

    /**
     * True when the remote side negotiated the MekaFlow channel. This is what keeps a
     * server-side install from sending payloads to a client that does not have the mod.
     */
    public static boolean canSendTo(ServerPlayer player) {
        return player != null
                && player.connection != null
                && player.connection.hasChannel(ServerHelloPacket.TYPE);
    }

    public static int nextRequestId() {
        return NEXT_REQUEST_ID.getAndUpdate(current ->
                current == Integer.MAX_VALUE ? 1 : current + 1);
    }
}
