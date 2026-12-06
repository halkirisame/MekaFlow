package com.mekaflow.forge.client.ui;

import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.layout.EdgeLayout;
import com.mekaflow.core.layout.NodeLayout;
import com.mekaflow.core.layout.Point2D;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.client.ForgeHooksClient;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Renders a chart into an off-screen tiled framebuffer and writes it as a PNG.
 *
 * <p>Every tile is drawn with the same {@link ChartCanvasRenderer#renderWorld} used by the
 * interactive screen, so icons, edges, and text match the on-screen chart. The FBO is a single
 * {@code 1024 x 1024} texture target that is reused for all tiles; only the valid part of edge
 * tiles is copied into the final {@link NativeImage}. Pixel rows are flipped while copying because
 * OpenGL textures are stored bottom-up.</p>
 *
 * <p>All OpenGL calls must happen on the client render thread. Projection, model-view, FBO, and
 * native image state are restored in {@code finally} blocks even when rendering or writing fails.</p>
 */
public final class TiledPngExporter {

    public static final int MAX_DIMENSION = 8192;
    public static final int TILE_SIZE = 1024;
    public static final double PADDING = 24.0d;
    public static final double DEFAULT_SCALE = 1.0d;

    private static final float GUI_NEAR_PLANE = 1000.0f;
    private static final int BACKGROUND = ChartCanvasRenderer.COLOR_BACKGROUND;
    private static final double CONTENT_MARGIN = 12.0d;

    /**
     * Renders {@code graph} at {@code outputPath}, shrinking {@code scale} when the resulting image
     * would exceed {@link #MAX_DIMENSION} on either axis.
     *
     * @return {@code outputPath} after a successful write
     * @throws IOException              when the PNG cannot be written
     * @throws IllegalStateException    when called off the client render thread
     */
    public Path export(FlowGraph graph, ChartLayout layout, double scale, Path outputPath)
            throws IOException {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(outputPath, "outputPath");
        if (!RenderSystem.isOnRenderThread()) {
            throw new IllegalStateException("PNG export must run on the client render thread");
        }

        Bounds bounds = Bounds.of(layout);
        double worldWidth = bounds.width() + PADDING * 2.0d;
        double worldHeight = bounds.height() + PADDING * 2.0d;
        double effectiveScale = fitScale(scale, worldWidth, worldHeight);
        int outWidth = outputSize(worldWidth * effectiveScale);
        int outHeight = outputSize(worldHeight * effectiveScale);

        Path directory = outputPath.toAbsolutePath().getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }

        Minecraft minecraft = Minecraft.getInstance();
        TextureTarget target = new TextureTarget(TILE_SIZE, TILE_SIZE, true, Minecraft.ON_OSX);
        try {
            PoseStack modelView = RenderSystem.getModelViewStack();
            Matrix4f previousProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
            VertexSorting previousSorting = RenderSystem.getVertexSorting();
            modelView.pushPose();
            try {
                NativeImage fullImage = new NativeImage(
                        NativeImage.Format.RGBA, outWidth, outHeight, false);
                try {
                    beginGuiProjection(modelView);
                    renderTiles(minecraft, target, fullImage, graph, layout, bounds,
                            effectiveScale, outWidth, outHeight);
                    fullImage.writeToFile(outputPath);
                } finally {
                    fullImage.close();
                }
            } finally {
                modelView.popPose();
                RenderSystem.applyModelViewMatrix();
                RenderSystem.setProjectionMatrix(previousProjection, previousSorting);
            }
        } finally {
            try {
                target.destroyBuffers();
            } finally {
                minecraft.getMainRenderTarget().bindWrite(true);
                resetRenderState();
            }
        }
        return outputPath;
    }

    /**
     * Clamps a requested export scale so that {@code worldSize * scale} fits the dimension limit.
     */
    public static double fitScale(double requestedScale, double worldWidth, double worldHeight) {
        double scale = Double.isFinite(requestedScale) && requestedScale > 0.0d
                ? requestedScale
                : DEFAULT_SCALE;
        double widthLimit = MAX_DIMENSION / Math.max(1.0d, worldWidth);
        double heightLimit = MAX_DIMENSION / Math.max(1.0d, worldHeight);
        return Math.max(1.0e-6d, Math.min(scale, Math.min(widthLimit, heightLimit)));
    }

    private static void renderTiles(Minecraft minecraft, TextureTarget target,
                                    NativeImage fullImage, FlowGraph graph, ChartLayout layout,
                                    Bounds bounds, double scale, int outWidth, int outHeight) {
        int tilesX = (outWidth + TILE_SIZE - 1) / TILE_SIZE;
        int tilesY = (outHeight + TILE_SIZE - 1) / TILE_SIZE;
        try (NativeImage tileImage = new NativeImage(NativeImage.Format.RGBA, TILE_SIZE, TILE_SIZE, false)) {
            for (int tileY = 0; tileY < tilesY; tileY++) {
                for (int tileX = 0; tileX < tilesX; tileX++) {
                    int originX = tileX * TILE_SIZE;
                    int originY = tileY * TILE_SIZE;
                    int copyWidth = Math.min(TILE_SIZE, outWidth - originX);
                    int copyHeight = Math.min(TILE_SIZE, outHeight - originY);
                    renderTile(minecraft, target, tileImage, fullImage, graph, layout, bounds,
                            scale, originX, originY, copyWidth, copyHeight);
                }
            }
        }
    }

    private static void renderTile(Minecraft minecraft, TextureTarget target, NativeImage tileImage,
                                   NativeImage fullImage, FlowGraph graph, ChartLayout layout,
                                   Bounds bounds, double scale, int originX, int originY,
                                   int copyWidth, int copyHeight) {
        target.bindWrite(true);
        prepareRenderState();

        GuiGraphics graphics = new GuiGraphics(minecraft,
                minecraft.renderBuffers().bufferSource());
        graphics.pose().translate(
                (float) ((PADDING - bounds.minX()) * scale - originX),
                (float) ((PADDING - bounds.minY()) * scale - originY),
                0.0f);
        graphics.pose().scale((float) scale, (float) scale, 1.0f);

        double pixelToWorld = 1.0d / scale;
        double clipMinX = bounds.minX() - PADDING + originX * pixelToWorld;
        double clipMinY = bounds.minY() - PADDING + originY * pixelToWorld;
        double clipMaxX = bounds.minX() - PADDING + (originX + copyWidth) * pixelToWorld;
        double clipMaxY = bounds.minY() - PADDING + (originY + copyHeight) * pixelToWorld;
        ChartCanvasRenderer.renderWorld(graphics, graph, layout, null, null, 1.0d,
                clipMinX, clipMinY, clipMaxX, clipMaxY);
        graphics.flush();

        try {
            target.bindRead();
            tileImage.downloadTexture(0, true);
            copyTilePixels(tileImage, fullImage, originX, originY, copyWidth, copyHeight);
        } finally {
            target.unbindRead();
        }
    }

    private static void copyTilePixels(NativeImage tileImage, NativeImage fullImage,
                                       int destX, int destY, int width, int height) {
        for (int y = 0; y < height; y++) {
            int sourceY = TILE_SIZE - 1 - y;
            for (int x = 0; x < width; x++) {
                fullImage.setPixelRGBA(destX + x, destY + y, tileImage.getPixelRGBA(x, sourceY));
            }
        }
    }

    private static void beginGuiProjection(PoseStack modelView) {
        float farPlane = ForgeHooksClient.getGuiFarPlane();
        Matrix4f projection = new Matrix4f()
                .setOrtho(0.0f, TILE_SIZE, TILE_SIZE, 0.0f, GUI_NEAR_PLANE, farPlane);
        RenderSystem.setProjectionMatrix(projection, VertexSorting.ORTHOGRAPHIC_Z);
        modelView.setIdentity();
        modelView.translate(0.0d, 0.0d, GUI_NEAR_PLANE - farPlane);
        RenderSystem.applyModelViewMatrix();
    }

    private static void prepareRenderState() {
        RenderSystem.clearColor(red(BACKGROUND), green(BACKGROUND), blue(BACKGROUND), 1.0f);
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.disableScissor();
        RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        Lighting.setupFor3DItems();
    }

    private static void resetRenderState() {
        RenderSystem.clearColor(1.0f, 1.0f, 1.0f, 1.0f);
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        RenderSystem.colorMask(true, true, true, true);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.enableCull();
        RenderSystem.disableScissor();
        Lighting.setupFor3DItems();
    }

    private static int outputSize(double pixels) {
        long size = (long) Math.ceil(pixels);
        return (int) Math.max(1L, Math.min(MAX_DIMENSION, size));
    }

    private static float red(int argb) {
        return ((argb >> 16) & 0xFF) / 255.0f;
    }

    private static float green(int argb) {
        return ((argb >> 8) & 0xFF) / 255.0f;
    }

    private static float blue(int argb) {
        return (argb & 0xFF) / 255.0f;
    }

    private record Bounds(double minX, double minY, double maxX, double maxY) {

        private static Bounds of(ChartLayout layout) {
            double minX = Double.MAX_VALUE;
            double minY = Double.MAX_VALUE;
            double maxX = -Double.MAX_VALUE;
            double maxY = -Double.MAX_VALUE;
            boolean hasContent = false;
            for (NodeLayout node : layout.nodes().values()) {
                minX = Math.min(minX, node.x());
                minY = Math.min(minY, node.y());
                maxX = Math.max(maxX, node.right());
                maxY = Math.max(maxY, node.bottom());
                hasContent = true;
            }
            for (EdgeLayout edge : layout.edges()) {
                for (Point2D point : edge.points()) {
                    minX = Math.min(minX, point.x());
                    minY = Math.min(minY, point.y());
                    maxX = Math.max(maxX, point.x());
                    maxY = Math.max(maxY, point.y());
                    hasContent = true;
                }
            }
            if (!hasContent) {
                return new Bounds(0.0d, 0.0d,
                        Math.max(1.0d, layout.totalWidth()),
                        Math.max(1.0d, layout.totalHeight()));
            }
            return new Bounds(minX - CONTENT_MARGIN, minY - CONTENT_MARGIN,
                    maxX + CONTENT_MARGIN, maxY + CONTENT_MARGIN);
        }

        private double width() {
            return Math.max(1.0d, maxX - minX);
        }

        private double height() {
            return Math.max(1.0d, maxY - minY);
        }
    }
}
