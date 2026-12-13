package com.vibetoon.desktop

import java.awt.Color as AwtColor
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import javax.imageio.ImageIO

/** Configuration for creating a new project from the Start Screen or File menu. */
/** Режим документа: покадровая анимация (с таймлайном) или чистое рисование. */
internal enum class ProjectMode { ANIMATION, DRAWING }

internal data class NewProjectConfig(
    val name: String = "Без названия",
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 24,
    val transparentBackground: Boolean = false,
    val backgroundArgb: Int = 0xFFFFFFFF.toInt(),
    val initialDrawingLayers: Int = 1,
    val mode: ProjectMode = ProjectMode.ANIMATION,
) {
    val isDrawingOnly: Boolean get() = mode == ProjectMode.DRAWING

    fun validated(): NewProjectConfig = copy(
        name = name.trim().ifEmpty { "Без названия" }.take(80),
        width = width.coerceIn(16, 4096),
        height = height.coerceIn(16, 4096),
        fps = fps.coerceIn(1, 60),
        initialDrawingLayers = initialDrawingLayers.coerceIn(1, 8),
    )

    companion object {
        data class Preset(val title: String, val width: Int, val height: Int, val fps: Int)
        val PRESETS = listOf(
            Preset("Full HD 1080p (1920×1080 · 24 fps)", 1920, 1080, 24),
            Preset("HD 720p (1280×720 · 24 fps)", 1280, 720, 24),
            Preset("Квадрат / Стикер (2048×2048 · 12 fps)", 2048, 2048, 12),
            Preset("Холст 4:3 (1024×768 · 12 fps)", 1024, 768, 12),
            Preset("Вертикальный Shorts (1080×1920 · 24 fps)", 1080, 1920, 24),
        )
    }
}

/** Recent project entry persisted locally in the user's home config directory (`~/.vibetoon/recent-projects.tsv`). */
internal data class RecentProjectEntry(
    val path: String,
    val title: String,
    val dimensionsLabel: String,
    val lastOpenedEpochMs: Long,
    val thumbnailPngBase64: String? = null,
)

internal object RecentProjectsStore {
    private const val MAX_RECENT = 12

    private fun defaultStoreFile(): Path {
        val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: "."
        return Path.of(home, ".vibetoon", "recent-projects.tsv")
    }

    fun load(file: Path = defaultStoreFile()): List<RecentProjectEntry> {
        return try {
            if (!Files.isRegularFile(file)) return emptyList()
            val lines = Files.readAllLines(file, StandardCharsets.UTF_8)
            val result = ArrayList<RecentProjectEntry>()
            for (line in lines) {
                if (line.isBlank() || line.startsWith("#")) continue
                val parts = line.split('\t')
                if (parts.size < 4) continue
                val path = parts[0].trim()
                val title = parts[1].trim()
                val dims = parts[2].trim()
                val ts = parts[3].trim().toLongOrNull() ?: 0L
                val thumb = parts.getOrNull(4)?.trim()?.takeIf { it.isNotEmpty() }
                if (path.isNotEmpty() && title.isNotEmpty()) {
                    result.add(RecentProjectEntry(path, title, dims, ts, thumb))
                }
                if (result.size >= MAX_RECENT) break
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun record(
        path: String,
        title: String,
        width: Int,
        height: Int,
        previewImage: BufferedImage? = null,
        file: Path = defaultStoreFile(),
    ): List<RecentProjectEntry> {
        val cleanPath = path.trim()
        if (cleanPath.isEmpty()) return load(file)
        val existing = load(file).filterNot { it.path.equals(cleanPath, ignoreCase = System.getProperty("os.name").startsWith("Windows")) }
        val thumbB64 = previewImage?.let(::encodeThumbnailBase64)
            ?: load(file).firstOrNull { it.path == cleanPath }?.thumbnailPngBase64
        val entry = RecentProjectEntry(
            path = cleanPath,
            title = title.trim().ifEmpty { runCatching { Path.of(cleanPath).fileName.toString() }.getOrDefault(cleanPath) },
            dimensionsLabel = "${width}×${height}",
            lastOpenedEpochMs = System.currentTimeMillis(),
            thumbnailPngBase64 = thumbB64,
        )
        val updated = (listOf(entry) + existing).take(MAX_RECENT)
        save(updated, file)
        return updated
    }

    fun clear(file: Path = defaultStoreFile()): List<RecentProjectEntry> {
        return try {
            Files.deleteIfExists(file)
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun save(entries: List<RecentProjectEntry>, file: Path) {
        try {
            val dir = file.parent ?: return
            Files.createDirectories(dir)
            val tmp = dir.resolve("${file.fileName}.tmp")
            val sanitize = { s: String -> s.replace('\t', ' ').replace('\r', ' ').replace('\n', ' ') }
            val lines = entries.take(MAX_RECENT).map { e ->
                listOf(
                    sanitize(e.path),
                    sanitize(e.title),
                    sanitize(e.dimensionsLabel),
                    e.lastOpenedEpochMs.toString(),
                    e.thumbnailPngBase64 ?: "",
                ).joinToString("\t")
            }
            Files.write(tmp, lines, StandardCharsets.UTF_8)
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            // Non-fatal UI convenience history
        }
    }

    fun encodeThumbnailBase64(src: BufferedImage, maxSide: Int = 180): String? {
        return try {
            if (src.width <= 0 || src.height <= 0) return null
            val scale = minOf(1.0, maxSide.toDouble() / maxOf(src.width, src.height))
            val tw = (src.width * scale).toInt().coerceAtLeast(1)
            val th = (src.height * scale).toInt().coerceAtLeast(1)
            val thumb = BufferedImage(tw, th, BufferedImage.TYPE_INT_ARGB)
            val g: Graphics2D = thumb.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                // Subtle checkerboard background so transparent PSD/animation artwork reads clearly
                val cell = 8
                for (y in 0 until th step cell) {
                    for (x in 0 until tw step cell) {
                        g.color = if (((x / cell) + (y / cell)) % 2 == 0) AwtColor(238, 238, 238) else AwtColor(204, 204, 204)
                        g.fillRect(x, y, minOf(cell, tw - x), minOf(cell, th - y))
                    }
                }
                g.drawImage(src, 0, 0, tw, th, null)
            } finally {
                g.dispose()
            }
            val out = ByteArrayOutputStream()
            ImageIO.write(thumb, "png", out)
            val bytes = out.toByteArray()
            if (bytes.size > 256 * 1024) null else Base64.getEncoder().encodeToString(bytes)
        } catch (_: Exception) {
            null
        }
    }

    fun decodeThumbnailBase64(b64: String?): BufferedImage? {
        if (b64.isNullOrBlank()) return null
        return try {
            val bytes = Base64.getDecoder().decode(b64)
            ImageIO.read(ByteArrayInputStream(bytes))
        } catch (_: Exception) {
            null
        }
    }
}
