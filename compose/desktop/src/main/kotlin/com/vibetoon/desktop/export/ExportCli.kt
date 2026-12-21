package com.vibetoon.desktop.export

import com.vibetoon.desktop.NativeSmoke
import com.vibetoon.desktop.diagnosticText
import com.vibetoon.desktop.relatedErrorLines
import java.nio.file.Path
import java.awt.image.BufferedImage
import java.io.PrintStream

/** Preserve the primary diagnostic and surface suppressed document cleanup errors. */
internal fun exportErrorLines(error: Throwable): List<String> =
    listOf("Export failed: ${diagnosticText(error.message, error.javaClass.simpleName)}") +
        relatedErrorLines(error, "Export accompanying error")

/** Internal seams for testing CLI control flow without loading JNI or writing output files. */
internal class ExportCliDependencies(
    val loadNative: () -> Unit = { NativeSmoke.load() },
    val readFrame: (Path, Int) -> BufferedImage = { path, index -> isolatedPsdFrame(path, index) },
    val export: (List<BufferedImage>, Int, ExportFormat, Path) -> ExportResult = FrameExporter::export,
    val readFlatFrame: (Path) -> BufferedImage = { path -> flatPsdFrame(path) },
)

/** S6 experimental headless interface: explicitly exports one original isolated PSD pixel layer. */
internal fun exportCli(
    args: Array<String>,
    dependencies: ExportCliDependencies = ExportCliDependencies(),
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Int {
    return try {
        // Unknown arguments are not silently ignored: a typo in an export option
        // must not produce a plausible but unintended file. Validate before JNI.
        val allowed = listOf("--export-isolated=", "--export-flat-psd=", "--psd=", "--out=", "--layer=")
        require(args.all { arg -> allowed.any(arg::startsWith) }) { "Unknown or malformed export argument" }
        fun value(key: String): String = args.singleOrNull { it.startsWith("--$key=") }?.substringAfter('=')?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Expected exactly one --$key=<value>")
        require(args.none { it in setOf("--preview-flat-psd", "--flat-preview-smoke", "--triangle", "--triangle-smoke", "--renderer-smoke", "--psd-smoke") }) { "Export and preview are separate modes" }
        val flat = args.any { it.startsWith("--export-flat-psd=") }
        require(!(flat && args.any { it.startsWith("--export-isolated=") })) { "Choose one export mode" }
        val format = ExportFormat.valueOf(value(if (flat) "export-flat-psd" else "export-isolated").uppercase())
        val source = Path.of(value("psd"))
        val output = Path.of(value("out"))
        require(!flat || args.none { it.startsWith("--layer=") }) { "Flat PSD mode cannot be combined with --layer" }
        val layer = if (flat) "" else value("layer")
        val index = if (flat || layer == "first") -1 else layer.toInt().also { require(it >= 0) { "Layer index must be non-negative" } }
        require(source.toAbsolutePath().normalize() != output.toAbsolutePath().normalize()) { "Output must differ from input" }
        dependencies.loadNative()
        val frame = if (flat) dependencies.readFlatFrame(source) else dependencies.readFrame(source, index)
        when (val result = dependencies.export(listOf(frame), 10, format, output)) {
            is ExportResult.Success -> {
                if (flat) out.println("Experimental flat PSD export: ${result.path}; SDK may omit effects; no preview edits")
                else out.println("Isolated original PSD layer $layer: ${result.path} (${result.frameCount} frame); no PSD composition or preview edits")
                0
            }
            is ExportResult.Failure -> {
                err.println(diagnosticText(result.message))
                result.details.forEach { err.println(diagnosticText(it)) }
                2
            }
        }
    } catch (e: Exception) { exportErrorLines(e).forEach(err::println); 2 }
    catch (e: LinkageError) {
        err.println("Export native library unavailable: ${diagnosticText(e.message)}. On Windows, run the packaged Check-Runtime.ps1; missing Direct3D 11 (d3d11/dxgi/d3dcompiler), JAWT or other dependencies can also cause this error.")
        relatedErrorLines(e, "Export accompanying error").forEach(err::println)
        2
    }
}
