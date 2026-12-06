package com.mekaflow.neoforge.provider;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mekaflow.core.graph.ChartConfig;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.ResourceKind;
import com.mojang.logging.LogUtils;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Loads and persists the raw-material stop list used to keep large charts finite.
 *
 * <p>The built-in defaults live at {@code data/mekaflow/profiles/default_stop_list.json} inside
 * the mod jar. A player-editable list is stored at
 * {@code <gameDir>/config/mekaflow/stop_list.json}. The effective list is the union of both
 * files, so built-in safety stops can never be accidentally lost while user additions are
 * preserved.</p>
 *
 * <p>The JSON format is intentionally small:</p>
 * <pre>{@code
 * {
 *   "schemaVersion": 1,
 *   "stopResources": [
 *     "item:minecraft:raw_iron",
 *     "fluid:minecraft:water"
 *   ]
 * }
 * }</pre>
 *
 * <p>A bare JSON array of canonical resource ids is also accepted for hand-written user files.
 * Malformed entries are logged and skipped; a broken file never prevents a chart from opening.</p>
 */
public final class DefaultStopListLoader {

    public static final int SCHEMA_VERSION = 1;
    public static final String BUILTIN_RESOURCE = "data/mekaflow/profiles/default_stop_list.json";
    public static final String USER_FILE_NAME = "stop_list.json";

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson PRETTY_GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();
    private static final String CONFIG_DIRECTORY = "mekaflow";
    private static final String STOP_RESOURCES = "stopResources";
    private static final String EXCLUDE_RESOURCES = "excludeResources";

    private DefaultStopListLoader() {
    }

    /**
     * Returns the effective stop list (built-in defaults plus user additions).
     */
    public static Set<ResourceKey> load() {
        return loadEffectiveStopList();
    }

    /**
     * Reads only the stop resources bundled in the mod jar.
     */
    public static Set<ResourceKey> loadDefaults() {
        ClassLoader loader = DefaultStopListLoader.class.getClassLoader();
        try (InputStream input = loader.getResourceAsStream(BUILTIN_RESOURCE)) {
            if (input == null) {
                LOGGER.warn("Built-in MekaFlow stop list {} is missing from the classpath",
                        BUILTIN_RESOURCE);
                return Set.of();
            }
            return parse(new String(input.readAllBytes(), StandardCharsets.UTF_8), BUILTIN_RESOURCE);
        } catch (IOException | RuntimeException exception) {
            LOGGER.warn("Unable to read built-in MekaFlow stop list: {}", exception.getMessage());
            return Set.of();
        }
    }

    /**
     * Reads only {@code <gameDir>/config/mekaflow/stop_list.json}.
     */
    public static Set<ResourceKey> loadUserStopList() {
        Path file = userStopListPath();
        if (!Files.isRegularFile(file)) {
            return Set.of();
        }
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8), file.toString());
        } catch (IOException | RuntimeException exception) {
            LOGGER.warn("Unable to read MekaFlow user stop list {}: {}",
                    file, exception.getMessage());
            return Set.of();
        }
    }

    /**
     * Reads the built-in default stop exclusions stored in {@code stop_list.json}.
     */
    public static Set<ResourceKey> loadUserExclusions() {
        Path file = userStopListPath();
        if (!Files.isRegularFile(file)) {
            return Set.of();
        }
        try {
            return parseField(Files.readString(file, StandardCharsets.UTF_8), file.toString(), EXCLUDE_RESOURCES);
        } catch (IOException | RuntimeException exception) {
            LOGGER.warn("Unable to read MekaFlow user stop exclusions {}: {}",
                    file, exception.getMessage());
            return Set.of();
        }
    }

    /**
     * Returns the effective stop list: (built-in defaults minus user exclusions) union user additions.
     */
    public static Set<ResourceKey> loadEffectiveStopList() {
        LinkedHashSet<ResourceKey> merged = new LinkedHashSet<>(loadDefaults());
        merged.removeAll(loadUserExclusions());
        merged.addAll(loadUserStopList());
        return Collections.unmodifiableSet(merged);
    }

    /**
     * Persists a single user stop/unstop toggle so unstopping a built-in default survives chart
     * navigation and reopening.
     */
    public static void recordUserToggle(ResourceKey resource, boolean stopped) {
        if (resource == null) {
            return;
        }
        ResourceKey canonical = normalizeForPlatform(resource);
        Set<ResourceKey> defaults = loadDefaults();
        LinkedHashSet<ResourceKey> additions = new LinkedHashSet<>(loadUserStopList());
        LinkedHashSet<ResourceKey> exclusions = new LinkedHashSet<>(loadUserExclusions());
        if (defaults.contains(canonical)) {
            additions.remove(canonical);
            if (stopped) {
                exclusions.remove(canonical);
            } else {
                exclusions.add(canonical);
            }
        } else {
            exclusions.remove(canonical);
            if (stopped) {
                additions.add(canonical);
            } else {
                additions.remove(canonical);
            }
        }
        saveUserStopList(additions, exclusions);
    }

    private static ResourceKey normalizeForPlatform(ResourceKey key) {
        if (key.kind() == ResourceKind.GAS || key.kind() == ResourceKind.INFUSE_TYPE
                || key.kind() == ResourceKind.PIGMENT || key.kind() == ResourceKind.SLURRY) {
            return ResourceKey.chemical(key.id(), key.displayName());
        }
        return key;
    }

    /**
     * Applies the effective stop list to a chart configuration builder.
     */
    public static void applyTo(ChartConfig.Builder builder) {
        Objects.requireNonNull(builder, "builder");
        builder.stopResources(loadEffectiveStopList());
    }

    /**
     * Location of the player-editable stop list.
     */
    public static Path userStopListPath() {
        return FMLPaths.CONFIGDIR.get()
                .resolve(CONFIG_DIRECTORY)
                .resolve(USER_FILE_NAME);
    }

    /**
     * Writes the supplied resources to the player-editable stop list.
     *
     * <p>An existing file that is not valid JSON is never overwritten, so a manual edit mistake
     * cannot silently destroy the user's list.</p>
     */
    public static void saveUserStopList(Collection<ResourceKey> stopResources) {
        saveUserStopList(stopResources, loadUserExclusions());
    }

    public static void saveUserStopList(Collection<ResourceKey> stopResources,
                                        Collection<ResourceKey> excludeResources) {
        Objects.requireNonNull(stopResources, "stopResources");
        Path file = userStopListPath();

        if (Files.isRegularFile(file) && !isReadableJson(file)) {
            LOGGER.warn("Refusing to overwrite unreadable MekaFlow user stop list {}", file);
            return;
        }

        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", SCHEMA_VERSION);
        JsonArray entries = new JsonArray();
        for (ResourceKey key : new LinkedHashSet<>(stopResources)) {
            if (key != null) {
                entries.add(key.canonicalId());
            }
        }
        root.add(STOP_RESOURCES, entries);
        if (excludeResources != null && !excludeResources.isEmpty()) {
            JsonArray excluded = new JsonArray();
            for (ResourceKey key : new LinkedHashSet<>(excludeResources)) {
                if (key != null) {
                    excluded.add(key.canonicalId());
                }
            }
            root.add(EXCLUDE_RESOURCES, excluded);
        }

        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Path temporary = file.resolveSibling(file.getFileName().toString() + ".tmp");
            Files.writeString(temporary,
                    PRETTY_GSON.toJson(root) + System.lineSeparator(),
                    StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException exception) {
            LOGGER.warn("Unable to save MekaFlow user stop list {}: {}",
                    file, exception.getMessage());
        }
    }

    private static boolean isReadableJson(Path file) {
        try {
            String text = stripBom(Files.readString(file, StandardCharsets.UTF_8));
            if (text.isBlank()) {
                return true;
            }
            JsonParser.parseString(text);
            return true;
        } catch (IOException | RuntimeException exception) {
            return false;
        }
    }

    private static Set<ResourceKey> parse(String rawText, String source) {
        return parseField(rawText, source, STOP_RESOURCES);
    }

    private static Set<ResourceKey> parseField(String rawText, String source, String fieldName) {
        String text = stripBom(rawText);
        if (text.isBlank()) {
            return Set.of();
        }

        JsonElement root;
        try {
            root = JsonParser.parseString(text);
        } catch (RuntimeException exception) {
            LOGGER.warn("Skipping MekaFlow stop list {}: invalid JSON ({})",
                    source, exception.getMessage());
            return Set.of();
        }

        JsonArray entries;
        if (root.isJsonArray()) {
            if (!STOP_RESOURCES.equals(fieldName)) {
                return Set.of();
            }
            entries = root.getAsJsonArray();
        } else if (root.isJsonObject()) {
            JsonObject object = root.getAsJsonObject();
            JsonElement element = object.get(fieldName);
            if (element == null || element.isJsonNull()) {
                if (STOP_RESOURCES.equals(fieldName)) {
                    LOGGER.warn("Skipping MekaFlow stop list {}: missing \"{}\"", source, fieldName);
                }
                return Set.of();
            }
            if (!element.isJsonArray()) {
                LOGGER.warn("Skipping MekaFlow stop list {}: \"{}\" must be an array",
                        source, fieldName);
                return Set.of();
            }
            entries = element.getAsJsonArray();
        } else {
            LOGGER.warn("Skipping MekaFlow stop list {}: root must be an object or array", source);
            return Set.of();
        }

        LinkedHashSet<ResourceKey> keys = new LinkedHashSet<>();
        for (JsonElement entry : entries) {
            if (entry == null || !entry.isJsonPrimitive()
                    || !entry.getAsJsonPrimitive().isString()) {
                LOGGER.warn("Skipping non-string stop resource in {}", source);
                continue;
            }
            String canonical = entry.getAsString().trim();
            if (canonical.isEmpty()) {
                continue;
            }
            try {
                ResourceKey key = ResourceKey.parseCanonical(canonical, canonical);
                keys.add(key);
                // Normalize legacy 1.20.1 chemical prefixes to 1.21.1 unified mek_chemical
                if (key.kind() == ResourceKind.GAS || key.kind() == ResourceKind.INFUSE_TYPE
                        || key.kind() == ResourceKind.PIGMENT || key.kind() == ResourceKind.SLURRY) {
                    keys.add(ResourceKey.chemical(key.id(), key.displayName()));
                }
            } catch (IllegalArgumentException exception) {
                LOGGER.warn("Skipping invalid stop resource '{}' in {}: {}",
                        canonical, source, exception.getMessage());
            }
        }
        return Collections.unmodifiableSet(keys);
    }

    private static String stripBom(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        return text.charAt(0) == '\uFEFF' ? text.substring(1) : text;
    }
}
