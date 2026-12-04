package com.mekaflow.forge.client.ui;

import com.mekaflow.core.graph.CalculationMode;
import com.mekaflow.core.graph.EdgeKind;
import com.mekaflow.core.graph.FlowEdge;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.graph.FlowNode;
import com.mekaflow.core.graph.NodeKind;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.EdgeLayout;
import com.mekaflow.core.layout.LayoutDirection;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.layout.Point2D;
import com.mekaflow.core.layout.SugiyamaLayoutEngine;
import com.mekaflow.core.math.BigRational;
import com.mekaflow.core.math.QuantityFormatter;
import com.mekaflow.core.model.MachineTier;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.core.model.UpgradeType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * World-space canvas renderer shared by the interactive screen and the tiled PNG exporter.
 *
 * <p>Uses Minecraft vanilla GUI styling (light stone cards with recessed slots over a dark
 * advancement-style canvas) and aggressive per-layout / per-graph caching with strict render pass
 * separation (edges -> card fills -> texts -> item icons) to sustain high FPS on large charts.</p>
 */
public final class ChartCanvasRenderer {

    public static final int COLOR_BACKGROUND = VanillaGuiStyle.CANVAS_BG;
    public static final int COLOR_TOOLBAR = VanillaGuiStyle.PANEL;

    /** LOD levels (§4.3): full world-space card, shrunk card with screen-space contents, icon tile. */
    public static final int LOD_DETAIL = 0;
    public static final int LOD_COMPACT = 1;
    public static final int LOD_TILE = 2;

    public static final double TRUNCATE_BADGE_SIZE = 10.0d;

    private static final int BEZIER_SEGMENTS = 16;
    private static final double EDGE_CULL_MARGIN = 48.0d;
    private static final double NODE_CULL_MARGIN = 8.0d;
    private static final double ARROW_LENGTH = 8.5d;
    private static final double SPATIAL_CELL_SIZE = 256.0d;

    private static final int ITEM_SLOT_X = 8;
    private static final int ITEM_SLOT_Y = 4;
    private static final int MACHINE_SLOT_X = 8;
    private static final int MACHINE_SLOT_Y = 44;
    private static final int SLOT_SIZE = 18;
    private static final int DIVIDER_Y = 36;
    private static final int STRIPE_X = 2;
    private static final int STRIPE_W = 4;

    // --- LOD (§4.3) ---------------------------------------------------------------------------
    /** Screen-space text: one font pixel = this many physical pixels. */
    private static final double TEXT_PHYS_PX = 2.0d;
    private static final double TEXT_SCALE_MIN = 0.5d;
    /** L0 starts where the world-space card text reaches this many physical pixels per font pixel. */
    private static final double DETAIL_TEXT_PHYS_PX = 1.5d;
    private static final double DETAIL_ZOOM_MIN = 0.375d;

    private static final double NODE_W = SugiyamaLayoutEngine.DEFAULT_NODE_WIDTH;
    private static final double NODE_H = SugiyamaLayoutEngine.DEFAULT_NODE_HEIGHT;

    // L1 screen-space card contents (GUI px unless noted)
    private static final int COMPACT_ICON_MIN = 8;
    private static final int COMPACT_ICON_MAX = 16;
    private static final int COMPACT_PAD_RIGHT = 2;
    private static final int COMPACT_TEXT_GAP = 2;
    /** Font units: name line (9) + quantity glyphs (8) + 1 above + 1 below. */
    private static final int TWO_LINE_FONT_H = 19;
    /** Font units: quantity glyphs (8) + 1 above + 1 below. */
    private static final int ONE_LINE_FONT_H = 10;
    /** Font units: narrowest text column worth a name line (about two glyphs and an ellipsis). */
    private static final int NAME_MIN_FONT_W = 18;
    /** Font units: narrowest text column worth a quantity line (about four digits). */
    private static final int QTY_MIN_FONT_W = 20;

    // L2 icon tiles (GUI px)
    private static final int TILE_MAX_PX = 18;
    private static final int TILE_GAP_PX = 2;
    /** Below this the tile has no icon and becomes a plain square of the kind colour. */
    private static final int TILE_ICON_MIN_PX = 8;
    private static final int TILE_SQUARE_MIN_PX = 3;
    /** Tiles fall back to plain squares above this many visible nodes: every icon is a separate draw call. */
    private static final int TILE_ICON_MAX_NODES = 400;
    /**
     * World units added above and below each card in the spatial grid: a tile (plus its 1px hit
     * margin) is at most half a layout pitch tall, which overhangs the 68-unit card vertically.
     */
    private static final double TILE_GRID_MARGIN = 64.0d;

    /** Edge alpha for edges unrelated to the hover / selection when zoomed out (L1/L2), about 30%. */
    private static final int EDGE_FADED_ALPHA = 0x4D;

    private static final double DASH_LEN = 4.0d;
    private static final double GAP_LEN = 3.0d;

    // --- Render caches (rebuilt only when layout / graph / selection / language changes) ----
    @Nullable
    private static ChartLayout cachedLayoutRef;
    @Nullable
    private static LayoutCache cachedLayout;

    @Nullable
    private static FlowGraph cachedGraphRef;
    @Nullable
    private static Language cachedLanguageRef;
    private static boolean cachedStockDiff;
    @Nullable
    private static Map<String, NodeVisual> cachedNodeVisuals;

    @Nullable
    private static FlowGraph cachedHighlightGraphRef;
    @Nullable
    private static String cachedHighlightNodeId;
    private static Set<String> cachedHighlightedNodes = Set.of();

    @Nullable
    private static Lod cachedLod;
    private static double cachedLodZoom = Double.NaN;
    private static double cachedLodGuiScale = Double.NaN;
    @Nullable
    private static LayoutDirection cachedLodDirection;

    private static final List<VisibleNode> VISIBLE_SCRATCH = new ArrayList<>(128);
    private static final List<ScreenNode> SCREEN_SCRATCH = new ArrayList<>(128);

    private ChartCanvasRenderer() {
    }

    /**
     * Draws the advancement-style dark canvas background and world-aligned grid lines.
     */
    public static void renderCanvasBackground(GuiGraphics graphics, ChartViewport viewport,
                                              int canvasX, int canvasY, int canvasW, int canvasH) {
        if (canvasW <= 0 || canvasH <= 0) {
            return;
        }
        // Background + grid lines are plain fills: batch them into one draw call (§6.1).
        graphics.drawManaged(() -> drawCanvasBackground(graphics, viewport, canvasX, canvasY, canvasW, canvasH));
    }

    private static void drawCanvasBackground(GuiGraphics graphics, @Nullable ChartViewport viewport,
                                             int canvasX, int canvasY, int canvasW, int canvasH) {
        graphics.fill(canvasX, canvasY, canvasX + canvasW, canvasY + canvasH, VanillaGuiStyle.CANVAS_BG);

        if (viewport != null) {
            double zoom = viewport.zoom();
            double worldLeft = viewport.screenToWorldX(0.0d);
            double worldTop = viewport.screenToWorldY(0.0d);
            double worldRight = viewport.screenToWorldX(canvasW);
            double worldBottom = viewport.screenToWorldY(canvasH);

            double minorScreenStep = 32.0d * zoom;
            if (minorScreenStep >= 8.0d) {
                drawGridLines(graphics, viewport, canvasX, canvasY, canvasW, canvasH,
                        worldLeft, worldTop, worldRight, worldBottom, 32.0d, VanillaGuiStyle.CANVAS_GRID_MINOR);
            }
            double majorScreenStep = 256.0d * zoom;
            if (majorScreenStep >= 8.0d) {
                drawGridLines(graphics, viewport, canvasX, canvasY, canvasW, canvasH,
                        worldLeft, worldTop, worldRight, worldBottom, 256.0d, VanillaGuiStyle.CANVAS_GRID_MAJOR);
            }
        }
    }

    /**
     * Draws the engraved inner frame around the canvas viewport.
     */
    public static void renderCanvasFrame(GuiGraphics graphics, int canvasX, int canvasY,
                                         int canvasW, int canvasH) {
        if (canvasW < 4 || canvasH < 4) {
            return;
        }
        VanillaGuiStyle.drawOutline(graphics, canvasX, canvasY, canvasX + canvasW, canvasY + canvasH,
                VanillaGuiStyle.PANEL_SH);
        VanillaGuiStyle.drawOutline(graphics, canvasX + 1, canvasY + 1,
                canvasX + canvasW - 1, canvasY + canvasH - 1, VanillaGuiStyle.CANVAS_FRAME_IN);
    }

    private static void drawGridLines(GuiGraphics graphics, ChartViewport viewport,
                                      int canvasX, int canvasY, int canvasW, int canvasH,
                                      double worldLeft, double worldTop,
                                      double worldRight, double worldBottom,
                                      double step, int color) {
        int xEnd = canvasX + canvasW;
        int yEnd = canvasY + canvasH;
        double startX = Math.floor(worldLeft / step) * step;
        for (double wx = startX; wx <= worldRight; wx += step) {
            int sx = canvasX + (int) Math.round(viewport.worldToScreenX(wx));
            if (sx >= canvasX && sx < xEnd) {
                graphics.fill(sx, canvasY, sx + 1, yEnd, color);
            }
        }
        double startY = Math.floor(worldTop / step) * step;
        for (double wy = startY; wy <= worldBottom; wy += step) {
            int sy = canvasY + (int) Math.round(viewport.worldToScreenY(wy));
            if (sy >= canvasY && sy < yEnd) {
                graphics.fill(canvasX, sy, xEnd, sy + 1, color);
            }
        }
    }

    /**
     * Draws the complete chart in world coordinates (overload kept for {@link TiledPngExporter}).
     */
    public static void renderWorld(GuiGraphics graphics,
                                   @Nullable FlowGraph graph,
                                   @Nullable ChartLayout layout,
                                   @Nullable String selectedNodeId,
                                   @Nullable String searchQuery,
                                   double zoom,
                                   double clipMinX,
                                   double clipMinY,
                                   double clipMaxX,
                                   double clipMaxY) {
        renderWorld(graphics, graph, layout, selectedNodeId, null, false, searchQuery,
                ChartSessionState.getInstance().stockDiffEnabled(), zoom,
                clipMinX, clipMinY, clipMaxX, clipMaxY);
    }

    /**
     * Draws the complete chart in world coordinates with batched render passes.
     *
     * @param hoveredMachine whether the cursor is over the hovered node's machine slot
     * @param stockDiff      whether ME stock diff is enabled (uncovered raw demand is drawn as a shortage)
     */
    public static void renderWorld(GuiGraphics graphics,
                                   @Nullable FlowGraph graph,
                                   @Nullable ChartLayout layout,
                                   @Nullable String selectedNodeId,
                                   @Nullable String hoveredNodeId,
                                   boolean hoveredMachine,
                                   @Nullable String searchQuery,
                                   boolean stockDiff,
                                   double zoom,
                                   double clipMinX,
                                   double clipMinY,
                                   double clipMaxX,
                                   double clipMaxY) {
        if (graph == null || layout == null || layout.nodes().isEmpty()) {
            return;
        }
        Font font = font();
        LayoutCache layoutCache = getLayoutCache(layout);
        Map<String, NodeVisual> visuals = getNodeVisuals(graph, font, stockDiff);
        Set<String> highlighted = getHighlightedNodes(graph, selectedNodeId);
        String query = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        int lod = lodFor(zoom, layout.direction()).level();

        // Pass 1: Edges (single batched GPU submission, zero per-frame geometry allocation)
        drawEdges(graphics, layoutCache, selectedNodeId, hoveredNodeId, highlighted, zoom, lod,
                clipMinX, clipMinY, clipMaxX, clipMaxY);

        // L2 draws no card at all: the tiles are drawn in screen space (renderScreenSpaceNodes).
        if (lod == LOD_TILE) {
            return;
        }

        // Collect visible nodes once (selected node last so its highlight sits cleanly on top)
        VISIBLE_SCRATCH.clear();
        VisibleNode selectedVisible = null;
        double minX = clipMinX - NODE_CULL_MARGIN;
        double minY = clipMinY - NODE_CULL_MARGIN;
        double maxX = clipMaxX + NODE_CULL_MARGIN;
        double maxY = clipMaxY + NODE_CULL_MARGIN;

        for (NodeLayout nl : layout.nodes().values()) {
            if (nl.right() < minX || nl.bottom() < minY || nl.x() > maxX || nl.y() > maxY) {
                continue;
            }
            NodeVisual visual = visuals.get(nl.nodeId());
            if (visual == null) {
                continue;
            }
            boolean isSelected = nl.nodeId().equals(selectedNodeId);
            boolean isHovered = nl.nodeId().equals(hoveredNodeId);
            boolean isSearched = !query.isEmpty() && visual.searchLower.contains(query);
            VisibleNode vn = new VisibleNode(nl, visual, isSelected, isHovered, isSearched);
            if (isSelected) {
                selectedVisible = vn;
            } else {
                VISIBLE_SCRATCH.add(vn);
            }
        }
        if (selectedVisible != null) {
            VISIBLE_SCRATCH.add(selectedVisible);
        }
        if (VISIBLE_SCRATCH.isEmpty()) {
            return;
        }

        // Pass 2: All card fills, bevels, stripes, recessed slots, dividers, badge BGs & outlines.
        // GuiGraphics#fill flushes after every quad unless managed, so the whole pass is one draw call (§6.1).
        graphics.drawManaged(() -> {
            for (int i = 0, size = VISIBLE_SCRATCH.size(); i < size; i++) {
                drawNodeBackground(graphics, VISIBLE_SCRATCH.get(i), lod);
            }
        });

        // Pass 3: All world-space texts (L0 only; L1 draws screen-space labels outside world pose)
        if (lod == LOD_DETAIL && font != null) {
            graphics.drawManaged(() -> {
                for (int i = 0, size = VISIBLE_SCRATCH.size(); i < size; i++) {
                    drawNodeTexts(graphics, font, VISIBLE_SCRATCH.get(i));
                }
            });
        }

        // Pass 4: All item/fluid/chemical icons & machine icons in the L0 card slots. L1 draws its
        // icons in screen space (renderScreenSpaceNodes).
        // Icon rendering flushes per item in vanilla, so it stays outside the managed sections.
        if (lod == LOD_DETAIL) {
            for (int i = 0, size = VISIBLE_SCRATCH.size(); i < size; i++) {
                drawNodeIcons(graphics, VISIBLE_SCRATCH.get(i));
            }
        }

        // Machine slot hover (§4.2): vanilla-style white veil over the icon, drawn after the icons.
        if (lod == LOD_DETAIL && hoveredMachine && hoveredNodeId != null) {
            NodeLayout hl = layout.nodes().get(hoveredNodeId);
            NodeVisual hv = visuals.get(hoveredNodeId);
            if (hl != null && hv != null && hv.hasMachine) {
                int hx = (int) Math.round(hl.x()) + MACHINE_SLOT_X + 1;
                int hy = (int) Math.round(hl.y()) + MACHINE_SLOT_Y + 1;
                graphics.fillGradient(RenderType.guiOverlay(), hx, hy, hx + 16, hy + 16,
                        VanillaGuiStyle.SLOT_HOVER, VanillaGuiStyle.SLOT_HOVER, 0);
            }
        }
    }

    /**
     * Draws the zoomed-out node contents in screen space (§4.3), after the world pass.
     *
     * <p>L1: the item icon (8-16px), name and required amount on the shrunk world card, with text at
     * {@link #textScale} so it stays two physical pixels per font pixel. L2: a slot-like icon tile
     * centred on each card (the world pass draws no card at this level). Screen space keeps icons
     * and text pixel-aligned at zoom levels where world-space contents would blur or vanish.
     * Selection, hover and search rings are drawn here at 1px for both levels.</p>
     */
    public static void renderScreenSpaceNodes(GuiGraphics graphics,
                                              @Nullable FlowGraph graph,
                                              @Nullable ChartLayout layout,
                                              ChartViewport viewport,
                                              @Nullable String selectedNodeId,
                                              @Nullable String hoveredNodeId,
                                              @Nullable String searchQuery,
                                              int canvasX, int canvasY, int canvasW, int canvasH) {
        if (graph == null || layout == null || viewport == null) {
            return;
        }
        double zoom = viewport.zoom();
        Lod lod = lodFor(zoom, layout.direction());
        if (lod.level() == LOD_DETAIL) {
            return;
        }
        Font font = font();
        if (font == null) {
            return;
        }
        Map<String, NodeVisual> visuals = getNodeVisuals(graph, font, cachedStockDiff);
        String query = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        // Tiles overhang the card vertically, so cull with the grid margin above and below.
        double marginY = lod.level() == LOD_TILE ? TILE_GRID_MARGIN : NODE_CULL_MARGIN;
        double clipMinX = viewport.screenToWorldX(0.0d) - NODE_CULL_MARGIN;
        double clipMinY = viewport.screenToWorldY(0.0d) - marginY;
        double clipMaxX = viewport.screenToWorldX(canvasW) + NODE_CULL_MARGIN;
        double clipMaxY = viewport.screenToWorldY(canvasH) + marginY;

        SCREEN_SCRATCH.clear();
        ScreenNode selectedScreen = null;
        for (NodeLayout nl : layout.nodes().values()) {
            if (nl.right() < clipMinX || nl.bottom() < clipMinY || nl.x() > clipMaxX || nl.y() > clipMaxY) {
                continue;
            }
            NodeVisual visual = visuals.get(nl.nodeId());
            if (visual == null) {
                continue;
            }
            boolean isSelected = nl.nodeId().equals(selectedNodeId);
            ScreenNode sn = new ScreenNode(visual,
                    canvasX + (int) Math.round(viewport.worldToScreenX(nl.x())),
                    canvasY + (int) Math.round(viewport.worldToScreenY(nl.y())),
                    canvasX + (int) Math.round(viewport.worldToScreenX(nl.right())),
                    canvasY + (int) Math.round(viewport.worldToScreenY(nl.bottom())),
                    canvasX + (int) Math.round(viewport.worldToScreenX(nl.centerX())),
                    canvasY + (int) Math.round(viewport.worldToScreenY(nl.centerY())),
                    isSelected,
                    nl.nodeId().equals(hoveredNodeId),
                    !query.isEmpty() && visual.searchLower().contains(query));
            if (isSelected) {
                selectedScreen = sn;
            } else {
                SCREEN_SCRATCH.add(sn);
            }
        }
        if (selectedScreen != null) {
            SCREEN_SCRATCH.add(selectedScreen);
        }
        if (SCREEN_SCRATCH.isEmpty()) {
            return;
        }
        if (lod.level() == LOD_COMPACT) {
            drawCompactNodes(graphics, font, lod, compactPadLeft(zoom));
        } else {
            drawTileNodes(graphics, lod);
        }
    }

    private static void drawCompactNodes(GuiGraphics graphics, Font font, Lod lod, int padLeft) {
        int icon = lod.iconPx();
        // Rings and slots are plain fills: one managed batch (§6.1).
        graphics.drawManaged(() -> {
            for (int i = 0, size = SCREEN_SCRATCH.size(); i < size; i++) {
                ScreenNode n = SCREEN_SCRATCH.get(i);
                drawScreenRings(graphics, n, n.left(), n.top(), n.right(), n.bottom());
                if (compactSlot(icon, n.height())) {
                    VanillaGuiStyle.drawInsetSlot(graphics, n.left() + padLeft,
                            n.top() + (n.height() - icon) / 2 - 1);
                }
            }
        });
        // Texts in font units under one scaled pose, so a font pixel is textScale GUI px.
        float s = lod.textScale();
        graphics.pose().pushPose();
        graphics.pose().scale(s, s, 1.0f);
        graphics.drawManaged(() -> {
            for (int i = 0, size = SCREEN_SCRATCH.size(); i < size; i++) {
                drawCompactTexts(graphics, font, lod, padLeft, SCREEN_SCRATCH.get(i));
            }
        });
        graphics.pose().popPose();
        // Icon rendering flushes per item, so it stays outside the managed sections.
        float iconScale = icon / 16.0f;
        for (int i = 0, size = SCREEN_SCRATCH.size(); i < size; i++) {
            ScreenNode n = SCREEN_SCRATCH.get(i);
            int iconX = n.left() + padLeft + (compactSlot(icon, n.height()) ? 1 : 0);
            int iconY = n.top() + (n.height() - icon) / 2;
            ResourceIconRenderer.render(graphics, n.visual().primaryResource(), iconX, iconY, iconScale);
        }
    }

    private static void drawCompactTexts(GuiGraphics graphics, Font font, Lod lod, int padLeft, ScreenNode n) {
        NodeVisual v = n.visual();
        int h = n.height();
        int icon = lod.iconPx();
        boolean slot = compactSlot(icon, h);
        int textX = n.left() + padLeft + (slot ? SLOT_SIZE + 3 : icon + COMPACT_TEXT_GAP);
        float s = lod.textScale();
        int availFont = (int) Math.floor((n.right() - COMPACT_PAD_RIGHT - textX) / s);
        if (availFont <= 0) {
            return;
        }
        CompactFit fit = v.compactFit();
        if (fit.width != availFont) {
            fit.width = availFont;
            fit.title = VanillaGuiStyle.fit(font, v.fullTitle(), availFont);
            fit.qty = VanillaGuiStyle.fit(font, v.compactQty(), availFont);
            fit.qtyW = font.width(fit.qty);
            fit.showMe = !v.meText().isEmpty() && fit.qtyW + 5 + v.meTextW() <= availFont;
        }
        int fx = Math.round(textX / s);
        int qtyY;
        if (lod.twoLine()) {
            int fy = Math.round((n.top() + (h - 17.0f * s) / 2.0f) / s);
            graphics.drawString(font, fit.title, fx, fy, VanillaGuiStyle.TEXT, false);
            qtyY = fy + 9;
        } else {
            qtyY = Math.round((n.top() + (h - 8.0f * s) / 2.0f) / s);
        }
        graphics.drawString(font, fit.qty, fx, qtyY, v.needColor(), false);
        if (fit.showMe) {
            graphics.drawString(font, v.meText(), fx + fit.qtyW + 5, qtyY, VanillaGuiStyle.TEXT_GOOD, false);
        }
    }

    private static void drawTileNodes(GuiGraphics graphics, Lod lod) {
        int t = lod.tilePx();
        boolean icons = lod.tileIcons() && SCREEN_SCRATCH.size() <= TILE_ICON_MAX_NODES;
        graphics.drawManaged(() -> {
            for (int i = 0, size = SCREEN_SCRATCH.size(); i < size; i++) {
                ScreenNode n = SCREEN_SCRATCH.get(i);
                int tx = n.centerX() - t / 2;
                int ty = n.centerY() - t / 2;
                drawScreenRings(graphics, n, tx, ty, tx + t, ty + t);
                // Slot-like tile: 1px frame in the kind colour (gold for ROOT) around a slot face.
                graphics.fill(tx, ty, tx + t, ty + t, n.visual().accentColor());
                if (icons) {
                    graphics.fill(tx + 1, ty + 1, tx + t - 1, ty + t - 1, VanillaGuiStyle.SLOT);
                }
            }
        });
        if (!icons) {
            return;
        }
        float iconScale = (t - 2) / 16.0f;
        for (int i = 0, size = SCREEN_SCRATCH.size(); i < size; i++) {
            ScreenNode n = SCREEN_SCRATCH.get(i);
            ResourceIconRenderer.render(graphics, n.visual().primaryResource(),
                    n.centerX() - t / 2 + 1, n.centerY() - t / 2 + 1, iconScale);
        }
    }

    /** Search (2px), selection or hover (1px) rings around a screen-space rectangle. */
    private static void drawScreenRings(GuiGraphics graphics, ScreenNode n, int left, int top, int right, int bottom) {
        if (n.searched()) {
            VanillaGuiStyle.drawOutline(graphics, left - 2, top - 2, right + 2, bottom + 2,
                    VanillaGuiStyle.NODE_OUTLINE_SEARCH);
            VanillaGuiStyle.drawOutline(graphics, left - 1, top - 1, right + 1, bottom + 1,
                    VanillaGuiStyle.NODE_OUTLINE_SEARCH);
        }
        if (n.selected()) {
            VanillaGuiStyle.drawOutline(graphics, left - 1, top - 1, right + 1, bottom + 1,
                    VanillaGuiStyle.NODE_OUTLINE_SELECTED);
        } else if (n.hovered()) {
            VanillaGuiStyle.drawOutline(graphics, left - 1, top - 1, right + 1, bottom + 1,
                    VanillaGuiStyle.NODE_OUTLINE_HOVER);
        }
    }

    // --- LOD selection (§4.3) -----------------------------------------------------------------

    /**
     * The drawing level and its sizes for {@code zoom}, from the card's on-screen size and the
     * window's GUI scale. Cached until the zoom, GUI scale or layout direction changes.
     */
    public static Lod lodFor(double zoom, @Nullable LayoutDirection direction) {
        double guiScale = guiScale();
        Lod cached = cachedLod;
        if (cached != null && zoom == cachedLodZoom && guiScale == cachedLodGuiScale
                && direction == cachedLodDirection) {
            return cached;
        }
        Lod built = computeLod(zoom, guiScale, direction);
        cachedLod = built;
        cachedLodZoom = zoom;
        cachedLodGuiScale = guiScale;
        cachedLodDirection = direction;
        return built;
    }

    /** Whether {@code zoom} shows the full L0 card (machine slot and {@code +} badge are clickable only then). */
    public static boolean isDetailZoom(double zoom) {
        return zoom >= detailZoom(guiScale());
    }

    private static Lod computeLod(double zoom, double guiScale, @Nullable LayoutDirection direction) {
        float s = (float) textScale(guiScale);
        int tile = tileSize(zoom, direction);
        boolean tileIcons = tile >= TILE_ICON_MIN_PX;
        double cardW = NODE_W * zoom;
        double cardH = NODE_H * zoom;
        int icon = clamp((int) Math.floor(cardH) - 2, COMPACT_ICON_MIN, COMPACT_ICON_MAX);
        if (zoom >= detailZoom(guiScale)) {
            return new Lod(LOD_DETAIL, s, icon, true, tile, tileIcons);
        }
        int cardHpx = (int) Math.floor(cardH);
        boolean slot = compactSlot(icon, cardHpx);
        double availW = cardW - compactPadLeft(zoom) - (slot ? SLOT_SIZE + 3 : icon + COMPACT_TEXT_GAP)
                - COMPACT_PAD_RIGHT;
        boolean iconFits = cardHpx >= COMPACT_ICON_MIN + 2;
        boolean twoLine = iconFits && cardH >= TWO_LINE_FONT_H * s && availW >= NAME_MIN_FONT_W * s;
        boolean oneLine = iconFits && cardH >= ONE_LINE_FONT_H * s && availW >= QTY_MIN_FONT_W * s;
        if (twoLine || oneLine) {
            return new Lod(LOD_COMPACT, s, icon, twoLine, tile, tileIcons);
        }
        return new Lod(LOD_TILE, s, icon, false, tile, tileIcons);
    }

    /** Screen-space text scale: one font pixel = 2 physical pixels, kept within 0.5-1.0 GUI px. */
    private static double textScale(double guiScale) {
        return clamp(TEXT_PHYS_PX / guiScale, TEXT_SCALE_MIN, 1.0d);
    }

    /** L0 starts where the card's world-space text is 1.5 physical px per font px (1 GUI px at scale 1). */
    private static double detailZoom(double guiScale) {
        return clamp(DETAIL_TEXT_PHYS_PX / guiScale, DETAIL_ZOOM_MIN, 1.0d);
    }

    /**
     * Tile edge in GUI px: up to 18, and small enough to leave a 2px gap to the neighbouring node
     * across the narrower layout pitch (sibling pitch for left-to-right, layer pitch for top-to-bottom).
     */
    private static int tileSize(double zoom, @Nullable LayoutDirection direction) {
        double pitch = direction == LayoutDirection.TOP_TO_BOTTOM
                ? NODE_H + SugiyamaLayoutEngine.DEFAULT_LAYER_GAP
                : NODE_H + SugiyamaLayoutEngine.DEFAULT_SIBLING_GAP;
        int size = Math.min(TILE_MAX_PX, (int) Math.floor(pitch * zoom) - TILE_GAP_PX);
        return Math.max(TILE_SQUARE_MIN_PX, size);
    }

    /** L1 left inset: just past the world-space accent stripe (x = 2..5) plus 1px. */
    private static int compactPadLeft(double zoom) {
        return (int) Math.ceil((STRIPE_X + STRIPE_W) * zoom) + 1;
    }

    /** L1 keeps the recessed 18x18 slot only while the icon is full size and the card is tall enough. */
    private static boolean compactSlot(int iconPx, int cardHeightPx) {
        return iconPx == COMPACT_ICON_MAX && cardHeightPx >= SLOT_SIZE + 2;
    }

    private static double guiScale() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.getWindow() == null) {
            return 2.0d;
        }
        double scale = minecraft.getWindow().getGuiScale();
        return scale > 0.0d && Double.isFinite(scale) ? scale : 2.0d;
    }

    /**
     * Fast O(1) spatial-grid lookup for the node drawn at {@code (worldX, worldY)}: the card at L0
     * and L1, only the tile (plus 1px) at L2, so the blank card area around a tile is not a hit.
     */
    @Nullable
    public static NodeLayout findNodeAt(@Nullable ChartLayout layout, double worldX, double worldY, double zoom) {
        if (layout == null || layout.nodes().isEmpty()) {
            return null;
        }
        LayoutCache cache = getLayoutCache(layout);
        long key = cellKey((int) Math.floor(worldX / SPATIAL_CELL_SIZE),
                (int) Math.floor(worldY / SPATIAL_CELL_SIZE));
        List<NodeLayout> bucket = cache.spatialGrid.get(key);
        if (bucket == null) {
            return null;
        }
        Lod lod = lodFor(zoom, layout.direction());
        double tileHalf = (lod.tilePx() / 2.0d + 1.0d) / Math.max(0.01d, zoom);
        for (int i = bucket.size() - 1; i >= 0; i--) {
            NodeLayout nl = bucket.get(i);
            boolean hit = lod.level() == LOD_TILE
                    ? Math.abs(worldX - nl.centerX()) <= tileHalf && Math.abs(worldY - nl.centerY()) <= tileHalf
                    : nl.contains(worldX, worldY);
            if (hit) {
                return nl;
            }
        }
        return null;
    }

    /**
     * Computes the screen-space minimap rectangle, or {@code null} when the minimap should be hidden.
     */
    @Nullable
    public static MinimapRect computeMinimapRect(@Nullable ChartLayout layout,
                                                 @Nullable ChartViewport viewport,
                                                 int canvasX, int canvasY,
                                                 int canvasW, int canvasH,
                                                 int rightInset) {
        if (layout == null || layout.nodes().size() <= 1 || canvasW < 200 || canvasH < 120) {
            return null;
        }
        double contentW = Math.max(1.0d, layout.totalWidth());
        double contentH = Math.max(1.0d, layout.totalHeight());
        if (viewport != null) {
            double visibleLeft = viewport.screenToWorldX(0.0d);
            double visibleTop = viewport.screenToWorldY(0.0d);
            double visibleRight = viewport.screenToWorldX(canvasW);
            double visibleBottom = viewport.screenToWorldY(canvasH);
            if (visibleLeft <= 0.0d && visibleTop <= 0.0d
                    && visibleRight >= contentW && visibleBottom >= contentH) {
                return null;
            }
        }
        int maxW = clamp((int) Math.round(canvasW * 0.2d), 80, 140);
        int maxH = Math.min(90, Math.max(36, canvasH / 4));
        if (canvasW - rightInset < maxW + 16) {
            maxW = Math.max(56, canvasW - rightInset - 16);
        }
        if (maxW < 48 || maxH < 30) {
            return null;
        }
        double fit = Math.min((double) maxW / contentW, (double) maxH / contentH);
        int mapW = clamp((int) Math.round(contentW * fit), 48, maxW);
        int mapH = clamp((int) Math.round(contentH * fit), 30, maxH);
        int mapX = canvasX + canvasW - rightInset - mapW - 6;
        int mapY = canvasY + canvasH - mapH - 6;
        return new MinimapRect(mapX, mapY, mapW, mapH, contentW, contentH);
    }

    public static void renderMinimap(GuiGraphics graphics,
                                     ChartLayout layout,
                                     ChartViewport viewport,
                                     int canvasX, int canvasY, int canvasW, int canvasH) {
        renderMinimap(graphics, null, layout, viewport, canvasX, canvasY, canvasW, canvasH, 0);
    }

    public static void renderMinimap(GuiGraphics graphics,
                                     @Nullable FlowGraph graph,
                                     ChartLayout layout,
                                     ChartViewport viewport,
                                     int canvasX, int canvasY, int canvasW, int canvasH) {
        renderMinimap(graphics, graph, layout, viewport, canvasX, canvasY, canvasW, canvasH, 0);
    }

    /**
     * Draws a Minecraft map-framed parchment minimap using cached normalized node coordinates.
     */
    public static void renderMinimap(GuiGraphics graphics,
                                     @Nullable FlowGraph graph,
                                     ChartLayout layout,
                                     ChartViewport viewport,
                                     int canvasX, int canvasY, int canvasW, int canvasH,
                                     int rightInset) {
        if (graphics == null) {
            return;
        }
        MinimapRect rect = computeMinimapRect(layout, viewport, canvasX, canvasY, canvasW, canvasH, rightInset);
        if (rect == null) {
            return;
        }
        graphics.drawManaged(() -> drawMinimap(graphics, graph, layout, viewport, rect, canvasW, canvasH));
    }

    private static void drawMinimap(GuiGraphics graphics, @Nullable FlowGraph graph, ChartLayout layout,
                                    @Nullable ChartViewport viewport, MinimapRect rect, int canvasW, int canvasH) {
        int mx = rect.x();
        int my = rect.y();
        int mw = rect.width();
        int mh = rect.height();

        // Map border: 1px black + 2px dark brown ink + parchment fill
        graphics.fill(mx - 3, my - 3, mx + mw + 3, my + mh + 3, VanillaGuiStyle.BORDER);
        graphics.fill(mx - 2, my - 2, mx + mw + 2, my + mh + 2, VanillaGuiStyle.MINIMAP_INK);
        graphics.fill(mx, my, mx + mw, my + mh, VanillaGuiStyle.MINIMAP_PAPER);

        LayoutCache layoutCache = getLayoutCache(layout);
        Map<String, NodeVisual> visuals = graph == null ? null : getNodeVisuals(graph, font(), cachedStockDiff);
        int count = layoutCache.minimapIds.length;
        for (int i = 0; i < count; i++) {
            int left = mx + (int) Math.floor(layoutCache.minimapLeft[i] * mw);
            int top = my + (int) Math.floor(layoutCache.minimapTop[i] * mh);
            int right = mx + (int) Math.ceil(layoutCache.minimapRight[i] * mw);
            int bottom = my + (int) Math.ceil(layoutCache.minimapBottom[i] * mh);
            int color = VanillaGuiStyle.NODE_PROD_ACCENT;
            if (visuals != null) {
                NodeVisual v = visuals.get(layoutCache.minimapIds[i]);
                if (v != null) {
                    color = v.accentColor;
                }
            }
            graphics.fill(left, top, Math.max(left + 2, right), Math.max(top + 2, bottom), color);
        }

        if (viewport != null) {
            double worldLeft = viewport.screenToWorldX(0.0d);
            double worldTop = viewport.screenToWorldY(0.0d);
            double worldRight = viewport.screenToWorldX(canvasW);
            double worldBottom = viewport.screenToWorldY(canvasH);
            int vl = mx + (int) Math.round(clamp(worldLeft / rect.contentW(), 0.0d, 1.0d) * mw);
            int vt = my + (int) Math.round(clamp(worldTop / rect.contentH(), 0.0d, 1.0d) * mh);
            int vr = mx + (int) Math.round(clamp(worldRight / rect.contentW(), 0.0d, 1.0d) * mw);
            int vb = my + (int) Math.round(clamp(worldBottom / rect.contentH(), 0.0d, 1.0d) * mh);
            VanillaGuiStyle.drawOutline(graphics, vl, vt, Math.max(vl + 3, vr), Math.max(vt + 3, vb),
                    VanillaGuiStyle.MINIMAP_VIEW);
        }
    }

    /**
     * Hit test for the depth-truncation {@code +} badge at the top-right of a truncated raw node.
     */
    public static boolean isTruncateBadgeHit(NodeLayout layout, FlowNode node,
                                             double worldX, double worldY, double zoom) {
        // The badge is only drawn at L0, so it must not be clickable when zoomed out.
        if (!isDetailZoom(zoom) || layout == null || node == null || !node.truncatedByDepth()) {
            return false;
        }
        double left = layout.right() - 4.0d - TRUNCATE_BADGE_SIZE - 1.0d;
        double top = layout.y() + 3.0d;
        return worldX >= left && worldX <= left + TRUNCATE_BADGE_SIZE + 2.0d
                && worldY >= top && worldY <= top + TRUNCATE_BADGE_SIZE + 2.0d;
    }

    /**
     * Hit test for the recessed 18x18 processing machine slot at the bottom-left of a production node.
     */
    public static boolean isMachineIconHit(NodeLayout layout, FlowNode node,
                                           double worldX, double worldY, double zoom) {
        // Same conditions as NodeVisual.hasMachine, and the slot is only drawn at L0.
        if (!isDetailZoom(zoom) || layout == null || node == null || node.kind() != NodeKind.PRODUCTION
                || node.recipe() == null || node.truncatedByDepth()) {
            return false;
        }
        if (MachineResourceResolver.resolveForNode(node) == null) {
            return false;
        }
        double left = layout.x() + MACHINE_SLOT_X;
        double top = layout.y() + MACHINE_SLOT_Y;
        return worldX >= left && worldX <= left + SLOT_SIZE
                && worldY >= top && worldY <= top + SLOT_SIZE;
    }

    // --- Pass 1: Batched edges --------------------------------------------------------------

    private static void drawEdges(GuiGraphics graphics, LayoutCache layoutCache,
                                  @Nullable String selectedNodeId, @Nullable String hoveredNodeId,
                                  Set<String> highlighted,
                                  double zoom, int lod,
                                  double clipMinX, double clipMinY,
                                  double clipMaxX, double clipMaxY) {
        CachedEdge[] edges = layoutCache.edges;
        if (edges.length == 0) {
            return;
        }
        // Screen-space thickness max(1, round(1.5 * zoom)), clamped to 3px, converted to world units
        double safeZoom = Math.max(0.01d, zoom);
        double screenWidth = clamp((double) Math.round(1.5d * safeZoom), 1.0d, 3.0d);
        double baseHalfWorld = (screenWidth / safeZoom) * 0.5d;
        double selectedHalfWorld = ((screenWidth + 1.0d) / safeZoom) * 0.5d;

        graphics.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Matrix4f matrix = graphics.pose().last().pose();
        Tesselator tesselator = Tesselator.getInstance();
        BufferBuilder buffer = null;
        int quadCount = 0;

        for (CachedEdge edge : edges) {
            if (edge.maxX + EDGE_CULL_MARGIN < clipMinX || edge.maxY + EDGE_CULL_MARGIN < clipMinY
                    || edge.minX - EDGE_CULL_MARGIN > clipMaxX || edge.minY - EDGE_CULL_MARGIN > clipMaxY) {
                continue;
            }
            boolean directSelected = selectedNodeId != null
                    && (selectedNodeId.equals(edge.fromId) || selectedNodeId.equals(edge.toId));
            boolean hoverLinked = hoveredNodeId != null
                    && (hoveredNodeId.equals(edge.fromId) || hoveredNodeId.equals(edge.toId));
            boolean inLineage = !highlighted.isEmpty()
                    && highlighted.contains(edge.fromId) && highlighted.contains(edge.toId);
            // Zoomed out (L1/L2) hundreds of full-strength edges merge into a mesh, so only the
            // hovered node's edges and the selection lineage keep full strength there.
            boolean strong = lod == 0
                    ? highlighted.isEmpty() || inLineage
                    : hoverLinked || inLineage;
            int color;
            if (directSelected) {
                color = VanillaGuiStyle.EDGE_SELECTED;
            } else if (strong) {
                color = edge.baseColor;
            } else {
                color = VanillaGuiStyle.withAlpha(edge.baseColor, lod == 0 ? 0x50 : EDGE_FADED_ALPHA);
            }
            double halfW = directSelected ? selectedHalfWorld : baseHalfWorld;

            if (buffer == null) {
                buffer = tesselator.getBuilder();
                buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            }
            if (edge.dashed && lod != LOD_TILE && edge.dashCount > 0) {
                for (int d = 0; d < edge.dashCount; d++) {
                    double nx = edge.dashNx[d] * halfW;
                    double ny = edge.dashNy[d] * halfW;
                    emitQuad(buffer, matrix,
                            edge.dashX1[d] - nx, edge.dashY1[d] - ny,
                            edge.dashX1[d] + nx, edge.dashY1[d] + ny,
                            edge.dashX2[d] + nx, edge.dashY2[d] + ny,
                            edge.dashX2[d] - nx, edge.dashY2[d] - ny,
                            color);
                    quadCount++;
                }
            } else {
                double[] xs = edge.xs;
                double[] ys = edge.ys;
                double[] unx = edge.unitNx;
                double[] uny = edge.unitNy;
                for (int i = 1; i < xs.length; i++) {
                    double nx0 = unx[i - 1] * halfW;
                    double ny0 = uny[i - 1] * halfW;
                    double nx1 = unx[i] * halfW;
                    double ny1 = uny[i] * halfW;
                    emitQuad(buffer, matrix,
                            xs[i - 1] - nx0, ys[i - 1] - ny0,
                            xs[i - 1] + nx0, ys[i - 1] + ny0,
                            xs[i] + nx1, ys[i] + ny1,
                            xs[i] - nx1, ys[i] - ny1,
                            color);
                    quadCount++;
                }
            }

            if (edge.hasArrow && lod != LOD_TILE) {
                double wingHalf = Math.max(0.75d, halfW * 0.9d);
                double lnx = edge.arrowLeftNx * wingHalf;
                double lny = edge.arrowLeftNy * wingHalf;
                emitQuad(buffer, matrix,
                        edge.tipX - lnx, edge.tipY - lny,
                        edge.tipX + lnx, edge.tipY + lny,
                        edge.arrowLeftX + lnx, edge.arrowLeftY + lny,
                        edge.arrowLeftX - lnx, edge.arrowLeftY - lny,
                        color);
                double rnx = edge.arrowRightNx * wingHalf;
                double rny = edge.arrowRightNy * wingHalf;
                emitQuad(buffer, matrix,
                        edge.tipX - rnx, edge.tipY - rny,
                        edge.tipX + rnx, edge.tipY + rny,
                        edge.arrowRightX + rnx, edge.arrowRightY + rny,
                        edge.arrowRightX - rnx, edge.arrowRightY - rny,
                        color);
                quadCount += 2;
            }

            // L2 draws no card, so carry the line from the card side on to the tile at the centre;
            // the tile drawn on top hides the part inside it (§4.3).
            if (lod == LOD_TILE) {
                int last = edge.xs.length - 1;
                if (emitStub(buffer, matrix, edge.xs[0], edge.ys[0], edge.fromCx, edge.fromCy, halfW, color)) {
                    quadCount++;
                }
                if (emitStub(buffer, matrix, edge.xs[last], edge.ys[last], edge.toCx, edge.toCy, halfW, color)) {
                    quadCount++;
                }
            }

            if (quadCount >= 2048) {
                BufferUploader.drawWithShader(buffer.end());
                buffer = null;
                quadCount = 0;
            }
        }
        if (buffer != null && quadCount > 0) {
            BufferUploader.drawWithShader(buffer.end());
        }
        RenderSystem.enableCull();
    }

    private static boolean emitStub(BufferBuilder buffer, Matrix4f matrix,
                                    double x1, double y1, double x2, double y2, double halfW, int argb) {
        if (!Double.isFinite(x2) || !Double.isFinite(y2)) {
            return false;
        }
        double dx = x2 - x1;
        double dy = y2 - y1;
        double len = Math.hypot(dx, dy);
        if (len < 1.0e-4d) {
            return false;
        }
        double nx = -dy / len * halfW;
        double ny = dx / len * halfW;
        emitQuad(buffer, matrix, x1 - nx, y1 - ny, x1 + nx, y1 + ny, x2 + nx, y2 + ny, x2 - nx, y2 - ny, argb);
        return true;
    }

    private static void emitQuad(BufferBuilder buffer, Matrix4f matrix,
                                 double x1, double y1, double x2, double y2,
                                 double x3, double y3, double x4, double y4, int argb) {
        buffer.vertex(matrix, (float) x1, (float) y1, 0.0f).color(argb).endVertex();
        buffer.vertex(matrix, (float) x2, (float) y2, 0.0f).color(argb).endVertex();
        buffer.vertex(matrix, (float) x3, (float) y3, 0.0f).color(argb).endVertex();
        buffer.vertex(matrix, (float) x4, (float) y4, 0.0f).color(argb).endVertex();
    }

    // --- Pass 2: Node fills, bevels, slots, badges, outlines --------------------------------

    private static void drawNodeBackground(GuiGraphics graphics, VisibleNode vn, int lod) {
        NodeLayout nl = vn.layout;
        NodeVisual v = vn.visual;
        int x = (int) Math.round(nl.x());
        int y = (int) Math.round(nl.y());
        int w = (int) Math.round(nl.width());
        int h = (int) Math.round(nl.height());

        // Selection / hover / search outer rings. L1 draws them in screen space at 1px instead,
        // since one world pixel is well under a screen pixel there.
        if (lod == LOD_DETAIL) {
            if (vn.searched) {
                VanillaGuiStyle.drawOutline(graphics, x - 2, y - 2, x + w + 2, y + h + 2,
                        VanillaGuiStyle.NODE_OUTLINE_SEARCH);
                VanillaGuiStyle.drawOutline(graphics, x - 1, y - 1, x + w + 1, y + h + 1,
                        VanillaGuiStyle.NODE_OUTLINE_SEARCH);
            }
            if (vn.selected) {
                VanillaGuiStyle.drawOutline(graphics, x - 1, y - 1, x + w + 1, y + h + 1,
                        VanillaGuiStyle.NODE_OUTLINE_SELECTED);
            } else if (vn.hovered) {
                VanillaGuiStyle.drawOutline(graphics, x - 1, y - 1, x + w + 1, y + h + 1,
                        VanillaGuiStyle.NODE_OUTLINE_HOVER);
            }
        }

        // Collapsed stack shadow behind card
        if (v.collapsed) {
            graphics.fill(x + 2, y + 2, x + w + 2, y + h + 2, VanillaGuiStyle.PANEL_SH);
        }

        // Outer border (2px gold for root, 1px black for others)
        int borderThickness = v.root ? 2 : 1;
        graphics.fill(x, y, x + w, y + h, v.borderColor);
        int ix = x + borderThickness;
        int iy = y + borderThickness;
        int iw = w - borderThickness * 2;
        int ih = h - borderThickness * 2;
        graphics.fill(ix, iy, ix + iw, iy + ih, v.fillColor);

        // Inner bevel (1px highlight top/left, shadow bottom/right)
        graphics.fill(ix, iy, ix + iw - 1, iy + 1, VanillaGuiStyle.PANEL_HI);
        graphics.fill(ix, iy, ix + 1, iy + ih - 1, VanillaGuiStyle.PANEL_HI);
        graphics.fill(ix + 1, iy + ih - 1, ix + iw, iy + ih, VanillaGuiStyle.PANEL_SH);
        graphics.fill(ix + iw - 1, iy + 1, ix + iw, iy + ih, VanillaGuiStyle.PANEL_SH);

        // Left category accent stripe (x=2..5, y=2..h-2)
        int stripeLeft = x + Math.max(borderThickness, STRIPE_X);
        int stripeTop = y + Math.max(borderThickness, 2);
        int stripeBottom = y + h - Math.max(borderThickness, 2);
        graphics.fill(stripeLeft, stripeTop, stripeLeft + STRIPE_W, stripeBottom, v.accentColor);

        // L1 Compact: the slot, icon and texts are drawn in screen space (renderScreenSpaceNodes)
        if (lod == LOD_COMPACT) {
            return;
        }

        // L0 Detailed
        VanillaGuiStyle.drawInsetSlot(graphics, x + ITEM_SLOT_X, y + ITEM_SLOT_Y);

        // Horizontal divider
        VanillaGuiStyle.drawDivider(graphics, x + 6, y + DIVIDER_Y, w - 12);

        // Machine recessed slot (when production node has a resolvable machine)
        if (v.hasMachine) {
            VanillaGuiStyle.drawInsetSlot(graphics, x + MACHINE_SLOT_X, y + MACHINE_SLOT_Y);
        }

        // Top-right badges (+ depth limit, upgrade badge)
        int badgeRight = x + w - 4;
        if (v.truncated) {
            int bx = badgeRight - (int) TRUNCATE_BADGE_SIZE;
            VanillaGuiStyle.drawBadgeBg(graphics, bx, y + 4, (int) TRUNCATE_BADGE_SIZE, 10,
                    VanillaGuiStyle.BADGE_DEPTH_BG);
            badgeRight = bx - 2;
        }
        if (!v.upgradeBadge.isEmpty()) {
            int bx = badgeRight - v.upgradeBadgeW;
            VanillaGuiStyle.drawBadgeBg(graphics, bx, y + 4, v.upgradeBadgeW, 10,
                    VanillaGuiStyle.BADGE_UG_BG);
        }
    }

    // --- Pass 3: Node world-space texts (L0) ------------------------------------------------

    private static void drawNodeTexts(GuiGraphics graphics, Font font, VisibleNode vn) {
        NodeLayout nl = vn.layout;
        NodeVisual v = vn.visual;
        int x = (int) Math.round(nl.x());
        int y = (int) Math.round(nl.y());
        int w = (int) Math.round(nl.width());

        // Top-right badge texts
        int badgeRight = x + w - 4;
        if (v.truncated) {
            int bx = badgeRight - (int) TRUNCATE_BADGE_SIZE;
            graphics.drawString(font, "+", bx + 2, y + 5, VanillaGuiStyle.BADGE_DEPTH_TEXT, false);
            badgeRight = bx - 2;
        }
        if (!v.upgradeBadge.isEmpty()) {
            int bx = badgeRight - v.upgradeBadgeW;
            graphics.drawString(font, v.upgradeBadge, bx + 2, y + 5,
                    VanillaGuiStyle.BADGE_UG_TEXT, false);
        }

        // Item name & quantity line (§4.2: name y=5, quantity y=16)
        graphics.drawString(font, v.titleFitted, x + 30, y + 5, VanillaGuiStyle.TEXT, false);
        graphics.drawString(font, v.needText, x + 30, y + 16, v.needColor, false);
        if (!v.meText.isEmpty()) {
            int meX = x + 30 + v.needTextW + 5;
            if (meX + v.meTextW <= x + w - 4) {
                graphics.drawString(font, v.meText, meX, y + 16, VanillaGuiStyle.TEXT_GOOD, false);
            }
        }

        // Lower section: machine info (name y=41, detail y=52) or non-production status label (8,44)
        if (v.hasMachine) {
            graphics.drawString(font, v.machineNameFitted, x + 30, y + 41, VanillaGuiStyle.TEXT, false);
            graphics.drawString(font, v.machineDetailFitted, x + 30, y + 52, VanillaGuiStyle.TEXT_SUB, false);
        } else if (!v.noMachineLabel.isEmpty()) {
            if (v.collapsed) {
                // COLLAPSED: centered in the lower section
                graphics.drawString(font, v.noMachineLabel, x + (w - v.noMachineLabelW) / 2, y + 47,
                        VanillaGuiStyle.TEXT, false);
            } else {
                graphics.drawString(font, v.noMachineLabel, x + 8, y + 44, VanillaGuiStyle.TEXT_SUB, false);
            }
        }
    }

    // --- Pass 4: Node icons (L0) ------------------------------------------------------------

    private static void drawNodeIcons(GuiGraphics graphics, VisibleNode vn) {
        NodeLayout nl = vn.layout;
        NodeVisual v = vn.visual;
        int x = (int) Math.round(nl.x());
        int y = (int) Math.round(nl.y());

        ResourceIconRenderer.render(graphics, v.primaryResource, x + ITEM_SLOT_X + 1, y + ITEM_SLOT_Y + 1, 1.0f);
        if (v.hasMachine && v.machineKey != null) {
            ResourceIconRenderer.render(graphics, v.machineKey, x + MACHINE_SLOT_X + 1, y + MACHINE_SLOT_Y + 1, 1.0f);
        }
    }

    // --- Cache builders ---------------------------------------------------------------------

    private static LayoutCache getLayoutCache(ChartLayout layout) {
        if (layout == cachedLayoutRef && cachedLayout != null) {
            return cachedLayout;
        }
        LayoutCache built = buildLayoutCache(layout);
        cachedLayoutRef = layout;
        cachedLayout = built;
        return built;
    }

    private static LayoutCache buildLayoutCache(ChartLayout layout) {
        // Spatial grid for O(1) hit tests
        Map<Long, List<NodeLayout>> grid = new HashMap<>(layout.nodes().size() * 2);
        double contentW = Math.max(1.0d, layout.totalWidth());
        double contentH = Math.max(1.0d, layout.totalHeight());
        int nodeCount = layout.nodes().size();
        String[] mmIds = new String[nodeCount];
        double[] mmL = new double[nodeCount];
        double[] mmT = new double[nodeCount];
        double[] mmR = new double[nodeCount];
        double[] mmB = new double[nodeCount];
        int idx = 0;

        for (NodeLayout nl : layout.nodes().values()) {
            // Registered with a vertical margin so L2 tiles overhanging the card are still found.
            int cx0 = (int) Math.floor(nl.x() / SPATIAL_CELL_SIZE);
            int cy0 = (int) Math.floor((nl.y() - TILE_GRID_MARGIN) / SPATIAL_CELL_SIZE);
            int cx1 = (int) Math.floor(nl.right() / SPATIAL_CELL_SIZE);
            int cy1 = (int) Math.floor((nl.bottom() + TILE_GRID_MARGIN) / SPATIAL_CELL_SIZE);
            for (int cx = cx0; cx <= cx1; cx++) {
                for (int cy = cy0; cy <= cy1; cy++) {
                    grid.computeIfAbsent(cellKey(cx, cy), k -> new ArrayList<>(4)).add(nl);
                }
            }
            mmIds[idx] = nl.nodeId();
            mmL[idx] = nl.x() / contentW;
            mmT[idx] = nl.y() / contentH;
            mmR[idx] = nl.right() / contentW;
            mmB[idx] = nl.bottom() / contentH;
            idx++;
        }

        // Pre-sampled edges + unit normals + arrows + dashes
        List<CachedEdge> edgeList = new ArrayList<>(layout.edges().size());
        for (EdgeLayout el : layout.edges()) {
            FlowEdge edge = el.edge();
            if (edge == null || el.points().size() < 2) {
                continue;
            }
            CachedEdge built = bakeEdge(el, edge,
                    layout.nodes().get(edge.fromNodeId()), layout.nodes().get(edge.toNodeId()));
            if (built != null) {
                edgeList.add(built);
            }
        }
        return new LayoutCache(grid, edgeList.toArray(new CachedEdge[0]), mmIds, mmL, mmT, mmR, mmB);
    }

    /**
     * Samples for one cubic piece: 1 when it is straight, otherwise enough that the polyline stays within about
     * half a world px of the curve (control points' distance from the chord), at most {@link #BEZIER_SEGMENTS}.
     */
    private static int bezierSegments(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
        double cx = p3.x() - p0.x();
        double cy = p3.y() - p0.y();
        double chord = Math.hypot(cx, cy);
        double bend;
        if (chord < 1.0e-6d) {
            bend = Math.max(Math.hypot(p1.x() - p0.x(), p1.y() - p0.y()), Math.hypot(p2.x() - p0.x(), p2.y() - p0.y()));
        } else {
            bend = Math.max(Math.abs(cx * (p1.y() - p0.y()) - cy * (p1.x() - p0.x())),
                    Math.abs(cx * (p2.y() - p0.y()) - cy * (p2.x() - p0.x()))) / chord;
        }
        if (bend < 0.25d) {
            return 1;
        }
        return clamp((int) Math.ceil(Math.sqrt(6.0d * bend)), 2, BEZIER_SEGMENTS);
    }

    @Nullable
    private static CachedEdge bakeEdge(EdgeLayout el, FlowEdge edge,
                                       @Nullable NodeLayout fromNode, @Nullable NodeLayout toNode) {
        // 3k+1 control points are a chain of cubic Bezier pieces (an S-curve per gap between layers, a straight
        // piece per layer a long edge runs through); any other count is a polyline.
        List<Point2D> control = el.points();
        int pieces = control.size() >= 4 && (control.size() - 1) % 3 == 0 ? (control.size() - 1) / 3 : 0;
        int[] pieceSegments = new int[pieces];
        int n = pieces == 0 ? control.size() : 1;
        for (int p = 0; p < pieces; p++) {
            pieceSegments[p] = bezierSegments(control.get(3 * p), control.get(3 * p + 1),
                    control.get(3 * p + 2), control.get(3 * p + 3));
            n += pieceSegments[p];
        }
        double[] xs = new double[n];
        double[] ys = new double[n];
        if (pieces > 0) {
            xs[0] = control.get(0).x();
            ys[0] = control.get(0).y();
            int w = 1;
            for (int p = 0; p < pieces; p++) {
                Point2D p0 = control.get(3 * p);
                Point2D p1 = control.get(3 * p + 1);
                Point2D p2 = control.get(3 * p + 2);
                Point2D p3 = control.get(3 * p + 3);
                int segments = pieceSegments[p];
                for (int i = 1; i <= segments; i++) {
                    double t = i / (double) segments;
                    double u = 1.0d - t;
                    xs[w] = u * u * u * p0.x()
                            + 3.0d * u * u * t * p1.x()
                            + 3.0d * u * t * t * p2.x()
                            + t * t * t * p3.x();
                    ys[w] = u * u * u * p0.y()
                            + 3.0d * u * u * t * p1.y()
                            + 3.0d * u * t * t * p2.y()
                            + t * t * t * p3.y();
                    w++;
                }
            }
        } else {
            for (int i = 0; i < n; i++) {
                xs[i] = control.get(i).x();
                ys[i] = control.get(i).y();
            }
        }

        // Node centres for the L2 stubs; included in the culling bounds so a stub is not dropped
        // while its tile is on screen.
        double fromCx = fromNode == null ? Double.NaN : fromNode.centerX();
        double fromCy = fromNode == null ? Double.NaN : fromNode.centerY();
        double toCx = toNode == null ? Double.NaN : toNode.centerX();
        double toCy = toNode == null ? Double.NaN : toNode.centerY();
        double minX = Double.MAX_VALUE;
        double minY = Double.MAX_VALUE;
        double maxX = -Double.MAX_VALUE;
        double maxY = -Double.MAX_VALUE;
        if (fromNode != null) {
            minX = Math.min(minX, fromCx);
            minY = Math.min(minY, fromCy);
            maxX = Math.max(maxX, fromCx);
            maxY = Math.max(maxY, fromCy);
        }
        if (toNode != null) {
            minX = Math.min(minX, toCx);
            minY = Math.min(minY, toCy);
            maxX = Math.max(maxX, toCx);
            maxY = Math.max(maxY, toCy);
        }
        double[] unx = new double[n];
        double[] uny = new double[n];

        for (int i = 0; i < n; i++) {
            minX = Math.min(minX, xs[i]);
            minY = Math.min(minY, ys[i]);
            maxX = Math.max(maxX, xs[i]);
            maxY = Math.max(maxY, ys[i]);

            double tx = 0.0d;
            double ty = 0.0d;
            if (i > 0) {
                double dx = xs[i] - xs[i - 1];
                double dy = ys[i] - ys[i - 1];
                double len = Math.hypot(dx, dy);
                if (len > 1.0e-5d) {
                    tx += dx / len;
                    ty += dy / len;
                }
            }
            if (i + 1 < n) {
                double dx = xs[i + 1] - xs[i];
                double dy = ys[i + 1] - ys[i];
                double len = Math.hypot(dx, dy);
                if (len > 1.0e-5d) {
                    tx += dx / len;
                    ty += dy / len;
                }
            }
            double tLen = Math.hypot(tx, ty);
            if (tLen < 1.0e-5d) {
                unx[i] = 0.0d;
                uny[i] = 1.0d;
            } else {
                unx[i] = -ty / tLen;
                uny[i] = tx / tLen;
            }
        }

        // Precompute arrowhead wing geometry
        double tipX = xs[n - 1];
        double tipY = ys[n - 1];
        double adx = tipX - xs[n - 2];
        double ady = tipY - ys[n - 2];
        double alen = Math.hypot(adx, ady);
        boolean hasArrow = alen >= 1.0e-4d;
        double arrowLX = 0.0d, arrowLY = 0.0d, arrowLNx = 0.0d, arrowLNy = 0.0d;
        double arrowRX = 0.0d, arrowRY = 0.0d, arrowRNx = 0.0d, arrowRNy = 0.0d;
        if (hasArrow) {
            double angle = Math.atan2(ady, adx);
            double la = angle + Math.PI * 0.82d;
            double ra = angle - Math.PI * 0.82d;
            double ldx = Math.cos(la);
            double ldy = Math.sin(la);
            arrowLX = tipX + ldx * ARROW_LENGTH;
            arrowLY = tipY + ldy * ARROW_LENGTH;
            arrowLNx = -ldy;
            arrowLNy = ldx;

            double rdx = Math.cos(ra);
            double rdy = Math.sin(ra);
            arrowRX = tipX + rdx * ARROW_LENGTH;
            arrowRY = tipY + rdy * ARROW_LENGTH;
            arrowRNx = -rdy;
            arrowRNy = rdx;
        }

        boolean dashed = edge.kind() == EdgeKind.FEEDBACK_CYCLE
                || edge.kind() == EdgeKind.BYPRODUCT_REUSE;
        double[] dashX1 = null, dashY1 = null, dashX2 = null, dashY2 = null, dashNx = null, dashNy = null;
        int dashCount = 0;
        if (dashed) {
            List<double[]> dashes = new ArrayList<>();
            double cycle = DASH_LEN + GAP_LEN;
            double dist = 0.0d;
            for (int i = 1; i < n; i++) {
                double dx = xs[i] - xs[i - 1];
                double dy = ys[i] - ys[i - 1];
                double segLen = Math.hypot(dx, dy);
                if (segLen < 1.0e-4d) {
                    continue;
                }
                double ux = dx / segLen;
                double uy = dy / segLen;
                double pos = 0.0d;
                while (pos < segLen) {
                    double phase = (dist + pos) % cycle;
                    if (phase < DASH_LEN) {
                        double step = Math.min(DASH_LEN - phase, segLen - pos);
                        dashes.add(new double[]{
                                xs[i - 1] + ux * pos, ys[i - 1] + uy * pos,
                                xs[i - 1] + ux * (pos + step), ys[i - 1] + uy * (pos + step),
                                -uy, ux
                        });
                        pos += step;
                    } else {
                        pos += Math.min(cycle - phase, segLen - pos);
                    }
                }
                dist += segLen;
            }
            dashCount = dashes.size();
            dashX1 = new double[dashCount];
            dashY1 = new double[dashCount];
            dashX2 = new double[dashCount];
            dashY2 = new double[dashCount];
            dashNx = new double[dashCount];
            dashNy = new double[dashCount];
            for (int i = 0; i < dashCount; i++) {
                double[] d = dashes.get(i);
                dashX1[i] = d[0];
                dashY1[i] = d[1];
                dashX2[i] = d[2];
                dashY2[i] = d[3];
                dashNx[i] = d[4];
                dashNy[i] = d[5];
            }
        }

        return new CachedEdge(
                edge.fromNodeId(), edge.toNodeId(), VanillaGuiStyle.edgeColor(edge.kind()), dashed,
                minX, minY, maxX, maxY, xs, ys, unx, uny,
                hasArrow, tipX, tipY, arrowLX, arrowLY, arrowLNx, arrowLNy,
                arrowRX, arrowRY, arrowRNx, arrowRNy,
                dashCount, dashX1, dashY1, dashX2, dashY2, dashNx, dashNy,
                fromCx, fromCy, toCx, toCy
        );
    }

    private static Map<String, NodeVisual> getNodeVisuals(FlowGraph graph, @Nullable Font font, boolean stockDiff) {
        Language lang = Language.getInstance();
        if (graph == cachedGraphRef && lang == cachedLanguageRef && stockDiff == cachedStockDiff
                && cachedNodeVisuals != null) {
            return cachedNodeVisuals;
        }
        Map<String, NodeVisual> map = new HashMap<>(graph.nodes().size() * 2);
        for (FlowNode node : graph.nodes().values()) {
            map.put(node.nodeId(), buildNodeVisual(graph, node, font, stockDiff));
        }
        cachedGraphRef = graph;
        cachedLanguageRef = lang;
        cachedStockDiff = stockDiff;
        cachedNodeVisuals = map;
        return map;
    }

    private static NodeVisual buildNodeVisual(FlowGraph graph, FlowNode node, @Nullable Font font,
                                              boolean stockDiff) {
        boolean root = node.isRoot(graph.rootNodeId());
        boolean truncated = node.truncatedByDepth();
        boolean collapsed = node.kind() == NodeKind.COLLAPSED_SUBGRAPH;
        ResourceKey primary = node.primaryResource();
        ResourceKey machineKey = node.recipe() == null ? null : MachineResourceResolver.resolveForNode(node);
        boolean hasMachine = node.kind() == NodeKind.PRODUCTION && node.recipe() != null
                && machineKey != null && !truncated;

        String upgradeBadge = upgradeBadge(node.appliedUpgrades());
        int upgradeBadgeW = upgradeBadge.isEmpty() || font == null ? 0 : font.width(upgradeBadge) + 4;
        int badgesReserved = (truncated ? (int) TRUNCATE_BADGE_SIZE + 4 : 0)
                + (upgradeBadgeW > 0 ? upgradeBadgeW + 4 : 0);
        int titleMaxW = Math.max(24, 176 - 30 - 6 - badgesReserved);
        String titleFitted = font == null ? primary.displayName()
                : VanillaGuiStyle.fit(font, primary.displayName(), titleMaxW);

        boolean stockOk = node.kind() == NodeKind.STOCK_SATISFIED;
        boolean derivative = node.kind() == NodeKind.DERIVATIVE;
        boolean idle = VanillaGuiStyle.isIdle(node, root);
        boolean byproductOk = !stockOk && VanillaGuiStyle.isByproductSatisfied(node);
        String needText;
        String meText = "";
        int needColor = VanillaGuiStyle.TEXT;
        if (stockOk) {
            needText = tr("screen.mekaflow.node.stock_ok");
            needColor = VanillaGuiStyle.TEXT_GOOD;
        } else if (derivative) {
            // Downstream previews carry no demand, so there is no amount to show.
            needText = "";
            needColor = VanillaGuiStyle.TEXT_SUB;
        } else if (idle) {
            needText = tr("screen.mekaflow.node.idle");
            needColor = VanillaGuiStyle.TEXT_SUB;
        } else if (byproductOk) {
            needText = Component.translatable("screen.mekaflow.node.byproduct_ok",
                    formatAmount(primary, node.byproductOffset())).getString();
            needColor = VanillaGuiStyle.TEXT_GOOD;
        } else if (node.kind() == NodeKind.CATALYST) {
            // Not consumed: an amount to keep on hand, unlike "必要" on the node that consumes the same item
            needText = Component.translatable("screen.mekaflow.node.catalyst_need",
                    formatAmount(primary, node.netRequired())).getString();
        } else {
            String req = formatAmount(primary, node.netRequired());
            // With the ME diff on, raw demand left after stock allocation is a shortage (§4.2 TEXT_BAD).
            // Production nodes are crafted, so their remainder is not a shortage.
            boolean shortage = stockDiff && node.kind() == NodeKind.RAW_MATERIAL
                    && node.netRequired().isPositive();
            if (shortage) {
                needText = Component.translatable("screen.mekaflow.node.short", req).getString();
                needColor = VanillaGuiStyle.TEXT_BAD;
            } else {
                needText = Component.translatable("screen.mekaflow.node.need", req).getString();
            }
            if (node.stockAllocated().isPositive()) {
                meText = "ME " + formatAmount(primary, node.stockAllocated());
            }
            if (node.byproductOffset().isPositive()) {
                String byproduct = Component.translatable("screen.mekaflow.node.byproduct_side",
                        formatAmount(primary, node.byproductOffset())).getString();
                meText = meText.isEmpty() ? byproduct : meText + " · " + byproduct;
            }
        }
        int needTextW = font == null ? 0 : font.width(needText);
        int meTextW = font == null || meText.isEmpty() ? 0 : font.width(meText);
        if (font != null && !meText.isEmpty() && 30 + needTextW + 5 + meTextW > 172) {
            int avail = Math.max(24, 172 - 30 - 5 - meTextW);
            needText = VanillaGuiStyle.fit(font, needText, avail);
            needTextW = font.width(needText);
        } else if (font != null && 30 + needTextW > 172) {
            needText = VanillaGuiStyle.fit(font, needText, 142);
            needTextW = font.width(needText);
        }

        String machineNameFitted = "";
        String machineDetailFitted = "";
        String noMachineLabel = "";
        if (hasMachine && node.recipe() != null) {
            MachineTier tier = node.appliedTier();
            String mName = tier != null && !"normal".equalsIgnoreCase(tier.id())
                    ? MachineResourceResolver.tierName(tier) + " " + node.recipe().machineDisplayName()
                    : node.recipe().machineDisplayName();
            machineNameFitted = font == null ? mName : VanillaGuiStyle.fit(font, mName, 140);

            String detail = runDetail(graph, node);
            machineDetailFitted = font == null ? detail : VanillaGuiStyle.fit(font, detail, 140);
        } else {
            String rawLabel = nonMachineLabel(graph, node);
            noMachineLabel = font == null ? rawLabel : VanillaGuiStyle.fit(font, rawLabel, 160);
        }
        int noMachineLabelW = font == null || noMachineLabel.isEmpty() ? 0 : font.width(noMachineLabel);

        String compactQty;
        if (stockOk || byproductOk) {
            compactQty = "OK";
        } else if (derivative) {
            compactQty = tr("screen.mekaflow.node.derivative");
        } else if (idle) {
            compactQty = tr("screen.mekaflow.node.idle_short");
        } else if (node.kind() == NodeKind.CATALYST) {
            compactQty = Component.translatable("screen.mekaflow.node.catalyst_short",
                    formatAmount(primary, node.netRequired())).getString();
        } else {
            compactQty = formatAmount(primary, node.netRequired());
        }
        String searchLower = (primary.displayName() + "\n" + primary.id()).toLowerCase(Locale.ROOT);

        return new NodeVisual(
                primary, machineKey, hasMachine, root, truncated, collapsed,
                VanillaGuiStyle.nodeAccent(node, root),
                VanillaGuiStyle.nodeFill(node, root),
                VanillaGuiStyle.nodeBorder(node, root),
                titleFitted, needText, needTextW, needColor, meText, meTextW,
                machineNameFitted, machineDetailFitted, noMachineLabel, noMachineLabelW,
                upgradeBadge, upgradeBadgeW, compactQty, searchLower,
                primary.displayName(), new CompactFit()
        );
    }

    /**
     * The run line under the machine name.
     * Batch runs one machine, so it shows how many crafts, the FE/t and how long ("\u00D71" read as "1 machine needed").
     * Throughput shows the machines needed, exact when not whole (\u00A75.4). Crafting-table recipes have no machine
     * time, so they show only the craft count (per window in throughput).
     */
    private static String runDetail(FlowGraph graph, FlowNode node) {
        if (!node.craftCount().isPositive()) {
            // Covered by stock or byproducts, or not needed: no machine runs ("\u00D70 \u00B7 0t" read as an error).
            return tr("screen.mekaflow.node.no_run");
        }
        CalculationMode mode = graph.config().calculationMode();
        boolean instant = node.recipe() != null && node.recipe().processSpec().isInstantCrafting();
        String crafts = QuantityFormatter.formatCount(node.craftCount());
        String fe = node.activeFePerTick().isPositive()
                ? QuantityFormatter.formatEnergyPerTick(node.activeFePerTick()) : "";
        List<String> parts = new ArrayList<>(3);
        if (!mode.isThroughput()) {
            parts.add(Component.translatable("screen.mekaflow.node.crafts", crafts).getString());
            if (!fe.isEmpty()) {
                parts.add(fe);
            }
            if (!instant && node.nodeDurationTicks().isPositive()) {
                parts.add(QuantityFormatter.formatDurationTicks(node.nodeDurationTicks()));
            }
        } else if (instant) {
            parts.add(Component.translatable(mode == CalculationMode.THROUGHPUT_PER_MINUTE
                    ? "screen.mekaflow.node.crafts_per_min" : "screen.mekaflow.node.crafts_per_sec", crafts).getString());
        } else {
            BigRational exact = node.machinesExact();
            String count = "\u00D7" + node.machinesCeiling();
            if (!BigRational.of(exact.ceil()).equals(exact)) {
                count += " (" + QuantityFormatter.formatCount(exact) + ")";
            }
            parts.add(count);
            if (!fe.isEmpty()) {
                parts.add(fe);
            }
        }
        return String.join(" \u00B7 ", parts);
    }

    private static String nonMachineLabel(FlowGraph graph, FlowNode node) {
        return switch (node.kind()) {
            case PRODUCTION -> node.recipe() == null
                    ? tr("screen.mekaflow.node.processing")
                    : node.recipe().machineDisplayName() + " \u00B7 " + runDetail(graph, node);
            case RAW_MATERIAL -> node.stoppedByUser()
                    ? tr("screen.mekaflow.node.pinned_raw")
                    : (node.truncatedByDepth()
                    ? tr("screen.mekaflow.node.depth_limit")
                    : tr("screen.mekaflow.node.raw_input"));
            case STOCK_SATISFIED -> tr("screen.mekaflow.node.stock_satisfied");
            case CATALYST -> tr("screen.mekaflow.node.catalyst");
            case DERIVATIVE -> tr("screen.mekaflow.node.derivative");
            case COLLAPSED_SUBGRAPH -> "\u25B8 " + tr("screen.mekaflow.node.collapsed");
        };
    }

    private static Set<String> getHighlightedNodes(FlowGraph graph, @Nullable String selectedNodeId) {
        if (graph == cachedHighlightGraphRef && Objects.equals(selectedNodeId, cachedHighlightNodeId)) {
            return cachedHighlightedNodes;
        }
        Set<String> result = computeHighlightedNodes(graph, selectedNodeId);
        cachedHighlightGraphRef = graph;
        cachedHighlightNodeId = selectedNodeId;
        cachedHighlightedNodes = result;
        return result;
    }

    private static Set<String> computeHighlightedNodes(FlowGraph graph, @Nullable String selectedNodeId) {
        if (selectedNodeId == null || !graph.nodes().containsKey(selectedNodeId)) {
            return Set.of();
        }
        Map<String, List<String>> downstream = new HashMap<>();
        Map<String, List<String>> upstream = new HashMap<>();
        for (FlowEdge edge : graph.edges()) {
            downstream.computeIfAbsent(edge.fromNodeId(), k -> new ArrayList<>()).add(edge.toNodeId());
            upstream.computeIfAbsent(edge.toNodeId(), k -> new ArrayList<>()).add(edge.fromNodeId());
        }
        Set<String> related = new HashSet<>();
        related.add(selectedNodeId);
        collectRelated(downstream, selectedNodeId, related);
        collectRelated(upstream, selectedNodeId, related);
        return related;
    }

    private static void collectRelated(Map<String, List<String>> adjacency, String start, Set<String> related) {
        Set<String> visited = new HashSet<>();
        Deque<String> walk = new ArrayDeque<>();
        walk.add(start);
        visited.add(start);
        while (!walk.isEmpty()) {
            String current = walk.poll();
            for (String next : adjacency.getOrDefault(current, List.of())) {
                if (visited.add(next)) {
                    related.add(next);
                    walk.add(next);
                }
            }
        }
    }

    private static String upgradeBadge(Map<String, Integer> upgrades) {
        int speed = upgrades.getOrDefault(UpgradeType.MEKANISM_SPEED.id(), 0);
        int energy = upgrades.getOrDefault(UpgradeType.MEKANISM_ENERGY.id(), 0);
        if (speed <= 0 && energy <= 0) {
            return "";
        }
        StringBuilder badge = new StringBuilder(8);
        if (speed > 0) {
            badge.append('S').append(Math.min(speed, 99));
        }
        if (energy > 0) {
            if (!badge.isEmpty()) {
                badge.append(' ');
            }
            badge.append('E').append(Math.min(energy, 99));
        }
        return badge.toString();
    }

    private static String tr(String key) {
        return Component.translatable(key).getString();
    }

    private static String formatAmount(ResourceKey resource, BigRational amount) {
        return resource.kind().isFluidLike()
                ? QuantityFormatter.formatFluidMb(amount)
                : QuantityFormatter.formatCount(amount);
    }

    @Nullable
    private static Font font() {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft == null ? null : minecraft.font;
    }

    private static long cellKey(int cx, int cy) {
        return (((long) cx) << 32) ^ (cy & 0xFFFFFFFFL);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    // --- Inner cache records ----------------------------------------------------------------

    public record MinimapRect(int x, int y, int width, int height, double contentW, double contentH) {
        public boolean contains(double mouseX, double mouseY) {
            return mouseX >= x - 3 && mouseX < x + width + 3
                    && mouseY >= y - 3 && mouseY < y + height + 3;
        }

        public double toWorldX(double mouseX) {
            double norm = Math.max(0.0d, Math.min(1.0d, (mouseX - x) / Math.max(1, width)));
            return norm * contentW;
        }

        public double toWorldY(double mouseY) {
            double norm = Math.max(0.0d, Math.min(1.0d, (mouseY - y) / Math.max(1, height)));
            return norm * contentH;
        }
    }

    private record VisibleNode(NodeLayout layout, NodeVisual visual,
                               boolean selected, boolean hovered, boolean searched) {
    }

    private static final class LayoutCache {
        final Map<Long, List<NodeLayout>> spatialGrid;
        final CachedEdge[] edges;
        final String[] minimapIds;
        final double[] minimapLeft;
        final double[] minimapTop;
        final double[] minimapRight;
        final double[] minimapBottom;

        LayoutCache(Map<Long, List<NodeLayout>> spatialGrid, CachedEdge[] edges,
                    String[] minimapIds, double[] minimapLeft, double[] minimapTop,
                    double[] minimapRight, double[] minimapBottom) {
            this.spatialGrid = spatialGrid;
            this.edges = edges;
            this.minimapIds = minimapIds;
            this.minimapLeft = minimapLeft;
            this.minimapTop = minimapTop;
            this.minimapRight = minimapRight;
            this.minimapBottom = minimapBottom;
        }
    }

    private static final class CachedEdge {
        final String fromId;
        final String toId;
        final int baseColor;
        final boolean dashed;
        final double minX, minY, maxX, maxY;
        final double[] xs, ys, unitNx, unitNy;
        final boolean hasArrow;
        final double tipX, tipY;
        final double arrowLeftX, arrowLeftY, arrowLeftNx, arrowLeftNy;
        final double arrowRightX, arrowRightY, arrowRightNx, arrowRightNy;
        final int dashCount;
        final double[] dashX1, dashY1, dashX2, dashY2, dashNx, dashNy;
        /** Node centres the L2 stubs run to; NaN when the node is missing from the layout. */
        final double fromCx, fromCy, toCx, toCy;

        CachedEdge(String fromId, String toId, int baseColor, boolean dashed,
                   double minX, double minY, double maxX, double maxY,
                   double[] xs, double[] ys, double[] unitNx, double[] unitNy,
                   boolean hasArrow, double tipX, double tipY,
                   double arrowLeftX, double arrowLeftY, double arrowLeftNx, double arrowLeftNy,
                   double arrowRightX, double arrowRightY, double arrowRightNx, double arrowRightNy,
                   int dashCount, double[] dashX1, double[] dashY1, double[] dashX2, double[] dashY2,
                   double[] dashNx, double[] dashNy,
                   double fromCx, double fromCy, double toCx, double toCy) {
            this.fromCx = fromCx;
            this.fromCy = fromCy;
            this.toCx = toCx;
            this.toCy = toCy;
            this.fromId = fromId;
            this.toId = toId;
            this.baseColor = baseColor;
            this.dashed = dashed;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
            this.xs = xs;
            this.ys = ys;
            this.unitNx = unitNx;
            this.unitNy = unitNy;
            this.hasArrow = hasArrow;
            this.tipX = tipX;
            this.tipY = tipY;
            this.arrowLeftX = arrowLeftX;
            this.arrowLeftY = arrowLeftY;
            this.arrowLeftNx = arrowLeftNx;
            this.arrowLeftNy = arrowLeftNy;
            this.arrowRightX = arrowRightX;
            this.arrowRightY = arrowRightY;
            this.arrowRightNx = arrowRightNx;
            this.arrowRightNy = arrowRightNy;
            this.dashCount = dashCount;
            this.dashX1 = dashX1;
            this.dashY1 = dashY1;
            this.dashX2 = dashX2;
            this.dashY2 = dashY2;
            this.dashNx = dashNx;
            this.dashNy = dashNy;
        }
    }

    private record NodeVisual(
            ResourceKey primaryResource,
            @Nullable ResourceKey machineKey,
            boolean hasMachine,
            boolean root,
            boolean truncated,
            boolean collapsed,
            int accentColor,
            int fillColor,
            int borderColor,
            String titleFitted,
            String needText,
            int needTextW,
            int needColor,
            String meText,
            int meTextW,
            String machineNameFitted,
            String machineDetailFitted,
            String noMachineLabel,
            int noMachineLabelW,
            String upgradeBadge,
            int upgradeBadgeW,
            String compactQty,
            String searchLower,
            String fullTitle,
            CompactFit compactFit
    ) {
    }

    /**
     * The L1 texts fitted to the card's current text column (font units); refitted only when that
     * width changes, so no string work runs per frame while the zoom is still.
     */
    private static final class CompactFit {
        int width = -1;
        String title = "";
        String qty = "";
        int qtyW;
        boolean showMe;
    }

    /**
     * Drawing level for the current zoom (§4.3).
     *
     * @param level     {@link #LOD_DETAIL}, {@link #LOD_COMPACT} or {@link #LOD_TILE}
     * @param textScale GUI px per font px for screen-space text
     * @param iconPx    L1 icon edge in GUI px (8-16)
     * @param twoLine   L1 shows the name line above the quantity
     * @param tilePx    L2 tile edge in GUI px
     * @param tileIcons L2 tiles are large enough to carry an icon
     */
    public record Lod(int level, float textScale, int iconPx, boolean twoLine, int tilePx, boolean tileIcons) {
    }

    /** A visible node in screen coordinates for the L1/L2 screen-space pass. */
    private record ScreenNode(NodeVisual visual, int left, int top, int right, int bottom,
                              int centerX, int centerY,
                              boolean selected, boolean hovered, boolean searched) {
        int height() {
            return bottom - top;
        }
    }
}
