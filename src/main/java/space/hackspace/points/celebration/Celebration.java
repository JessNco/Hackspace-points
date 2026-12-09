package space.hackspace.points.celebration;

import java.util.List;

import space.hackspace.points.web.TaskView;

/**
 * Everything a celebration page shows, derived from the database by completion id (so reloads work and no
 * session state is needed).
 */
public record Celebration(
        long completionId,
        TaskView task,
        String who,
        int points,
        int potTotal,
        int maxPoints,
        int percentOfMax,
        List<Participant> participants,
        String seasonName,
        long seasonTotal,
        long seasonClaims,
        long allTimeTotal,
        int rank,
        int rankedMembers,
        Integer rankBefore,
        int placesGained,
        String rankChange,
        String waited,
        String waitedRatio,
        boolean claimableNow,
        String nextClaimableIn,
        String nextClaimableAt,
        String doneAgo,
        List<String> extraData) {

    public record Participant(String name, int points, boolean claimer, boolean self) {
    }

    public boolean joint() {
        return participants.size() > 1;
    }

    /** Other participants than the one this page is about. */
    public List<Participant> others() {
        return participants.stream().filter(p -> !p.self()).toList();
    }
}
