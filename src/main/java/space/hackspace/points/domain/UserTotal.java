package space.hackspace.points.domain;

/** Points per member over some window (for ranks; not capped like the leaderboard query). */
public record UserTotal(String userSub, long total) {
}
