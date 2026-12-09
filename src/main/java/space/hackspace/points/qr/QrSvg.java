package space.hackspace.points.qr;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import com.google.zxing.qrcode.encoder.ByteMatrix;
import com.google.zxing.qrcode.encoder.Encoder;

/**
 * QR code as a standalone SVG, drawn by hand from ZXing's module matrix (no java.awt). Always black modules on a
 * white background with the standard 4-module quiet zone, so it scans on a dark-theme page, on a kiosk and on paper.
 * One SVG unit = one module; the SVG scales to whatever size CSS gives it.
 */
public final class QrSvg {

    public static final int QUIET_ZONE = 4;

    private QrSvg() {
    }

    /** The module matrix: {@code true} = dark. Exposed for tests. */
    public static boolean[][] modules(String text) {
        ByteMatrix m;
        try {
            m = Encoder.encode(text, ErrorCorrectionLevel.M,
                    Map.of(EncodeHintType.CHARACTER_SET, StandardCharsets.UTF_8.name())).getMatrix();
        } catch (WriterException e) {
            throw new IllegalArgumentException("Cannot encode QR: " + e.getMessage(), e);
        }
        boolean[][] out = new boolean[m.getHeight()][m.getWidth()];
        for (int y = 0; y < m.getHeight(); y++) {
            for (int x = 0; x < m.getWidth(); x++) {
                out[y][x] = m.get(x, y) == 1;
            }
        }
        return out;
    }

    /**
     * @param text  what the code encodes (a URL)
     * @param title accessible title (escaped here), or null
     */
    public static String render(String text, String title) {
        boolean[][] mod = modules(text);
        int n = mod.length;
        int size = n + 2 * QUIET_ZONE;
        StringBuilder path = new StringBuilder(n * n);
        for (int y = 0; y < n; y++) {
            int x = 0;
            while (x < n) {
                if (!mod[y][x]) {
                    x++;
                    continue;
                }
                int run = 1;
                while (x + run < n && mod[y][x + run]) {
                    run++;
                }
                // one horizontal run of dark modules as a closed 1-unit-high rectangle
                path.append('M').append(x + QUIET_ZONE).append(' ').append(y + QUIET_ZONE)
                        .append('h').append(run).append("v1h-").append(run).append('z');
                x += run;
            }
        }
        StringBuilder svg = new StringBuilder(path.length() + 400);
        svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").append(size).append(' ').append(size)
                .append("\" class=\"qr\" shape-rendering=\"crispEdges\" role=\"img\"");
        if (title != null) {
            svg.append(" aria-label=\"").append(escape(title)).append('"');
        }
        svg.append('>');
        if (title != null) {
            svg.append("<title>").append(escape(title)).append("</title>");
        }
        svg.append("<rect width=\"").append(size).append("\" height=\"").append(size).append("\" fill=\"#fff\"/>")
                .append("<path fill=\"#000\" d=\"").append(path).append("\"/></svg>");
        return svg.toString();
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
