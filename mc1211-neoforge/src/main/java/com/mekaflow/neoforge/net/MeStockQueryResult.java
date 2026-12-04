package com.mekaflow.neoforge.net;

import java.util.Map;

/**
 * Immutable result of one server-side ME stock query.
 *
 * <p>This type intentionally contains no AE2 classes so the packet layer and the optional-mod
 * reflection bridge can reference it even when AE2 is not installed.</p>
 */
public record MeStockQueryResult(boolean gridAvailable,
                                 long serverTimeMillis,
                                 Map<String, String> exactAmounts) {

    public MeStockQueryResult {
        exactAmounts = exactAmounts == null ? Map.of() : Map.copyOf(exactAmounts);
    }

    public static MeStockQueryResult unavailable(long serverTimeMillis) {
        return new MeStockQueryResult(false, serverTimeMillis, Map.of());
    }
}
