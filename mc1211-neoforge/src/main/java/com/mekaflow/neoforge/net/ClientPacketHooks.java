package com.mekaflow.neoforge.net;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Client-only dispatch boundary for S2C payloads.
 *
 * <p>The packet classes are common code and are also loaded on a dedicated server. They must
 * never link against {@code net.minecraft.client} or the client stock cache, so the client
 * bootstrap installs plain functional callbacks here. On a dedicated server the callbacks stay
 * no-ops and no client class is ever loaded.</p>
 */
public final class ClientPacketHooks {

    @FunctionalInterface
    public interface ServerHelloHandler {
        void handle(int protocolVersion);
    }

    @FunctionalInterface
    public interface SnapshotHandler {
        void handle(int requestId,
                    boolean gridAvailable,
                    long serverTimeMillis,
                    Map<String, String> exactAmounts);
    }

    private static final Logger LOGGER = LogUtils.getLogger();

    private static volatile ServerHelloHandler serverHelloHandler = protocolVersion -> {
    };
    private static volatile SnapshotHandler snapshotHandler =
            (requestId, gridAvailable, serverTimeMillis, exactAmounts) -> {
            };
    private static volatile BooleanSupplier serverChannelAvailable = () -> false;

    private ClientPacketHooks() {
    }

    /**
     * Installs the client handlers. Called once from the client bootstrap only.
     */
    public static void install(ServerHelloHandler helloHandler,
                               SnapshotHandler snapshotHandler,
                               BooleanSupplier serverChannelAvailable) {
        serverHelloHandler = helloHandler == null ? protocolVersion -> {
        } : helloHandler;
        ClientPacketHooks.snapshotHandler = snapshotHandler == null
                ? (requestId, gridAvailable, serverTimeMillis, exactAmounts) -> {
                }
                : snapshotHandler;
        ClientPacketHooks.serverChannelAvailable = serverChannelAvailable == null
                ? () -> false
                : serverChannelAvailable;
    }

    public static void dispatchServerHello(int protocolVersion) {
        try {
            serverHelloHandler.handle(protocolVersion);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to apply the MekaFlow server hello: {}",
                    exception.getMessage());
        }
    }

    public static void dispatchSnapshot(int requestId,
                                        boolean gridAvailable,
                                        long serverTimeMillis,
                                        Map<String, String> exactAmounts) {
        try {
            snapshotHandler.handle(requestId, gridAvailable, serverTimeMillis, exactAmounts);
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.warn("Unable to apply the MekaFlow ME stock snapshot: {}",
                    exception.getMessage());
        }
    }

    /**
     * True when the connected server negotiated the MekaFlow query payload.
     */
    public static boolean canSendToServer() {
        try {
            return serverChannelAvailable.getAsBoolean();
        } catch (RuntimeException | LinkageError exception) {
            LOGGER.debug("Unable to check the MekaFlow server channel: {}",
                    exception.getMessage());
            return false;
        }
    }
}
