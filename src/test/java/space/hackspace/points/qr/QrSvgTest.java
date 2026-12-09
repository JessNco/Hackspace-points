package space.hackspace.points.qr;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class QrSvgTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "http://localhost:8084/t/water-the-plants",
            "https://points.example.org/t/clean-the-laser-cutter-lens-and-mirrors-every-week-2",
            "https://hackspace.example/t/a",
            "https://例え.jp/t/ünïcødé-🔥", // non-ASCII is encoded as UTF-8 byte mode
    })
    void generatedSvgDecodesBackToTheUrl(String url) throws Exception {
        String svg = QrSvg.render(url, "title");
        assertThat(QrDecode.decode(svg)).isEqualTo(url);
        assertThat(QrDecode.decode(svg, 3)).isEqualTo(url);
    }

    @Test
    void hasQuietZoneWhiteBackgroundAndBlackModules() {
        String svg = QrSvg.render("https://points.example.org/t/bins", null);
        assertThat(QrDecode.quietZone(svg)).isEqualTo(QrSvg.QUIET_ZONE);
        assertThat(svg).startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\"")
                .contains("fill=\"#fff\"").contains("fill=\"#000\"")
                .doesNotContain("currentColor");
        int modules = QrSvg.modules("https://points.example.org/t/bins").length;
        int size = modules + 2 * QrSvg.QUIET_ZONE;
        assertThat(svg).contains("viewBox=\"0 0 " + size + " " + size + "\"");
    }

    @Test
    void titleIsEscaped() {
        String svg = QrSvg.render("https://x/t/a", "<b>\"Tea\" & cake</b>");
        assertThat(svg).contains("<title>&lt;b&gt;&quot;Tea&quot; &amp; cake&lt;/b&gt;</title>")
                .doesNotContain("<b>");
    }
}
