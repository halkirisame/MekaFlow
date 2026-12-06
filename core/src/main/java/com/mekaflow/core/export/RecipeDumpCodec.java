package com.mekaflow.core.export;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.model.AccuracyLevel;
import com.mekaflow.core.model.IngredientSlot;
import com.mekaflow.core.model.NormalizedRecipe;
import com.mekaflow.core.model.OutputSlot;
import com.mekaflow.core.model.ProcessSpec;
import com.mekaflow.core.model.ResourceKey;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Recipe dump for offline audits: JSON Lines, one header line then one recipe per line, sorted by recipe ID.
 * Keeps what recipe selection and quantities depend on (IDs, machine, slots with candidate order, tag, amount,
 * chance, catalyst flags, base ticks/FE, accuracy, source, priority) and each resource's display name.
 * Machine tiers, upgrades and the upgrade formula are not kept: a read recipe has the normal tier and the
 * passthrough formula, so FE and time figures from a read dump are not the in-game ones.
 */
public final class RecipeDumpCodec {

    public static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private RecipeDumpCodec() {
    }

    public static void write(Collection<NormalizedRecipe> recipes, Writer out) throws IOException {
        List<NormalizedRecipe> sorted = new ArrayList<>(recipes);
        sorted.sort(Comparator.comparing(NormalizedRecipe::recipeId));
        Map<String, String> names = new TreeMap<>();
        for (NormalizedRecipe recipe : sorted) {
            if (recipe.machineIconKey() != null) {
                names.put(recipe.machineIconKey().canonicalId(), recipe.machineIconKey().displayName());
            }
            for (IngredientSlot slot : recipe.inputs()) {
                for (ResourceKey key : slot.candidates()) {
                    names.put(key.canonicalId(), key.displayName());
                }
                slot.remainders().values().forEach(
                        left -> names.put(left.resource().canonicalId(), left.resource().displayName()));
            }
            for (OutputSlot slot : recipe.outputs()) {
                names.put(slot.resource().canonicalId(), slot.resource().displayName());
            }
        }
        JsonObject header = new JsonObject();
        header.addProperty("schema", SCHEMA_VERSION);
        header.addProperty("recipes", sorted.size());
        JsonObject nameObject = new JsonObject();
        names.forEach(nameObject::addProperty);
        header.add("names", nameObject);
        out.write(GSON.toJson(header));
        out.write('\n');
        for (NormalizedRecipe recipe : sorted) {
            out.write(GSON.toJson(encode(recipe)));
            out.write('\n');
        }
        out.flush();
    }

    public static List<NormalizedRecipe> read(Reader in) throws IOException {
        BufferedReader reader = in instanceof BufferedReader buffered ? buffered : new BufferedReader(in);
        String first = reader.readLine();
        if (first == null) {
            throw new IllegalArgumentException("Empty recipe dump");
        }
        JsonObject header = JsonParser.parseString(first).getAsJsonObject();
        int schema = header.get("schema").getAsInt();
        if (schema != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported recipe dump schema: " + schema);
        }
        Map<String, String> names = new HashMap<>();
        for (Map.Entry<String, JsonElement> e : header.getAsJsonObject("names").entrySet()) {
            if (!e.getValue().isJsonNull()) {
                names.put(e.getKey(), e.getValue().getAsString());
            }
        }
        List<NormalizedRecipe> recipes = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null) {
            if (!line.isBlank()) {
                recipes.add(decode(JsonParser.parseString(line).getAsJsonObject(), names));
            }
        }
        int expected = header.get("recipes").getAsInt();
        if (recipes.size() != expected) {
            String reason = recipes.size() < expected ? "truncated" : "longer than declared";
            throw new IllegalArgumentException("Recipe dump is " + reason + ": " + recipes.size() + " of " + expected);
        }
        return recipes;
    }

    private static JsonObject encode(NormalizedRecipe recipe) {
        JsonObject obj = new JsonObject();
        obj.addProperty("id", recipe.recipeId());
        obj.addProperty("category", recipe.categoryId());
        obj.addProperty("machine", recipe.machineDisplayName());
        if (recipe.machineIconKey() != null) {
            obj.addProperty("icon", recipe.machineIconKey().canonicalId());
        }
        obj.addProperty("source", recipe.sourceAdapter());
        obj.addProperty("priority", recipe.priorityScore());
        ProcessSpec spec = recipe.processSpec();
        obj.addProperty("ticks", spec.baseTicks().toExactString());
        obj.addProperty("fe", spec.baseFePerTick().toExactString());
        obj.addProperty("accuracy", spec.accuracy().name());
        obj.addProperty("formula", spec.formulaId());
        if (spec.isInstant()) {
            obj.addProperty("instant", true);
        }
        JsonArray inputs = new JsonArray();
        for (IngredientSlot slot : recipe.inputs()) {
            JsonObject in = new JsonObject();
            JsonArray candidates = new JsonArray();
            slot.candidates().forEach(key -> candidates.add(key.canonicalId()));
            in.add("c", candidates);
            if (slot.tagId() != null) {
                in.addProperty("tag", slot.tagId());
            }
            in.addProperty("n", slot.amount().toExactString());
            in.addProperty("p", slot.chance().toExactString());
            if (slot.catalyst()) {
                in.addProperty("catalyst", true);
            }
            if (slot.affectedBySecondaryUpgrade()) {
                in.addProperty("secondary", true);
            }
            if (!slot.remainders().isEmpty()) {
                JsonObject left = new JsonObject();
                slot.remainders().forEach((candidate, remainder) -> {
                    JsonObject r = new JsonObject();
                    r.addProperty("r", remainder.resource().canonicalId());
                    r.addProperty("n", remainder.amountPerUnit().toExactString());
                    left.add(candidate.canonicalId(), r);
                });
                in.add("left", left);
            }
            inputs.add(in);
        }
        obj.add("in", inputs);
        JsonArray outputs = new JsonArray();
        for (OutputSlot slot : recipe.outputs()) {
            JsonObject out = new JsonObject();
            out.addProperty("r", slot.resource().canonicalId());
            out.addProperty("n", slot.amount().toExactString());
            out.addProperty("p", slot.chance().toExactString());
            outputs.add(out);
        }
        obj.add("out", outputs);
        return obj;
    }

    private static NormalizedRecipe decode(JsonObject obj, Map<String, String> names) {
        List<IngredientSlot> inputs = new ArrayList<>();
        for (JsonElement element : obj.getAsJsonArray("in")) {
            JsonObject in = element.getAsJsonObject();
            List<ResourceKey> candidates = new ArrayList<>();
            for (JsonElement c : in.getAsJsonArray("c")) {
                candidates.add(key(c.getAsString(), names));
            }
            inputs.add(new IngredientSlot(
                    candidates,
                    hasNonNull(in, "tag") ? in.get("tag").getAsString() : null,
                    BigRational.parse(in.get("n").getAsString()),
                    BigRational.parse(in.get("p").getAsString()),
                    hasNonNull(in, "catalyst") && in.get("catalyst").getAsBoolean(),
                    hasNonNull(in, "secondary") && in.get("secondary").getAsBoolean(),
                    remainders(in, names)));
        }
        List<OutputSlot> outputs = new ArrayList<>();
        for (JsonElement element : obj.getAsJsonArray("out")) {
            JsonObject out = element.getAsJsonObject();
            outputs.add(OutputSlot.withChance(
                    key(out.get("r").getAsString(), names),
                    BigRational.parse(out.get("n").getAsString()),
                    BigRational.parse(out.get("p").getAsString())));
        }
        // Tiers, upgrades and formulas are not kept (architecture 6.1): the spec read back is passthrough
        // and says so; the dump line still names the formula the game used
        ProcessSpec spec = hasNonNull(obj, "instant") && obj.get("instant").getAsBoolean()
                ? ProcessSpec.instant()
                : ProcessSpec.simple(
                        BigRational.parse(obj.get("ticks").getAsString()),
                        BigRational.parse(obj.get("fe").getAsString()),
                        AccuracyLevel.valueOf(obj.get("accuracy").getAsString()));
        return new NormalizedRecipe(
                obj.get("id").getAsString(),
                obj.get("category").getAsString(),
                obj.get("machine").getAsString(),
                hasNonNull(obj, "icon") ? key(obj.get("icon").getAsString(), names) : null,
                inputs,
                outputs,
                spec,
                obj.get("source").getAsString(),
                obj.get("priority").getAsInt());
    }

    private static Map<ResourceKey, IngredientSlot.Remainder> remainders(JsonObject in, Map<String, String> names) {
        if (!hasNonNull(in, "left")) {
            return Map.of();
        }
        Map<ResourceKey, IngredientSlot.Remainder> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> e : in.getAsJsonObject("left").entrySet()) {
            JsonObject r = e.getValue().getAsJsonObject();
            result.put(key(e.getKey(), names), new IngredientSlot.Remainder(
                    key(r.get("r").getAsString(), names), BigRational.parse(r.get("n").getAsString())));
        }
        return result;
    }

    private static boolean hasNonNull(JsonObject obj, String member) {
        return obj.has(member) && !obj.get(member).isJsonNull();
    }

    private static ResourceKey key(String canonical, Map<String, String> names) {
        return ResourceKey.parseCanonical(canonical, names.get(canonical));
    }
}
