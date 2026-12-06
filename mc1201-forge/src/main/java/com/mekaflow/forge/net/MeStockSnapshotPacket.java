package com.mekaflow.forge.net;

import com.mekaflow.forge.client.ClientStockCache;
import com.mojang.logging.LogUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import org.slf4j.Logger;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * S2C response carrying exact {@link java.math.BigInteger} amounts for the requested resources.
 *
 * <p>Only non-zero, requested keys are present. Amounts are kept as decimal strings so arbitrary
 * precision survives the network round trip.</p>
 */
public record MeStockSnapshotPacket(int requestId,
                                    boolean gridAvailable,
                                    long serverTimeMillis,
                                    Map<String, String> exactAmounts) {

    public static final int MAX_ENTRIES = 2048;
    public static final int MAX_KEY_LENGTH = 512;
    public static final int MAX_VALUE_LENGTH = 128;
    public static final int MAX_PAYLOAD_BYTES = 900_000;

    private static final Logger LOGGER = LogUtils.getLogger();

    public MeStockSnapshotPacket {
        exactAmounts = sanitize(exactAmounts);
    }

    public static void encode(MeStockSnapshotPacket packet, FriendlyByteBuf buffer) {
        buffer.writeVarInt(packet.requestId());
        buffer.writeBoolean(packet.gridAvailable());
        buffer.writeLong(packet.serverTimeMillis());
        buffer.writeVarInt(packet.exactAmounts().size());
        for (Map.Entry<String, String> entry : packet.exactAmounts().entrySet()) {
            buffer.writeUtf(entry.getKey(), MAX_KEY_LENGTH);
            buffer.writeUtf(entry.getValue(), MAX_VALUE_LENGTH);
        }
    }

    public static MeStockSnapshotPacket decode(FriendlyByteBuf buffer) {
        int requestId = buffer.readVarInt();
        boolean gridAvailable = buffer.readBoolean();
        long serverTimeMillis = buffer.readLong();
        int size = buffer.readVarInt();
        if (size < 0 || size > MAX_ENTRIES) {
            throw new IllegalArgumentException("Invalid MekaFlow snapshot size: " + size);
        }
        Map<String, String> amounts = new LinkedHashMap<>(size);
        for (int index = 0; index < size; index++) {
            amounts.put(buffer.readUtf(MAX_KEY_LENGTH), buffer.readUtf(MAX_VALUE_LENGTH));
        }
        return new MeStockSnapshotPacket(requestId, gridAvailable, serverTimeMillis, amounts);
    }

    public void handle(Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientStockCache.applyServerSnapshot(
                        requestId,
                        gridAvailable,
                        serverTimeMillis,
                        exactAmounts
                )));
        context.setPacketHandled(true);
    }

    private static Map<String, String> sanitize(Map<String, String> amounts) {
        if (amounts == null || amounts.isEmpty()) {
            return Map.of();
        }

        LinkedHashMap<String, String> clean = new LinkedHashMap<>();
        int encodedBytes = 32;
        int discarded = 0;
        for (Map.Entry<String, String> entry : amounts.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null) {
                discarded++;
                continue;
            }
            key = key.trim();
            value = value.trim();
            if (key.isEmpty() || value.isEmpty()
                    || key.length() > MAX_KEY_LENGTH
                    || value.length() > MAX_VALUE_LENGTH
                    || clean.size() >= MAX_ENTRIES) {
                discarded++;
                continue;
            }
            int keyBytes = key.getBytes(StandardCharsets.UTF_8).length;
            int valueBytes = value.getBytes(StandardCharsets.UTF_8).length;
            String previous = clean.get(key);
            int deltaBytes = previous == null
                    ? keyBytes + valueBytes + 10
                    : valueBytes - previous.getBytes(StandardCharsets.UTF_8).length;
            if ((previous == null && clean.size() >= MAX_ENTRIES)
                    || encodedBytes + deltaBytes > MAX_PAYLOAD_BYTES) {
                discarded++;
                continue;
            }
            encodedBytes += deltaBytes;
            clean.put(key, value);
        }

        if (discarded > 0) {
            LOGGER.warn("Discarded {} invalid or excess ME stock snapshot entries", discarded);
        }
        return Collections.unmodifiableMap(clean);
    }
}
