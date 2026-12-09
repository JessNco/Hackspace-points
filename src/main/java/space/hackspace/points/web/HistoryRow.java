package space.hackspace.points.web;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import space.hackspace.points.domain.Completion;

/** One claim in a task's history: the claimer, any co-claimers, the whole pot and the extra data recorded. */
public record HistoryRow(String userName, List<String> with, int points, Instant doneAt, List<String> extra) {

    /** Folds the per-participant rows of each joint claim into one row (input newest first). */
    public static List<HistoryRow> of(List<Completion> rows, Function<Completion, List<String>> extra, int limit) {
        Map<Object, List<Completion>> groups = new LinkedHashMap<>();
        for (Completion c : rows) {
            Object key = c.getClaimGroupId() == null ? c.getId() : c.getClaimGroupId();
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(c);
        }
        List<HistoryRow> out = new ArrayList<>();
        for (List<Completion> g : groups.values()) {
            Completion main = g.stream().filter(Completion::isClaimer).findFirst().orElse(g.get(0));
            List<String> with = g.stream().filter(c -> c != main).map(Completion::getUserName).toList();
            out.add(new HistoryRow(main.getUserName(), with, g.stream().mapToInt(Completion::getPoints).sum(),
                    main.getDoneAt(), extra.apply(main)));
            if (out.size() == limit) {
                break;
            }
        }
        return out;
    }
}
