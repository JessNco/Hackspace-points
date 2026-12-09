package space.hackspace.points.web;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import space.hackspace.points.domain.Task;
import space.hackspace.points.qr.QrSvg;
import space.hackspace.points.season.Season;
import space.hackspace.points.season.SeasonService;
import space.hackspace.points.service.TaskService;

/** Wall display: big tiles, most urgent first, QR codes on the ones that need doing, season leaderboard. */
@Controller
public class KioskController {

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm", Locale.UK);

    /**
     * @param urgent overdue: gets a QR code so someone can scan and claim it on the spot
     * @param maxed  at the cap: pulses
     */
    public record Tile(TaskView task, double ratio, boolean urgent, boolean maxed, String shortUrl, String qrSvg) {
    }

    private final TaskService service;
    private final SeasonService seasons;
    private final PublicUrls urls;

    public KioskController(TaskService service, SeasonService seasons, PublicUrls urls) {
        this.service = service;
        this.seasons = seasons;
        this.urls = urls;
    }

    @GetMapping("/kiosk")
    String kiosk(@RequestParam(defaultValue = "30") int refresh, HttpServletRequest request, Model model) {
        Instant now = service.now();
        List<Tile> tiles = service.listByPoints().stream()
                .sorted(Comparator.comparingDouble((Task t) -> -t.dueRatio(now))
                        .thenComparing(t -> t.getName().toLowerCase(Locale.ROOT)))
                .map(t -> tile(t, now, request))
                .toList();
        Season season = seasons.current();
        model.addAttribute("tiles", tiles);
        model.addAttribute("urgentCount", tiles.stream().filter(Tile::urgent).count());
        model.addAttribute("season", season);
        model.addAttribute("board", seasons.leaderboard(season, 10));
        model.addAttribute("updated", HHMM.format(now.atZone(seasons.zone())));
        model.addAttribute("refresh", Math.max(10, Math.min(600, refresh)));
        return "kiosk";
    }

    private Tile tile(Task t, Instant now, HttpServletRequest request) {
        double ratio = t.dueRatio(now);
        boolean urgent = ratio >= 1;
        String url = urls.task(request, t.getSlug());
        return new Tile(TaskView.of(t, now, seasons.zone()), ratio, urgent, ratio >= t.getCap(), PublicUrls.shortForm(url),
                urgent ? QrSvg.render(url, "Scan to claim " + t.getName()) : null);
    }
}
