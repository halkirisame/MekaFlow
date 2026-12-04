package com.mekaflow.neoforge.net;

import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mekaflow.neoforge.ae2.Ae2ServerBridge;
import com.mojang.logging.LogUtils;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

/**
 * C2S request asking the server for the exact ME stock of the chart's resources.
 *
 * <p>Only canonical resource ids are sent, so a chart with a few hundred nodes never asks the
 * server to serialize an entire ME network. The list is hard capped at 2048 entries.</p>
 */
public record QueryMeStockPacket(int requestId, List<String> canonicalKeys)
        implements CustomPacketPayload {

    public static final int MAX_KEYS = 2048;
    public static final int MAX_KEY_LENGTH = 512;
    public static final int MAX_PAYLOAD_BYTES = 28_000;

    public static final CustomPacketPayload.Type<QueryMeStockPacket> TYPE =
            new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(
                    MekaFlowNeoForge.MOD_ID, "query_me_stock"));

    public static final StreamCodec<RegistryFriendlyByteBuf, QueryMeStockPacket> STREAM_CODEC =
            CustomPacketPayload.codec(QueryMeStockPacket::encode, QueryMeStockPacket::decode);

    private static final Logger LOGGER = LogUtils.getLogger();

    public QueryMeStockPacket {
        canonicalKeys = sanitize(canonicalKeys);
    }

    @Override
    public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    public static void encode(QueryMeStockPacket packet, RegistryFriendlyByteBuf buffer) {
        buffer.writeVarInt(packet.requestId());
        buffer.writeVarInt(packet.canonicalKeys().size());
        for (String key : packet.canonicalKeys()) {
            buffer.writeUtf(key, MAX_KEY_LENGTH);
        }
    }

    public static QueryMeStockPacket decode(RegistryFriendlyByteBuf buffer) {
        int requestId = buffer.readVarInt();
        int size = buffer.readVarInt();
        if (size < 0 || size > MAX_KEYS) {
            throw new IllegalArgumentException("Invalid MekaFlow query size: " + size);
        }
        List<String> keys = new ArrayList<>(size);
        for (int index = 0; index < size; index++) {
            keys.add(buffer.readUtf(MAX_KEY_LENGTH));
        }
        return new QueryMeStockPacket(requestId, keys);
    }

    public static void handle(QueryMeStockPacket packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer sender)) {
            return;
        }
        context.enqueueWork(() -> handleOnServer(
                sender, packet.requestId(), packet.canonicalKeys()));
    }

    private static void handleOnServer(ServerPlayer sender,
                                       int requestId,
                                       List<String> keys) {
        if (sender == null) {
            return;
        }

        Optional<MeStockQueryResult> result = Ae2ServerBridge.query(sender.getUUID(), keys);
        if (result.isEmpty()) {
            // The tracker throttles repeated requests from the same player. The previous
            // response is already on its way, so silently dropping this duplicate is safest.
            return;
        }

        MeStockQueryResult snapshot = result.get();
        MekaFlowNetwork.sendSnapshot(sender, new MeStockSnapshotPacket(
                requestId,
                snapshot.gridAvailable(),
                snapshot.serverTimeMillis(),
                snapshot.exactAmounts()
        ));
    }

    private static List<String> sanitize(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return List.of();
        }

        LinkedHashSet<String> unique = new LinkedHashSet<>();
        int encodedBytes = 16;
        boolean truncated = false;
        for (int index = 0; index < keys.size(); index++) {
            String key = keys.get(index);
            if (key == null) {
                continue;
            }
            String trimmed = key.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.length() > MAX_KEY_LENGTH) {
                trimmed = trimmed.substring(0, MAX_KEY_LENGTH);
                truncated = true;
            }
            if (unique.contains(trimmed)) {
                continue;
            }
            int entryBytes = trimmed.getBytes(StandardCharsets.UTF_8).length + 5;
            if (unique.size() >= MAX_KEYS || encodedBytes + entryBytes > MAX_PAYLOAD_BYTES) {
                truncated = true;
                break;
            }
            unique.add(trimmed);
            encodedBytes += entryBytes;
        }

        if (truncated) {
            LOGGER.warn("ME stock query exceeded {} keys / {} byte payload cap; "
                    + "extra entries were discarded", MAX_KEYS, MAX_PAYLOAD_BYTES);
        }
        return List.copyOf(unique);
    }
}
