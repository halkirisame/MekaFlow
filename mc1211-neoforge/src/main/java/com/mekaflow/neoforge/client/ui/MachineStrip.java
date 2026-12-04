package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.MachineRequirement;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.ResourceKey;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Machine strip: a slot row at the bottom-left of the canvas showing every machine the chart
 * needs, with the machine count drawn like an item stack size.
 *
 * <p>Left-click selects the next production node that uses the machine and centers it;
 * right-click opens the machine's recipe. When the row does not fit, the last slot becomes
 * {@code +N} and opens the summary's Machines tab.</p>
 *
 * <p>Rows, icons and tooltips are built once per {@link FlowGraph} instance. The screen calls
 * {@link #layout} before drawing and before every hit test, so the geometry always matches the
 * current canvas.</p>
 */
final class MachineStrip {
    /** Summary tab index of the Machines list (Raw, ME Stock, Machines, Power / Time). */
    static final int SUMMARY_MACHINES_TAB = 2;

    private static final int SLOT = 18;
    private static final int PAD = 3;
    private static final int MARGIN = 6;
    /** Canvas height below which the strip would crowd the chart. */
    private static final int MIN_CANVAS_H = 80;
    private static final float Z_TEXT = 180.0f;

    private final ChartSessionState session;
    private Consumer<NodeLayout> onFocusNode = layout -> { };
    private Consumer<ResourceKey> onMachineRecipe = key -> { };
    private Runnable onOpenList = () -> { };

    @Nullable
    private FlowGraph cachedGraph;
    private List<Entry> entries = List.of();
    private Map<String, Integer> entryByNode = Map.of();

    private int x;
    private int y;
    private int w;
    private int h;
    private int visible;
    private boolean overflow;
    private int moreCount;
    private String moreText = "";
    @Nullable
    private List<Component> moreTooltip;

    MachineStrip(ChartSessionState session) {
        this.session = session;
    }

    void setOnFocusNode(Consumer<NodeLayout> onFocusNode) {
        this.onFocusNode = Objects.requireNonNull(onFocusNode);
    }

    void setOnMachineRecipe(Consumer<ResourceKey> onMachineRecipe) {
        this.onMachineRecipe = Objects.requireNonNull(onMachineRecipe);
    }

    void setOnOpenList(Runnable onOpenList) {
        this.onOpenList = Objects.requireNonNull(onOpenList);
    }

    /**
     * Places the strip at the bottom-left of the canvas, ending before {@code rightLimit}
     * (the minimap's left frame or the canvas edge). Hidden when nothing fits.
     */
    void layout(int canvasX, int canvasY, int canvasW, int canvasH, int rightLimit) {
        refresh();
        w = 0;
        visible = 0;
        overflow = false;
        int n = entries.size();
        int left = canvasX + MARGIN;
        int maxSlots = (Math.min(rightLimit, canvasX + canvasW) - MARGIN - left - 2 * PAD) / SLOT;
        if (n == 0 || maxSlots < 1 || canvasH < MIN_CANVAS_H) {
            return;
        }
        if (n <= maxSlots) {
            visible = n;
        } else {
            visible = maxSlots - 1;
            overflow = true;
            if (moreTooltip == null || moreCount != n - visible) {
                moreCount = n - visible;
                moreText = "+" + moreCount;
                moreTooltip = List.of(
                        Component.translatable("screen.mekaflow.strip.more", moreCount)
                                .withStyle(ChatFormatting.GOLD),
                        Component.translatable("screen.mekaflow.strip.more_hint")
                                .withStyle(ChatFormatting.DARK_GRAY));
            }
        }
        int slots = visible + (overflow ? 1 : 0);
        w = slots * SLOT + 2 * PAD;
        h = SLOT + 2 * PAD;
        x = left;
        y = canvasY + canvasH - MARGIN - h;
    }

    boolean isOver(double mouseX, double mouseY) {
        return w > 0 && mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    void render(GuiGraphics graphics, Font font, int mouseX, int mouseY) {
        if (w <= 0) {
            return;
        }
        VanillaGuiStyle.drawPanel(graphics, x, y, w, h);
        int slots = visible + (overflow ? 1 : 0);
        int sy = y + PAD;
        for (int i = 0; i < slots; i++) {
            VanillaGuiStyle.drawInsetSlot(graphics, slotX(i), sy);
        }
        // Ring the machine of the selected production node, so the strip reads as a legend.
        String selected = session.selectedNodeId();
        Integer selectedEntry = selected == null ? null : entryByNode.get(selected);
        if (selectedEntry != null && selectedEntry < visible) {
            int sx = slotX(selectedEntry);
            VanillaGuiStyle.drawOutline(graphics, sx - 1, sy - 1, sx + SLOT + 1, sy + SLOT + 1,
                    VanillaGuiStyle.NODE_PROD_ACCENT);
        }
        for (int i = 0; i < visible; i++) {
            Entry e = entries.get(i);
            if (e.key != null) {
                ResourceIconRenderer.render(graphics, e.key, slotX(i) + 1, sy + 1, 1.0f);
            }
        }

        // Counts and veils sit above the item icons, like vanilla stack sizes.
        graphics.pose().pushPose();
        graphics.pose().translate(0.0f, 0.0f, Z_TEXT);
        for (int i = 0; i < visible; i++) {
            Entry e = entries.get(i);
            int sx = slotX(i);
            if (e.key == null) {
                graphics.drawString(font, e.initial, sx + 9 - font.width(e.initial) / 2, sy + 5,
                        VanillaGuiStyle.TEXT, false);
            }
            if (!e.count.isEmpty()) {
                graphics.drawString(font, e.count, sx + SLOT - font.width(e.count), sy + 10,
                        VanillaGuiStyle.TEXT_BTN, true);
            }
        }
        if (overflow) {
            String more = moreText;
            int sx = slotX(visible);
            graphics.drawString(font, more, sx + 9 - font.width(more) / 2, sy + 5,
                    VanillaGuiStyle.TEXT_BTN, true);
        }
        int hovered = slotAt(mouseX, mouseY);
        if (hovered >= 0) {
            int sx = slotX(hovered);
            graphics.fill(sx + 1, sy + 1, sx + SLOT - 1, sy + SLOT - 1, VanillaGuiStyle.SLOT_HOVER);
        }
        graphics.pose().popPose();
    }

    @Nullable
    List<Component> tooltipAt(double mouseX, double mouseY) {
        int slot = slotAt(mouseX, mouseY);
        if (slot < 0) {
            return null;
        }
        return slot < visible ? entries.get(slot).tooltip : moreTooltip;
    }

    /** Consumes every click on the strip so nodes under it are never hit. */
    boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!isOver(mouseX, mouseY)) {
            return false;
        }
        int slot = slotAt(mouseX, mouseY);
        if (slot < 0) {
            return true;
        }
        if (slot >= visible) {
            if (button == 0) {
                onOpenList.run();
            }
            return true;
        }
        Entry e = entries.get(slot);
        if (button == 0) {
            focusNext(e);
        } else if (button == 1 && e.key != null) {
            onMachineRecipe.accept(e.key);
        }
        return true;
    }

    private void focusNext(Entry e) {
        ChartLayout layout = session.layout();
        if (e.nodeIds.isEmpty() || layout == null) {
            return;
        }
        // Next node after the selected one when it already uses this machine, else the first.
        int start = e.nodeIds.indexOf(session.selectedNodeId()) + 1;
        String nodeId = e.nodeIds.get(start % e.nodeIds.size());
        session.setSelectedNodeId(nodeId);
        NodeLayout nl = layout.nodes().get(nodeId);
        if (nl != null) {
            onFocusNode.accept(nl);
        }
    }

    private int slotX(int i) {
        return x + PAD + i * SLOT;
    }

    private int slotAt(double mouseX, double mouseY) {
        if (!isOver(mouseX, mouseY) || mouseY < y + PAD || mouseY >= y + PAD + SLOT) {
            return -1;
        }
        int i = (int) Math.floor((mouseX - x - PAD) / SLOT);
        return i >= 0 && i < visible + (overflow ? 1 : 0) ? i : -1;
    }

    // --- Cache -------------------------------------------------------------------------------

    private void refresh() {
        FlowGraph graph = session.graph();
        if (graph == cachedGraph) {
            return;
        }
        cachedGraph = graph;
        if (graph == null) {
            entries = List.of();
            entryByNode = Map.of();
            return;
        }
        List<Entry> built = new ArrayList<>();
        Map<String, Integer> byNode = new HashMap<>();
        for (MachineRequirement m : graph.summary().requiredMachines()) {
            if (m.ceilingMachines().signum() <= 0) {
                continue;
            }
            List<String> nodeIds = nodesUsing(graph, m);
            for (String id : nodeIds) {
                byNode.putIfAbsent(id, built.size());
            }
            ResourceKey key = MachineResourceResolver.resolveForRequirement(graph, m);
            built.add(new Entry(key, initial(m.machineDisplayName()), countText(m.ceilingMachines()),
                    nodeIds, buildTooltip(m, key, nodeIds.size())));
        }
        entries = List.copyOf(built);
        entryByNode = Map.copyOf(byNode);
    }

    /** Production nodes counted in {@code m}, matching the solver's machine grouping. */
    private static List<String> nodesUsing(FlowGraph graph, MachineRequirement m) {
        List<String> exact = new ArrayList<>();
        List<String> sameCategory = new ArrayList<>();
        for (FlowNode node : graph.nodes().values()) {
            if (node.kind() != NodeKind.PRODUCTION || node.recipe() == null
                    || !node.craftCount().isPositive()
                    || !Objects.equals(node.recipe().categoryId(), m.categoryId())) {
                continue;
            }
            sameCategory.add(node.nodeId());
            if (Objects.equals(node.recipe().machineDisplayName(), m.machineDisplayName())
                    && Objects.equals(node.appliedTier(), m.tier())
                    && Objects.equals(node.appliedUpgrades(), m.upgrades())) {
                exact.add(node.nodeId());
            }
        }
        return List.copyOf(exact.isEmpty() ? sameCategory : exact);
    }

    private static List<Component> buildTooltip(MachineRequirement m, @Nullable ResourceKey key, int steps) {
        List<Component> lines = new ArrayList<>(5);
        lines.add(Component.literal(m.machineDisplayName() + " [" + MachineResourceResolver.tierName(m.tier()) + "]")
                .withStyle(ChatFormatting.GOLD));
        String count = "×" + m.ceilingMachines();
        if (!BigRational.of(m.ceilingMachines()).equals(m.exactMachines())) {
            count += " (" + QuantityFormatter.formatCount(m.exactMachines()) + ")";
        }
        lines.add(Component.translatable("screen.mekaflow.strip.count", count).withStyle(ChatFormatting.WHITE));
        if (m.activeFePerTick().isPositive()) {
            lines.add(Component.translatable("screen.mekaflow.strip.power",
                    QuantityFormatter.formatEnergyPerTick(m.activeFePerTick())).withStyle(ChatFormatting.GRAY));
        }
        lines.add(Component.translatable("screen.mekaflow.strip.steps", steps).withStyle(ChatFormatting.GRAY));
        lines.add(Component.translatable(key != null ? "screen.mekaflow.strip.hint" : "screen.mekaflow.strip.hint_no_icon")
                .withStyle(ChatFormatting.DARK_GRAY));
        return List.copyOf(lines);
    }

    /** Stack-size style count: up to 999, then thousands as {@code 12k}. */
    private static String countText(BigInteger count) {
        if (count.compareTo(BigInteger.valueOf(1000)) < 0) {
            return count.toString();
        }
        return count.divide(BigInteger.valueOf(1000)) + "k";
    }

    private static String initial(String name) {
        return name == null || name.isEmpty() ? "?" : name.substring(0, name.offsetByCodePoints(0, 1));
    }

    private record Entry(@Nullable ResourceKey key, String initial, String count,
                         List<String> nodeIds, List<Component> tooltip) {
    }
}
