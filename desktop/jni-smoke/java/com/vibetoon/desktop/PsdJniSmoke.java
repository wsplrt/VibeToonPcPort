package com.vibetoon.desktop;
import com.vibetoon.nativebridge.PsdNative;
import com.vibetoon.nativebridge.LayerInfo;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

public final class PsdJniSmoke {
    static void check(boolean v, String reason) { if (!v) throw new AssertionError(reason); }
    static void expect(Class<? extends Throwable> type, Runnable r) {
        try { r.run(); } catch (Throwable e) { if (type.isInstance(e)) return; throw e; }
        throw new AssertionError("Expected " + type.getName());
    }
    static String hex(byte[] b) { StringBuilder s = new StringBuilder(); for (byte x:b) s.append(String.format("%02x",x&255)); return s.toString(); }
    public static void main(String[] args) throws Exception {
        System.load(new File(args[0], "vibetoon_native.dll").getAbsolutePath());
        PsdNative psd = new PsdNative();
        long original = psd.nativeOpen(new File(args[1]).getAbsolutePath());
        try { check(psd.nativeGetLayerCount(original) == 72, "test.psd count"); check(psd.nativeGetLayerInfo(original, 0) != null, "test.psd info"); }
        finally { psd.nativeClose(original); }
        long alphaFixture = psd.nativeOpen(new File(args[5]).getAbsolutePath());
        try {
            check(psd.nativeGetLayerCount(alphaFixture) == 3, "alpha fixture count");
            check(java.util.Arrays.equals(psd.nativeGetDocumentInfo(alphaFixture), new int[] {4,4,8,3}), "alpha document metadata");
            expect(IndexOutOfBoundsException.class, () -> psd.nativeGetLayerFeatures(alphaFixture, -1));
            expect(IndexOutOfBoundsException.class, () -> psd.nativeGetLayerFeatures(alphaFixture, 3));
            int matched = 0;
            for (int i = 0; i < 3; i++) {
                LayerInfo info = psd.nativeGetLayerInfo(alphaFixture, i);
                check(psd.nativeGetLayerFeatures(alphaFixture, i) == 0, "ordinary pixel layer feature flags");
                if (info.name.equals("no-alpha")) { check(!info.hasAlphaChannel, "absent alpha channel"); matched++; }
                else if (info.name.equals("opaque-alpha") || info.name.equals("partial-alpha")) {
                    check(info.hasAlphaChannel, "present alpha channel"); matched++;
                }
            }
            check(matched == 3, "alpha fixture records");
        } finally { psd.nativeClose(alphaFixture); }
        expect(IllegalStateException.class, () -> psd.nativeGetDocumentInfo(alphaFixture));
        expect(IllegalStateException.class, () -> psd.nativeGetLayerFeatures(alphaFixture, 0));
        Path dir = Files.createTempDirectory("vibetoon-\u0422\u0435\u0441\u0442-\uD83C\uDFA8");
        Path copy = dir.resolve("\u0421\u043B\u043E\u0439-\uD83C\uDFA8.psd");
        Files.copy(Path.of(args[2]), copy);
        try {
            String expected = args[3];
            java.util.List<String> hashes = Files.readAllLines(Path.of(args[4]), java.nio.charset.StandardCharsets.US_ASCII);
            check(hashes.size() == 60, "60 independent hashes required");
            for (int cycle = 0; cycle < 20; cycle++) {
                long h = psd.nativeOpen(copy.toString());
                try {
                    check(psd.nativeGetLayerCount(h) == 64, "stress physical records");
                    int index = -1;
                    for (int i = 0; i < psd.nativeGetLayerCount(h); i++) {
                        LayerInfo info = psd.nativeGetLayerInfo(h, i);
                        if (info.name.equals("\u0421\u043B\u043E\u0439 00 \uD83C\uDFA8")) {
                            index = i; check(info.width == 16 && info.height == 12 && info.blendMode.equals("mul "), "stress metadata"); break;
                        }
                    }
                    check(index >= 0, "Unicode layer missing"); final int selected = index;
                    if (cycle == 0) {
                        int matched = 0; boolean[] seen = new boolean[60];
                        for (int i = 0; i < psd.nativeGetLayerCount(h); i++) {
                            LayerInfo layer = psd.nativeGetLayerInfo(h, i);
                            if (!layer.name.startsWith("\u0421\u043B\u043E\u0439 ")) continue;
                            int number = Integer.parseInt(layer.name.substring(5, 7));
                            check(layer.name.equals(String.format("\u0421\u043B\u043E\u0439 %02d \uD83C\uDFA8", number)), "Unicode layer name");
                            check(number >= 0 && number < 60 && !seen[number], "duplicate/invalid layer number"); seen[number] = true;
                            check(layer.width == 16 && layer.height == 12 && layer.x == 10 + number * 13 && layer.y == 10 + number * 17, "layer bounds");
                            check(layer.blendMode.equals(number == 0 ? "mul " : "norm"), "blend mode");
                            ByteBuffer image = ByteBuffer.allocateDirect(768);
                            check(psd.nativeDecodeLayer(h, i, image, 64) == 64, "all layer decode");
                            byte[] pixels = new byte[768]; image.get(pixels);
                            check(hex(MessageDigest.getInstance("SHA-256").digest(pixels)).equals(hashes.get(number)), "layer pixel mismatch " + number);
                            boolean partial = false;
                            for (int pos=3; pos<pixels.length; pos+=4) { int a=pixels[pos]&255; if (a>0 && a<255) partial=true; }
                            check(partial, "partial alpha missing " + number); matched++;
                        }
                        check(matched == 60, "not all pixel layers decoded");
                        System.out.println("All 60 layers: independent premultiplied RGBA hashes and partial alpha OK");
                    }
                    expect(IllegalArgumentException.class, () -> psd.nativeDecodeLayer(h, selected, ByteBuffer.allocate(768),64));
                    expect(IllegalArgumentException.class, () -> psd.nativeDecodeLayer(h, selected, ByteBuffer.allocateDirect(767),64));
                    ByteBuffer out = ByteBuffer.allocateDirect(12 * 68);
                    check(psd.nativeDecodeLayer(h, selected, out, 68) == 68, "stride return");
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    for (int y=0; y<12; y++) for (int x=0; x<64; x++) md.update(out.get(y*68+x));
                    check(hex(md.digest()).equals(expected), "premultiplied RGBA hash differs from independent reference");
                } finally { psd.nativeClose(h); }
                expect(IllegalStateException.class, () -> psd.nativeGetLayerCount(h));
                expect(IllegalStateException.class, () -> psd.nativeClose(h));
            }
        } finally { Files.deleteIfExists(copy); Files.deleteIfExists(dir); }
        System.out.println("PSD JNI 20 open/decode/close cycles, Unicode paths/layers, alpha hash and invalid buffers OK; leaks not measured");
    }
}
