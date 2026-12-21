package com.vibetoon.desktop

internal data class FlatPreviewRequest(val path: String, val smoke: Boolean)

/** Validate before opening PSD or creating a window; no implicit switch to isolated mode. */
internal fun flatPreviewRequest(args: Array<String>): FlatPreviewRequest? {
    val modes = args.count { it == "--preview-flat-psd" || it == "--flat-preview-smoke" }
    if (modes == 0) return null
    require(modes == 1) { "Choose exactly one flat preview mode" }
    require(args.all { it == "--preview-flat-psd" || it == "--flat-preview-smoke" || it.startsWith("--psd=") }) {
        "Unknown or incompatible flat preview argument"
    }
    require(args.none { it.startsWith("--layer=") || it == "--triangle" || it == "--triangle-smoke" ||
        it == "--renderer-smoke" || it == "--psd-smoke" || it.startsWith("--export-isolated=") ||
        it.startsWith("--export-flat-psd=") }) { "Flat preview cannot be combined with other preview or export modes" }
    val paths = args.filter { it.startsWith("--psd=") }
    require(paths.size == 1 && paths.single().substringAfter('=').isNotBlank()) { "Flat preview requires one --psd=<path>" }
    return FlatPreviewRequest(paths.single().substringAfter('='), args.contains("--flat-preview-smoke"))
}
