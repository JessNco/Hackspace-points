package space.hackspace.points.web;

import java.time.format.DateTimeFormatter;
import java.util.Locale;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import space.hackspace.points.season.Season;
import space.hackspace.points.season.SeasonService;

/** Seasonal leaderboards: pick a season, see past winners and all-time. */
@Controller
public class LeaderboardController {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK);

    private final SeasonService seasons;

    public LeaderboardController(SeasonService seasons) {
        this.seasons = seasons;
    }

    @GetMapping("/leaderboard")
    String leaderboard(@RequestParam(required = false) String season, Model model) {
        Season selected = seasons.parseOrCurrent(season);
        Season current = seasons.current();
        model.addAttribute("selected", selected);
        model.addAttribute("isCurrent", selected.equals(current));
        model.addAttribute("range", DAY.format(selected.firstDay()) + " – " + DAY.format(selected.lastDay()));
        model.addAttribute("seasons", seasons.seasons());
        model.addAttribute("board", seasons.leaderboard(selected, 50));
        model.addAttribute("winners", seasons.pastWinners());
        model.addAttribute("allTime", seasons.allTime(25));
        model.addAttribute("zone", seasons.zone().getId());
        return "leaderboard";
    }
}
