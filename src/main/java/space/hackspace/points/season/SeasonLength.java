package space.hackspace.points.season;

/** How long a leaderboard season lasts ({@code hackspace.season}). */
public enum SeasonLength {
    QUARTER("2026-Q4"), MONTH("2026-11"), YEAR("2026");

    private final String example;

    SeasonLength(String example) {
        this.example = example;
    }

    public String example() {
        return example;
    }
}
