package com.vibetoon.desktop;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

/** Synthetic layer-space input only. Real drawFrame readback, never captureFrame. */
public final class PenHostSmoke {
    static void check(boolean b, String message) { if (!b) throw new AssertionError(message); }
    static void event(NativeSmoke b, long h, int phase, int id, int type, float x, float y, float pressure) {
        b.penEvent(h, phase, id, 0, type, x, y, pressure, 10, -10, 9);
    }
    static void rejected(Runnable r) {
        try { r.run(); throw new AssertionError("Expected rejection"); } catch (IllegalStateException expected) { }
    }
    /**
     * Отложенный снимок области штриха: пиксели приезжают с GPU на следующем такте, и в самом
     * штрихе блокирующего Map больше нет. Тест опрашивает снимок так же, как это делает
     * рабочий поток приложения (poll -> take), и только потом забирает патч.
     */
    static byte[] takePatch(NativeSmoke b, long h) {
        for (int attempt = 0; attempt < 2000 && b.strokePatchPending(h); ++attempt) {
            b.pollStrokePatch(h);
            // Опрос не ждёт GPU, поэтому без паузы цикл «прокручивается» за микросекунды:
            // на WARP копирование области за это время ещё не завершится.
            if ((attempt & 7) == 7) {
                try { Thread.sleep(1); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            } else {
                Thread.yield();
            }
        }
        return b.takeStrokePatch(h);
    }
    // Synthetic JNI pen sample: compare real layer alpha in the render target, not a screen pixel.
    static long brushAlpha(NativeSmoke b, long h, float pressure) {
        ByteBuffer clear = ByteBuffer.allocateDirect(64 * 64 * 4);
        b.showLayer(h, 3, 64, 64, clear, 256);
        b.penEvent(h, 0, 41, 0, 0, 32, 32, pressure, 0, 0, 9);
        b.penEvent(h, 2, 41, 0, 0, 32, 32, pressure, 0, 0, 9);
        byte[] patch = takePatch(b, h);
        if (patch == null) return 0;
        ByteBuffer hdr = ByteBuffer.wrap(patch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        hdr.getInt(); hdr.getInt(); int w = hdr.getInt(), height = hdr.getInt();
        int n = w * height * 4;
        check(n > 0 && patch.length == 16 + 2 * n, "invalid pressure patch");
        long sum = 0;
        for (int i = 16 + n + 3; i < patch.length; i += 4) sum += patch[i] & 255;
        return sum;
    }
    static long markerAlpha(NativeSmoke b, long h, int pointerKind, float tiltX, float tiltY) {
        b.showLayer(h, 7, 64, 64, ByteBuffer.allocateDirect(64 * 64 * 4), 256);
        b.penEvent(h, 0, 44, pointerKind, 2, 32, 32, .4f, tiltX, tiltY, 9);
        b.penEvent(h, 2, 44, pointerKind, 2, 32, 32, .4f, tiltX, tiltY, 9);
        byte[] patch = takePatch(b, h);
        check(patch != null, "missing marker tilt patch");
        ByteBuffer hdr = ByteBuffer.wrap(patch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        hdr.getInt(); hdr.getInt(); int w = hdr.getInt(), height = hdr.getInt();
        int n = w * height * 4;
        check(n > 0 && patch.length == 16 + 2 * n, "invalid marker tilt patch");
        long sum = 0;
        for (int i = 16 + n + 3; i < patch.length; i += 4) sum += patch[i] & 255;
        return sum;
    }
    static long eraserAlpha(NativeSmoke b, long h, float pressure) {
        ByteBuffer opaque = ByteBuffer.allocateDirect(64 * 64 * 4);
        for (int i = 0; i < opaque.capacity(); ++i) opaque.put(i, (byte) 255);
        b.showLayer(h, 3, 64, 64, opaque, 256);
        b.penEvent(h, 0, 43, 0, 1, 32, 32, pressure, 0, 0, 9);
        b.penEvent(h, 2, 43, 0, 1, 32, 32, pressure, 0, 0, 9);
        byte[] patch = takePatch(b, h);
        check(patch != null, "missing eraser pressure patch");
        ByteBuffer hdr = ByteBuffer.wrap(patch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        hdr.getInt(); hdr.getInt(); int w = hdr.getInt(), height = hdr.getInt();
        int n = w * height * 4;
        check(n > 0 && patch.length == 16 + 2 * n, "invalid eraser pressure patch");
        long sum = 0;
        for (int i = 16 + n + 3; i < patch.length; i += 4) sum += patch[i] & 255;
        return sum;
    }
    public static void main(String[] args) throws Exception {
        System.load(new File(args[0], "vibetoon_native.dll").getAbsolutePath());
        NativeSmoke b = new NativeSmoke(); long h = b.createHost(128, 128);
        try {
            ByteBuffer clear = ByteBuffer.allocateDirect(64 * 64 * 4);
            b.showLayer(h, 3, 64, 64, clear, 64 * 4);
            int[] blank = b.renderHost(h);
            rejected(() -> event(b, h, 1, 7, 0, 32, 32, 1));
            rejected(() -> b.penEvent(h, 0, 7, 0, 0, Float.NaN, 32, 1, 0, 0, 9));
            event(b, h, 0, 7, 0, 32, 32, 1);
            check(b.copyShaderVerified(h), "kCopyFrag did not compile/link and complete shader backup check");
            rejected(() -> event(b, h, 1, 8, 0, 32, 32, 1));
            rejected(() -> b.showLayer(h, 3, 64, 64, clear, 256));
            check(b.replaceLayerChecked(h, 3, 64, 64, clear) == -3, "checked replacement did not reject active stroke");
            AtomicReference<Throwable> wrongThread = new AtomicReference<>();
            Thread t = new Thread(() -> { try { event(b, h, 1, 7, 0, 32, 32, 1); } catch (Throwable e) { wrongThread.set(e); } });
            t.start(); t.join(); check(wrongThread.get() instanceof IllegalStateException, "wrong thread accepted");
            event(b, h, 1, 7, 0, 35, 32, .8f);
            event(b, h, 2, 7, 0, 35, 32, .8f);
            int[] painted = b.renderHost(h);
            check(!Arrays.equals(blank, painted), "brush did not change drawFrame pixels");
            long generation = b.textureGeneration(h);
            byte[] patch = takePatch(b, h);
            check(patch != null && patch.length > 16, "missing stroke patch");
            java.nio.ByteBuffer hdr = java.nio.ByteBuffer.wrap(patch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int x = hdr.getInt(), y = hdr.getInt(), w = hdr.getInt(), height = hdr.getInt();
            int n = w * height * 4;
            check(n > 0 && patch.length == 16 + 2 * n, "invalid patch");
            byte[] before = Arrays.copyOfRange(patch, 16, 16 + n);
            byte[] after = Arrays.copyOfRange(patch, 16 + n, patch.length);
            b.restoreStrokePatch(h, generation, x, y, w, height, before);
            check(Arrays.equals(blank, b.renderHost(h)), "undo did not restore drawFrame pixels");
            b.restoreStrokePatch(h, generation, x, y, w, height, after);
            check(Arrays.equals(painted, b.renderHost(h)), "redo did not restore drawFrame pixels");
            rejected(() -> b.restoreStrokePatch(h, generation + 1, x, y, w, height, before));
            rejected(() -> b.restoreStrokePatch(h, generation, Integer.MAX_VALUE, y, w, height, before));
            rejected(() -> b.restoreStrokePatch(h, generation, x, y, w, height, new byte[1]));
            check(Arrays.equals(painted, b.renderHost(h)), "invalid restore changed drawFrame pixels");
            event(b, h, 0, 8, 1, 32, 32, 1);
            event(b, h, 2, 8, 1, 32, 32, 1);
            int[] erased = b.renderHost(h);
            check(!Arrays.equals(painted, erased), "eraser did not change drawFrame pixels");
            event(b, h, 0, 9, 0, 15, 15, 1);
            check(!Arrays.equals(erased, b.renderHost(h)), "cancel test stroke missing");
            event(b, h, 3, 9, 0, 15, 15, 1);
            check(Arrays.equals(erased, b.renderHost(h)), "cancel failed to restore frame");
            rejected(() -> event(b, h, 2, 9, 0, 15, 15, 1));
            check(b.replaceLayerChecked(h, 3, 64, 64, clear) == 0, "checked replacement after stroke failed");
            check(Arrays.equals(blank, b.renderHost(h)), "replacement was not displayed");
            rejected(() -> b.restoreStrokePatch(h, generation, x, y, w, height, after));
            check(Arrays.equals(blank, b.renderHost(h)), "stale generation changed replacement");
            long afterReplacement = b.textureGeneration(h);
            b.showLayer(h, 3, 64, 64, clear, 256);
            check(b.textureGeneration(h) != afterReplacement, "showLayer reused generation");
            rejected(() -> b.restoreStrokePatch(h, afterReplacement, x, y, w, height, after));
            check(Arrays.equals(blank, b.renderHost(h)), "stale generation changed reloaded layer");
            System.out.println("Stroke patch undo/redo drawFrame and stale-generation rejection OK");
            // Патч больше бюджета истории (2049x1024 * 8 байт пикселей): шага Undo нет,
            // но пиксели штриха ОБЯЗАНЫ остаться. Раньше здесь был откат, и длинная линия
            // по большой области исчезала с холста целиком.
            int wide = 2049, tall = 1024;
            ByteBuffer large = ByteBuffer.allocateDirect(wide * tall * 4);
            b.showLayer(h, 4, wide, tall, large, wide * 4);
            int[] largeBlank = b.renderHost(h);
            long skippedBefore = b.historySkipped(h);
            b.penEvent(h, 0, 31, 0, 0, 1024, 512, 1, 0, 0, 2048);
            check(!Arrays.equals(largeBlank, b.renderHost(h)), "oversize test stroke missing before end");
            b.penEvent(h, 2, 31, 0, 0, 1024, 512, 1, 0, 0, 2048);
            check(takePatch(b, h) == null, "oversize stroke returned an undo patch");
            int[] largeDrawn = b.renderHost(h);
            check(!Arrays.equals(largeBlank, largeDrawn), "oversize stroke was erased from drawFrame");
            check(b.historySkipped(h) > skippedBefore, "oversize stroke did not report a skipped undo step");
            // Длинный штрих через весь слой: bbox = весь слой, патч снова больше бюджета.
            // Проверяем, что линия доехала от начала до конца и нигде не потерялась.
            ByteBuffer longClear = ByteBuffer.allocateDirect(wide * tall * 4);
            b.showLayer(h, 4, wide, tall, longClear, wide * 4);
            int[] longBlank = b.renderHost(h);
            long skippedLong = b.historySkipped(h);
            b.penEvent(h, 0, 32, 0, 0, 60, 60, 1, 0, 0, 12);
            for (int step = 1; step <= 8; ++step) {
                float px = 60f + 1920f * step / 8f;
                float py = 60f + 900f * step / 8f;
                b.penEvent(h, 1, 32, 0, 0, px, py, 1, 0, 0, 12);
            }
            b.penEvent(h, 2, 32, 0, 0, 1980, 960, 1, 0, 0, 12);
            check(takePatch(b, h) == null, "long stroke returned an undo patch above budget");
            check(!Arrays.equals(longBlank, b.renderHost(h)), "long stroke was erased from drawFrame");
            // Пиксели слоя читаем в его собственных координатах: кадр 128x128 масштабирует
            // слой 2049x1024, и по кадру «начало/конец» линии не проверить.
            byte[] longPixels = b.readLayerPixels(h, 4);
            check(longPixels != null && longPixels.length == wide * tall * 4,
                "long stroke layer readback has wrong size");
            int startAlpha = longPixels[(60 * wide + 60) * 4 + 3] & 255;
            int endAlpha = longPixels[(960 * wide + 1980) * 4 + 3] & 255;
            int middleAlpha = longPixels[(510 * wide + 1020) * 4 + 3] & 255;
            check(startAlpha > 0, "long stroke lost its start: alpha=" + startAlpha);
            check(endAlpha > 0, "long stroke lost its end: alpha=" + endAlpha);
            check(middleAlpha > 0, "long stroke has a hole in the middle: alpha=" + middleAlpha);
            check(b.historySkipped(h) > skippedLong, "long stroke did not report a skipped undo step");
            // Следующий короткий штрих по тому же слою снова обязан дать патч Undo.
            b.showLayer(h, 4, wide, tall, longClear, wide * 4);
            b.penEvent(h, 0, 34, 0, 0, 100, 100, 1, 0, 0, 16);
            b.penEvent(h, 2, 34, 0, 0, 100, 100, 1, 0, 0, 16);
            check(takePatch(b, h) != null, "stroke after a long stroke lost its undo patch");
            System.out.println("Long stroke kept on canvas (start/middle/end), undo step skipped, next stroke OK");
            // A fixed chisel marker uses the existing square/roundness shader preset.
            ByteBuffer markerClear = ByteBuffer.allocateDirect(64 * 64 * 4);
            b.showLayer(h, 5, 64, 64, markerClear, 256);
            int[] markerBlank = b.renderHost(h);
            b.penEvent(h, 0, 33, 0, 2, 32, 32, 1, 0, 0, 9);
            b.penEvent(h, 2, 33, 0, 2, 32, 32, 1, 0, 0, 9);
            int[] markerDrawn = b.renderHost(h);
            check(!Arrays.equals(markerBlank, markerDrawn), "marker did not change drawFrame");
            byte[] markerPatch = takePatch(b, h);
            check(markerPatch != null && markerPatch.length > 16, "marker patch missing");
            ByteBuffer mh = ByteBuffer.wrap(markerPatch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int mx = mh.getInt(), my = mh.getInt(), mw = mh.getInt(), mt = mh.getInt(), mn = mw * mt * 4;
            check(mn > 0 && markerPatch.length == 16 + 2 * mn && mx <= 32 && my <= 32 &&
                  mx + mw > 38 && my + mt > 38, "invalid marker patch rectangle");
            int horizontalAlpha = markerPatch[16 + mn + ((32 - my) * mw + 38 - mx) * 4 + 3] & 255;
            int verticalAlpha = markerPatch[16 + mn + ((38 - my) * mw + 32 - mx) * 4 + 3] & 255;
            check(horizontalAlpha > 0 && verticalAlpha == 0, "marker is not a chisel: " + horizontalAlpha + "/" + verticalAlpha);
            long markerGen = b.textureGeneration(h);
            b.restoreStrokePatch(h, markerGen, mx, my, mw, mt, Arrays.copyOfRange(markerPatch, 16, 16 + mn));
            check(Arrays.equals(markerBlank, b.renderHost(h)), "marker undo failed");
            b.restoreStrokePatch(h, markerGen, mx, my, mw, mt, Arrays.copyOfRange(markerPatch, 16 + mn, markerPatch.length));
            check(Arrays.equals(markerDrawn, b.renderHost(h)), "marker redo failed");
            // Инструмент 3 (смоук) теперь валиден, поэтому проверяем выход за диапазон: 4.
            rejected(() -> b.penEvent(h, 0, 34, 0, 4, 32, 32, 1, 0, 0, 9));
            System.out.println("Synthetic marker chisel shape and generation-checked drawFrame undo/redo OK");
            long upright = markerAlpha(b, h, 0, 0, 0), tilted = markerAlpha(b, h, 0, 90, 0);
            long mouseTilt = markerAlpha(b, h, 1, 90, 0);
            check(upright > 0 && tilted > upright && mouseTilt == upright,
                  "marker tilt opacity mismatch " + upright + "/" + tilted + "/" + mouseTilt);
            rejected(() -> b.penEvent(h, 0, 44, 0, 2, 32, 32, .4f, Float.NaN, 0, 9));
            System.out.println("Synthetic marker pen tilt alpha and mouse isolation OK: " + upright + "/" + tilted);
            // Sparse input must connect DOWN to the terminal UP rather than drop its position.
            ByteBuffer lineClear = ByteBuffer.allocateDirect(64 * 64 * 4);
            b.showLayer(h, 6, 64, 64, lineClear, 256);
            int[] lineBlank = b.renderHost(h);
            b.penEvent(h, 0, 35, 0, 0, 10, 32, 1, 0, 0, 5);
            rejected(() -> b.penEvent(h, 1, 35, 0, 2, 20, 32, 1, 0, 0, 5));
            b.penEvent(h, 2, 35, 0, 0, 54, 32, 1, 0, 0, 5);
            int[] lineDrawn = b.renderHost(h);
            byte[] linePatch = takePatch(b, h);
            check(linePatch != null && linePatch.length > 16, "sparse stroke patch missing");
            ByteBuffer lh = ByteBuffer.wrap(linePatch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int lx = lh.getInt(), ly = lh.getInt(), lw = lh.getInt(), lt = lh.getInt(), ln = lw * lt * 4;
            check(ln > 0 && linePatch.length == 16 + 2 * ln && lx <= 32 && ly <= 32 && lx + lw > 32 && ly + lt > 32,
                  "invalid sparse stroke patch");
            check((linePatch[16 + ln + ((32 - ly) * lw + 32 - lx) * 4 + 3] & 255) > 0,
                  "sparse UP segment left a gap");
            long lineGen = b.textureGeneration(h);
            b.restoreStrokePatch(h, lineGen, lx, ly, lw, lt, Arrays.copyOfRange(linePatch, 16, 16 + ln));
            check(Arrays.equals(lineBlank, b.renderHost(h)), "sparse stroke undo failed");
            b.restoreStrokePatch(h, lineGen, lx, ly, lw, lt, Arrays.copyOfRange(linePatch, 16 + ln, linePatch.length));
            check(Arrays.equals(lineDrawn, b.renderHost(h)), "sparse stroke redo failed");
            System.out.println("Synthetic sparse DOWN-to-UP segment and drawFrame undo/redo OK");
            long zero = brushAlpha(b, h, 0f), light = brushAlpha(b, h, .25f), firm = brushAlpha(b, h, 1f);
            check(zero == 0 && light > 0 && firm > light, "pressure did not change brush alpha: " + zero + ", " + light + ", " + firm);
            // Mouse (pointerType == 1) with zero reported pressure must fall back to 1.0f and deposit non-zero alpha.
            b.showLayer(h, 3, 64, 64, ByteBuffer.allocateDirect(64 * 64 * 4), 256);
            b.penEvent(h, 0, 50, 1, 0, 32, 32, 0f, 0, 0, 9);
            b.penEvent(h, 2, 50, 1, 0, 32, 32, 0f, 0, 0, 9);
            byte[] mouseZeroPatch = takePatch(b, h);
            check(mouseZeroPatch != null && mouseZeroPatch.length > 16, "zero-pressure mouse did not paint");
            ByteBuffer mzh = ByteBuffer.wrap(mouseZeroPatch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            mzh.getInt(); mzh.getInt(); int mzw = mzh.getInt(), mzt = mzh.getInt(), mzn = mzw * mzt * 4;
            long mouseZeroAlpha = 0;
            for (int i = 16 + mzn + 3; i < mouseZeroPatch.length; i += 4) mouseZeroAlpha += mouseZeroPatch[i] & 255;
            check(mouseZeroAlpha == firm, "zero-pressure mouse fallback mismatch: " + mouseZeroAlpha + " vs " + firm);
            // ---- смоук: перенос пигмента без чтения слоя с GPU ----
            // Краска слева (x < 16), справа прозрачно. Штрих смоука тащит красный пигмент
            // в чистую область: readback=0 на всём цикле, патч Undo/Redo на месте.
            ByteBuffer smudgeLayer = ByteBuffer.allocateDirect(64 * 64 * 4);
            for (int row = 0; row < 64; ++row) {
                for (int col = 0; col < 64; ++col) {
                    int offset = (row * 64 + col) * 4;
                    if (col < 16) { smudgeLayer.put(offset, (byte) 255); smudgeLayer.put(offset + 3, (byte) 255); }
                }
            }
            b.showLayer(h, 12, 64, 64, smudgeLayer, 256);
            b.setSmudgeParams(h, .9f, 1024f, 0f, .6f);
            long readbacksBefore = b.strokeReadbacks(h);
            b.penEvent(h, 0, 70, 1, 3, 8, 32, 1, 0, 0, 6);
            b.penEvent(h, 1, 70, 1, 3, 20, 32, 1, 0, 0, 6);
            b.penEvent(h, 1, 70, 1, 3, 32, 32, 1, 0, 0, 6);
            b.penEvent(h, 2, 70, 1, 3, 44, 32, 1, 0, 0, 6);
            check(b.strokeReadbacks(h) == readbacksBefore, "smudge stroke performed a layer readback");
            byte[] smudgePatch = takePatch(b, h);
            check(smudgePatch != null && smudgePatch.length > 16, "smudge undo patch missing");
            ByteBuffer sh = ByteBuffer.wrap(smudgePatch).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int sx = sh.getInt(), sy = sh.getInt(), sw = sh.getInt(), st = sh.getInt(), sn = sw * st * 4;
            check(sn > 0 && smudgePatch.length == 16 + 2 * sn, "invalid smudge patch");
            // Пигмент реально перенесён: в чистой области (x >= 16) появился красный.
            byte[] smudged = b.readLayerPixels(h, 12);
            check(smudged != null && smudged.length == 64 * 64 * 4, "smudge layer readback size");
            int carried = 0;
            for (int col = 16; col < 44; ++col) {
                int offset = (32 * 64 + col) * 4;
                if ((smudged[offset + 3] & 255) > 8) {
                    ++carried;
                    check((smudged[offset] & 255) > 8, "smudge deposited something other than canvas pigment");
                }
            }
            check(carried > 8, "smudge did not transport pigment: " + carried);
            long smudgeGen = b.layerGeneration(h, 12);
            b.restoreLayerStrokePatch(h, 12, smudgeGen, sx, sy, sw, st, Arrays.copyOfRange(smudgePatch, 16, 16 + sn));
            byte[] undone = b.readLayerPixels(h, 12);
            int undoneCarried = 0;
            for (int col = 16; col < 44; ++col) undoneCarried += (undone[(32 * 64 + col) * 4 + 3] & 255) > 8 ? 1 : 0;
            check(undoneCarried == 0, "smudge undo did not restore the layer");
            b.restoreLayerStrokePatch(h, 12, smudgeGen, sx, sy, sw, st, Arrays.copyOfRange(smudgePatch, 16 + sn, smudgePatch.length));
            byte[] redone = b.readLayerPixels(h, 12);
            int redoneCarried = 0;
            for (int col = 16; col < 44; ++col) redoneCarried += (redone[(32 * 64 + col) * 4 + 3] & 255) > 8 ? 1 : 0;
            check(redoneCarried == carried, "smudge redo did not restore the smudged pixels");
            System.out.println("Smudge pigment transfer, readback=0 and Undo/Redo OK: " + carried + " px");
            // Multi-layer host retention, scene composition, per-layer generation restore, and pixel readback.
            ByteBuffer bottomClear = ByteBuffer.allocateDirect(32 * 32 * 4);
            ByteBuffer topClear = ByteBuffer.allocateDirect(32 * 32 * 4);
            b.clearLayers(h);
            b.uploadLayer(h, 10, 32, 32, bottomClear, 128);
            b.uploadLayer(h, 11, 32, 32, topClear, 128);
            long gen10 = b.layerGeneration(h, 10), gen11 = b.layerGeneration(h, 11);
            check(gen10 > 0 && gen11 > 0 && gen10 != gen11, "distinct layer generations expected");
            int[] sceneOps = new int[] { 0, 10, 0, 0, 0, 11, 0, 0 };
            float[] sceneParams = new float[] {
                32f, 0f, 0f, 32f, 0f, 0f, 1f, 0f,
                32f, 0f, 0f, 32f, 0f, 0f, 1f, 0f
            };
            b.configureScene(h, 32, 32, sceneOps, sceneParams, 2, 10, 32, 32);
            int[] bothBlank = b.renderHost(h);
            b.penEvent(h, 0, 61, 1, 0, 8, 8, 0f, 0, 0, 4);
            b.penEvent(h, 2, 61, 1, 0, 8, 8, 0f, 0, 0, 4);
            byte[] patch10 = takePatch(b, h);
            check(patch10 != null && patch10.length > 16, "multi-layer stroke 10 patch missing");
            int[] afterLayer10 = b.renderHost(h);
            check(!Arrays.equals(bothBlank, afterLayer10), "multi-layer stroke 10 did not render");
            // Switch active paint target to layer 11 without losing layer 10!
            b.configureScene(h, 32, 32, sceneOps, sceneParams, 2, 11, 32, 32);
            check(Arrays.equals(afterLayer10, b.renderHost(h)), "switching active layer lost layer 10 stroke");
            b.penEvent(h, 0, 62, 1, 2, 24, 24, 0f, 0, 0, 4);
            b.penEvent(h, 2, 62, 1, 2, 24, 24, 0f, 0, 0, 4);
            byte[] patch11 = takePatch(b, h);
            check(patch11 != null && patch11.length > 16, "multi-layer stroke 11 patch missing");
            int[] afterBoth = b.renderHost(h);
            check(!Arrays.equals(afterLayer10, afterBoth), "multi-layer stroke 11 did not render");
            byte[] read10 = b.readLayerPixels(h, 10);
            check(read10 != null && read10.length == 32 * 32 * 4 && (read10[(8 * 32 + 8) * 4 + 3] & 255) > 0,
                  "readLayerPixels did not contain layer 10 stroke");
            // Restore layer 10's before-patch even while layer 11 is active.
            ByteBuffer p10h = ByteBuffer.wrap(patch10).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            int p10x = p10h.getInt(), p10y = p10h.getInt(), p10w = p10h.getInt(), p10t = p10h.getInt(), p10n = p10w * p10t * 4;
            b.restoreLayerStrokePatch(h, 10, gen10, p10x, p10y, p10w, p10t, Arrays.copyOfRange(patch10, 16, 16 + p10n));
            int[] afterUndo10 = b.renderHost(h);
            check(!Arrays.equals(afterBoth, afterUndo10) && !Arrays.equals(bothBlank, afterUndo10),
                  "per-layer undo of layer 10 did not preserve layer 11");
            b.dropLayers(h, new int[] { 10, 11 });
            check(b.layerGeneration(h, 10) == 0 && b.layerGeneration(h, 11) == 0, "dropLayers left generation");
            System.out.println("Zero-pressure mouse fallback, multi-layer retention, readLayerPixels and per-layer undo OK");
            rejected(() -> b.penEvent(h, 0, 42, 0, 0, 32, 32, Float.POSITIVE_INFINITY, 0, 0, 9));
            rejected(() -> b.penEvent(h, 0, 42, 0, 0, 32, 32, -.1f, 0, 0, 9));
            rejected(() -> b.penEvent(h, 0, 42, 0, 0, 32, 32, 1, Float.NaN, 0, 9));
            System.out.println("Synthetic JNI pressure affects brush alpha; zero/light/firm=" + zero + "/" + light + "/" + firm);
            long eraseZero = eraserAlpha(b, h, 0f), eraseLight = eraserAlpha(b, h, .25f), eraseFirm = eraserAlpha(b, h, 1f);
            check(eraseZero > eraseLight && eraseLight > eraseFirm,
                "pressure did not change eraser alpha: " + eraseZero + ", " + eraseLight + ", " + eraseFirm);
            System.out.println("Synthetic JNI pressure affects eraser alpha; zero/light/firm=" + eraseZero + "/" + eraseLight + "/" + eraseFirm);
            System.out.println("Synthetic pen brush/eraser/cancel, shader backup, drawFrame pixels, native errors, validation, isolation and owner thread OK");
        } finally { b.closeHost(h); }
        // Explicit destroy + new D3D11 device/host, not recovery of an unexpectedly lost device.
        long fresh = b.createHost(128, 128);
        try {
            check(!b.copyShaderVerified(fresh), "copy shader compiled in initGL");
            ByteBuffer clear = ByteBuffer.allocateDirect(64 * 64 * 4);
            b.showLayer(fresh, 3, 64, 64, clear, 256);
            int[] blank = b.renderHost(fresh);
            event(b, fresh, 0, 10, 0, 32, 32, 1);
            check(b.copyShaderVerified(fresh), "new context shader copy not verified");
            event(b, fresh, 2, 10, 0, 32, 32, 1);
            check(!Arrays.equals(blank, b.renderHost(fresh)), "stroke failed in new context");
            System.out.println("Checked replacement busy/after end and destroyed/recreated host stroke OK; loss recovery not tested");
        } finally { b.closeHost(fresh); }
        // Simulate the production loss signal while a stroke is active; a peer host must survive it.
        long lost = b.createHost(128, 128), peer = b.createHost(128, 128);
        try {
            ByteBuffer clear = ByteBuffer.allocateDirect(64 * 64 * 4);
            b.showLayer(lost, 3, 64, 64, clear, 256);
            int[] peerBefore = b.renderHost(peer);
            event(b, lost, 0, 22, 0, 32, 32, 1);
            b.injectContextLossForSmoke(lost);
            try { b.renderHost(lost); throw new AssertionError("lost context was accepted"); }
            catch (IllegalStateException e) { check(e.getMessage().startsWith("D3D11_DEVICE_LOST:"), "loss was not classified"); }
            try { event(b, lost, 1, 22, 0, 32, 32, 1); throw new AssertionError("lost stroke was accepted"); }
            catch (IllegalStateException e) { check(e.getMessage().startsWith("D3D11_DEVICE_LOST:"), "lost stroke was not classified"); }
            b.closeHost(lost); lost = 0;
            check(Arrays.equals(peerBefore, b.renderHost(peer)), "closing lost host broke peer display");
            lost = b.createHost(128, 128);
            b.showLayer(lost, 3, 64, 64, clear, 256);
            int[] blank = b.renderHost(lost);
            event(b, lost, 0, 23, 0, 32, 32, 1); event(b, lost, 2, 23, 0, 32, 32, 1);
            check(!Arrays.equals(blank, b.renderHost(lost)), "drawFrame/brush after injected loss failed");
            System.out.println("Injected context loss during stroke: classified, peer survived, fresh source and drawFrame recovered");
        } finally { if (lost != 0) b.closeHost(lost); b.closeHost(peer); }
    }
}
