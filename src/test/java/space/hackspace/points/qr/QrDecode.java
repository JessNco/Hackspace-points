package space.hackspace.points.qr;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

/**
 * Test helper: rasterise the SVG markup we emit (independently of the encoder: only the text is parsed) and decode
 * it with ZXing's reader. Understands exactly the subset QrSvg writes: a white background rect of the viewBox size
 * and one black path of "Mx yhNv1h-Nz" runs.
 */
public final class QrDecode {

    private static final Pattern VIEWBOX = Pattern.compile("viewBox=\"0 0 (\\d+) (\\d+)\"");
    private static final Pattern PATH = Pattern.compile("<path fill=\"#000\" d=\"([^\"]*)\"/>");
    private static final Pattern RUN = Pattern.compile("M(\\d+) (\\d+)h(\\d+)v1h-(\\d+)z");

    private QrDecode() {
    }

    public static String decode(String svg) throws Exception {
        return decode(svg, 6);
    }

    /** @param scale pixels per module */
    public static String decode(String svg, int scale) throws Exception {
        Matcher vb = VIEWBOX.matcher(svg);
        if (!vb.find()) {
            throw new AssertionError("no viewBox in " + svg);
        }
        int w = Integer.parseInt(vb.group(1)), h = Integer.parseInt(vb.group(2));
        if (!svg.contains("<rect width=\"" + w + "\" height=\"" + h + "\" fill=\"#fff\"/>")) {
            throw new AssertionError("no full-size white background");
        }
        Matcher pm = PATH.matcher(svg);
        if (!pm.find()) {
            throw new AssertionError("no black path");
        }
        boolean[][] dark = new boolean[h][w];
        String d = pm.group(1);
        Matcher run = RUN.matcher(d);
        int consumed = 0;
        while (run.find()) {
            if (run.start() != consumed) {
                throw new AssertionError("unexpected path data at " + consumed + ": " + d.substring(consumed));
            }
            consumed = run.end();
            int x = Integer.parseInt(run.group(1)), y = Integer.parseInt(run.group(2));
            int n = Integer.parseInt(run.group(3));
            if (n != Integer.parseInt(run.group(4))) {
                throw new AssertionError("run does not close: " + run.group());
            }
            for (int i = 0; i < n; i++) {
                dark[y][x + i] = true;
            }
        }
        if (consumed != d.length()) {
            throw new AssertionError("trailing path data: " + d.substring(consumed));
        }

        int pw = w * scale, ph = h * scale;
        int[] pixels = new int[pw * ph];
        for (int py = 0; py < ph; py++) {
            for (int px = 0; px < pw; px++) {
                pixels[py * pw + px] = dark[py / scale][px / scale] ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        BinaryBitmap bitmap = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(pw, ph, pixels)));
        // First without PURE_BARCODE: make the reader find the finder patterns itself, as a phone camera would.
        // ZXing-Java's detector misses about 0.6% of perfectly regular synthetic images (19 of 3000 kiosk-style URLs);
        // all of those decode exactly with PURE_BARCODE and with zxing-cpp, an independent decoder, from the same
        // raster. So on a detector miss, fall back to reading the exact module grid: a real encoding/SVG mistake
        // still fails, the detector heuristic doesn't make the build flaky.
        try {
            return new QRCodeReader().decode(bitmap, Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
        } catch (com.google.zxing.NotFoundException | com.google.zxing.ChecksumException
                 | com.google.zxing.FormatException detectorMiss) {
            return new QRCodeReader().decode(bitmap, Map.of(DecodeHintType.PURE_BARCODE, Boolean.TRUE)).getText();
        }
    }

    /** Number of modules of quiet zone on the left of row {@code y}-independent: smallest x of any dark run. */
    public static int quietZone(String svg) {
        Matcher run = RUN.matcher(svg);
        int min = Integer.MAX_VALUE;
        while (run.find()) {
            min = Math.min(min, Math.min(Integer.parseInt(run.group(1)), Integer.parseInt(run.group(2))));
        }
        return min;
    }
}
