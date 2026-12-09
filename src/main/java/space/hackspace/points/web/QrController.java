package space.hackspace.points.web;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

import space.hackspace.points.domain.Task;
import space.hackspace.points.qr.QrSvg;
import space.hackspace.points.security.HackspaceSecurityProperties;
import space.hackspace.points.service.TaskService;

/** QR codes for the permanent task URLs, singly as SVG and as a printable A4 sheet. */
@Controller
public class QrController {

    /** QR side length on paper. */
    public enum Size {
        S(30), M(45), L(65);

        final int mm;

        Size(int mm) {
            this.mm = mm;
        }

        public int getMm() {
            return mm;
        }
    }

    /** Supported cards-per-page layouts (columns × rows on A4 portrait). */
    static final int[][] LAYOUTS = {{1, 1}, {1, 2}, {2, 2}, {2, 3}, {2, 4}, {3, 3}, {3, 4}, {4, 5}};

    /** Printable area of A4 portrait with 10 mm margins. */
    static final int PAGE_W_MM = 190, PAGE_H_MM = 277;

    public record Card(String slug, String name, String every, int maxPoints, String url, String shortUrl, String svg) {
    }

    public record Choice(String slug, String name, boolean selected) {
    }

    private final TaskService service;
    private final PublicUrls urls;
    private final HackspaceSecurityProperties security;

    public QrController(TaskService service, PublicUrls urls, HackspaceSecurityProperties security) {
        this.service = service;
        this.urls = urls;
        this.security = security;
    }

    @GetMapping(value = "/t/{slug}/qr.svg", produces = "image/svg+xml")
    ResponseEntity<String> svg(@PathVariable String slug, HttpServletRequest request) {
        Task t = service.get(slug);
        String url = urls.task(request, t.getSlug());
        return ResponseEntity.ok()
                .contentType(MediaType.valueOf("image/svg+xml"))
                .cacheControl(PublicUrls.cacheControl(security, Duration.ofHours(1)))
                .header("X-Content-Type-Options", "nosniff")
                .body("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" + QrSvg.render(url, t.getName() + ": " + url));
    }

    @GetMapping("/qr")
    String sheet(@RequestParam(name = "task", required = false) List<String> selected,
                 @RequestParam(defaultValue = "M") Size size,
                 @RequestParam(defaultValue = "6") int perPage,
                 HttpServletRequest request, Model model) {
        List<Task> all = new ArrayList<>(service.listByPoints());
        all.sort(Comparator.comparing((Task t) -> t.getName().toLowerCase(Locale.ROOT)));
        Set<String> want = selected == null || selected.isEmpty() ? null : new HashSet<>(selected);

        List<Choice> choices = new ArrayList<>();
        List<Card> cards = new ArrayList<>();
        for (Task t : all) {
            boolean on = want == null || want.contains(t.getSlug());
            choices.add(new Choice(t.getSlug(), t.getName(), on));
            if (on) {
                String url = urls.task(request, t.getSlug());
                cards.add(new Card(t.getSlug(), t.getName(), TaskView.every(t.getInterval()), t.maxPoints(), url,
                        PublicUrls.shortForm(url), QrSvg.render(url, t.getName())));
            }
        }

        int[] layout = layoutFor(perPage);
        int cols = layout[0], rows = layout[1], per = cols * rows;
        List<List<Card>> pages = new ArrayList<>();
        for (int i = 0; i < cards.size(); i += per) {
            pages.add(cards.subList(i, Math.min(cards.size(), i + per)));
        }
        // QR side: the chosen size, shrunk to fit the cell (leaving room for the text below it)
        double cellW = (double) PAGE_W_MM / cols, cellH = (double) PAGE_H_MM / rows;
        double qrMm = Math.max(15, Math.min(size.mm, Math.min(cellW - 10, cellH - 30)));

        model.addAttribute("choices", choices);
        model.addAttribute("pages", pages);
        model.addAttribute("cardCount", cards.size());
        model.addAttribute("size", size);
        model.addAttribute("sizes", Size.values());
        model.addAttribute("perPage", per);
        model.addAttribute("layouts", java.util.Arrays.stream(LAYOUTS).map(l -> l[0] * l[1]).toList());
        model.addAttribute("sheetStyle", String.format(Locale.ROOT,
                "--cols:%d;--rows:%d;--qr:%.1fmm", cols, rows, qrMm));
        return "qr";
    }

    static int[] layoutFor(int perPage) {
        int[] best = LAYOUTS[3];
        for (int[] l : LAYOUTS) {
            if (l[0] * l[1] == perPage) {
                return l;
            }
        }
        return best;
    }
}
