package com.mekaflow.neoforge.client.ui;

import com.mekaflow.core.export.ChartJsonCodec;
import com.mekaflow.core.export.SvgChartExporter;
import com.mekaflow.core.graph.FlowGraph;
import com.mekaflow.core.layout.ChartLayout;
import com.mekaflow.core.model.ResourceKey;
import com.mekaflow.neoforge.MekaFlowNeoForge;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

/**
 * File, clipboard, and chat plumbing for MekaFlow chart exports.
 *
 * <p>Pure {@code :core} codecs do the actual serialization; this controller only chooses the
 * output path, writes UTF-8 bytes, and reports the result through an in-screen toast plus a
 * clickable chat link. PNG export is delegated to {@link TiledPngExporter}, which must run on the
 * client render thread, so off-thread requests are re-scheduled onto it.</p>
 */
public final class ChartExportController {

    public static final String EXPORT_DIRECTORY = "mekaflow/exports";
    /** §5.2: lifetime 3 s, the last 300 ms fade out linearly, at most 3 stacked toasts. */
    public static final long TOAST_DURATION_MS = 3_000L;
    public static final long TOAST_FADE_MS = 300L;
    public static final int MAX_TOASTS = 3;

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT);
    private static final int MAX_BASENAME_LENGTH = 48;

    private final TiledPngExporter pngExporter = new TiledPngExporter();
    private final ArrayDeque<Toast> toasts = new ArrayDeque<>(MAX_TOASTS + 1);

    public Path exportDirectory() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve(EXPORT_DIRECTORY);
    }

    /**
     * Live toasts, oldest first. Expired entries are dropped here.
     */
    public List<Toast> activeToasts(long nowMs) {
        while (!toasts.isEmpty() && nowMs - toasts.peekFirst().createdAtMs() > TOAST_DURATION_MS) {
            toasts.pollFirst();
        }
        return toasts.isEmpty() ? List.of() : List.copyOf(toasts);
    }

    public void status(String message) {
        status(message, ToastKind.INFO);
    }

    public void status(String message, ToastKind kind) {
        if (message == null || message.isEmpty()) {
            return;
        }
        toasts.addLast(new Toast(message, kind, System.currentTimeMillis()));
        while (toasts.size() > MAX_TOASTS) {
            toasts.pollFirst();
        }
    }

    /**
     * Toast category; selects the left stripe colour (§1.1 {@code TOAST_*}).
     */
    public enum ToastKind {
        INFO(VanillaGuiStyle.TOAST_INFO),
        OK(VanillaGuiStyle.TOAST_OK),
        WARN(VanillaGuiStyle.TOAST_WARN),
        ERR(VanillaGuiStyle.TOAST_ERR);

        private final int stripeColor;

        ToastKind(int stripeColor) {
            this.stripeColor = stripeColor;
        }

        public int stripeColor() {
            return stripeColor;
        }
    }

    public record Toast(String message, ToastKind kind, long createdAtMs) {
        /**
         * Opacity in {@code [0, 1]}: 1 until the last {@link #TOAST_FADE_MS}, then linear to 0.
         */
        public float alpha(long nowMs) {
            long remaining = createdAtMs + TOAST_DURATION_MS - nowMs;
            return remaining >= TOAST_FADE_MS ? 1.0f : Math.max(0.0f, remaining / (float) TOAST_FADE_MS);
        }
    }

    /**
     * Writes the versioned chart JSON as UTF-8. With {@code copyToClipboard} the text is also
     * placed on the clipboard, matching the Shift+click toolbar shortcut.
     */
    public boolean exportJson(@Nullable FlowGraph graph, @Nullable ChartLayout layout,
                              boolean copyToClipboard) {
        if (graph == null) {
            status(tr("screen.mekaflow.export.nothing"), ToastKind.WARN);
            return false;
        }
        try {
            String json = ChartJsonCodec.exportToJson(graph, layout);
            if (copyToClipboard) {
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft.keyboardHandler != null) {
                    minecraft.keyboardHandler.setClipboard(json);
                }
            }
            Path path = write(Edition.JSON, graph, json);
            if (path == null) {
                return false;
            }
            notifySaved(path, copyToClipboard);
            return true;
        } catch (RuntimeException | IOException exception) {
            fail(tr("screen.mekaflow.export.failed_json"), exception);
            return false;
        }
    }

    /**
     * Reads the clipboard, imports it through {@link ChartJsonCodec}, and applies it to the
     * persistent session state. Missing recipes are reported but never abort the import.
     */
    public boolean importJsonFromClipboard(@Nullable ChartSessionState session) {
        if (session == null) {
            return false;
        }
        Minecraft minecraft = Minecraft.getInstance();
        String json = minecraft.keyboardHandler == null
                ? null : minecraft.keyboardHandler.getClipboard();
        if (json != null && !json.isEmpty() && json.charAt(0) == '\uFEFF') {
            json = json.substring(1);
        }
        if (json == null || json.isBlank()) {
            status(tr("screen.mekaflow.export.clipboard_empty"), ToastKind.WARN);
            return false;
        }
        try {
            ChartJsonCodec.ImportedChart imported =
                    ChartJsonCodec.importFromJson(json, MekaFlowNeoForge.liveIndex());
            session.applyImported(imported.config(), imported.layoutDirection());
            status(Component.translatable("screen.mekaflow.export.imported",
                    imported.snapshotNodeCount()).getString(), ToastKind.OK);
            sendChat(Component.literal("[MekaFlow] ")
                    .append(Component.literal(imported.config().rootResource().displayName())
                            .withStyle(ChatFormatting.AQUA))
                    .append(Component.literal(" - "))
                    .append(Component.translatable("screen.mekaflow.export.imported",
                            imported.snapshotNodeCount())));
            if (imported.requiresSnapshotFallback()) {
                List<String> missing = imported.missingRecipeIds();
                String preview = String.join(", ", missing.size() > 3
                        ? missing.subList(0, 3) : missing);
                if (missing.size() > 3) {
                    preview += ", +" + (missing.size() - 3);
                }
                status(Component.translatable("screen.mekaflow.export.imported_missing",
                        missing.size()).getString(), ToastKind.WARN);
                sendChat(Component.literal("[MekaFlow] ")
                        .append(Component.translatable("screen.mekaflow.export.imported_missing",
                                missing.size()))
                        .append(Component.literal(": " + preview).withStyle(ChatFormatting.GOLD)));
            }
            return true;
        } catch (RuntimeException exception) {
            fail(tr("screen.mekaflow.export.failed_import"), exception);
            return false;
        }
    }

    /**
     * Writes the standalone SVG exporter output as UTF-8.
     */
    public boolean exportSvg(@Nullable FlowGraph graph, @Nullable ChartLayout layout) {
        if (graph == null || layout == null) {
            status(tr("screen.mekaflow.export.nothing"), ToastKind.WARN);
            return false;
        }
        try {
            String svg = SvgChartExporter.exportToSvg(graph, layout);
            Path path = write(Edition.SVG, graph, svg);
            if (path == null) {
                return false;
            }
            notifySaved(path);
            return true;
        } catch (RuntimeException | IOException exception) {
            fail(tr("screen.mekaflow.export.failed_svg"), exception);
            return false;
        }
    }

    /**
     * Renders the chart through {@link TiledPngExporter} and reports the saved file in chat with an
     * {@code OPEN_FILE} link. Calls made off the render thread are re-scheduled onto it.
     */
    public boolean exportPng(@Nullable FlowGraph graph, @Nullable ChartLayout layout, double scale) {
        if (graph == null || layout == null) {
            status(tr("screen.mekaflow.export.nothing"), ToastKind.WARN);
            return false;
        }
        if (!RenderSystem.isOnRenderThread()) {
            status(tr("screen.mekaflow.export.preparing_png"));
            RenderSystem.recordRenderCall(() -> exportPng(graph, layout, scale));
            return true;
        }
        try {
            Path path = pngExporter.export(graph, layout, scale, pngOutputPath(graph));
            notifySaved(path);
            return true;
        } catch (Exception exception) {
            fail(tr("screen.mekaflow.export.failed_png"), exception);
            return false;
        }
    }

    /**
     * Reserves the next PNG path for {@link TiledPngExporter}.
     */
    public Path pngOutputPath(FlowGraph graph) throws IOException {
        Path directory = exportDirectory();
        Files.createDirectories(directory);
        return nextPath(Edition.PNG, graph);
    }

    @Nullable
    private Path write(Edition edition, FlowGraph graph, String content) throws IOException {
        if (content == null) {
            return null;
        }
        Path directory = exportDirectory();
        Files.createDirectories(directory);
        Path path = nextPath(edition, graph);
        Files.writeString(path, content, StandardCharsets.UTF_8);
        return path;
    }

    private Path nextPath(Edition edition, FlowGraph graph) {
        Path directory = exportDirectory();
        String basename = sanitize(graph.config().rootResource())
                + "_" + FILE_TIMESTAMP.format(LocalDateTime.now());
        Path path = directory.resolve(basename + edition.extension);
        int suffix = 2;
        while (Files.exists(path)) {
            path = directory.resolve(basename + "_" + suffix + edition.extension);
            suffix++;
        }
        return path;
    }

    private void notifySaved(Path path) {
        notifySaved(path, false);
    }

    private void notifySaved(Path path, boolean copiedToClipboard) {
        String fileName = path.getFileName().toString();
        status(Component.translatable(copiedToClipboard
                ? "screen.mekaflow.export.saved_copied"
                : "screen.mekaflow.export.saved", fileName).getString(), ToastKind.OK);
        Component link = Component.literal(fileName)
                .withStyle(ChatFormatting.AQUA)
                .withStyle(ChatFormatting.UNDERLINE)
                .withStyle(style -> style
                        .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_FILE,
                                path.toAbsolutePath().toString()))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.literal(fileName))));
        MutableComponent message = Component.literal("[MekaFlow] ")
                .append(Component.translatable("screen.mekaflow.export.saved", ""))
                .append(link);
        sendChat(message);
    }

    private static String tr(String key) {
        return Component.translatable(key).getString();
    }

    private void fail(String message, Throwable cause) {
        String detail = cause.getMessage() == null ? cause.getClass().getSimpleName()
                : cause.getMessage();
        LOGGER.warn("{}: {}", message, detail);
        status(message + ": " + detail, ToastKind.ERR);
        sendChat(Component.literal("[MekaFlow] " + message + ": " + detail)
                .withStyle(ChatFormatting.RED));
    }

    private void sendChat(Component message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            minecraft.player.displayClientMessage(message, false);
        }
    }

    private static String sanitize(ResourceKey key) {
        String id = key.id();
        StringBuilder builder = new StringBuilder(id.length());
        for (int i = 0; i < id.length() && builder.length() < MAX_BASENAME_LENGTH; i++) {
            char c = id.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            builder.append(allowed ? c : '_');
        }
        String sanitized = builder.toString();
        return sanitized.isBlank() ? "chart" : sanitized;
    }

    private enum Edition {
        JSON(".json"),
        SVG(".svg"),
        PNG(".png");

        private final String extension;

        Edition(String extension) {
            this.extension = extension;
        }
    }
}
