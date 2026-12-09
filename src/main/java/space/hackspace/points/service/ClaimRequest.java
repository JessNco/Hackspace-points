package space.hackspace.points.service;

import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.media.Schema;

/** Optional extras for a claim (JSON body on the API, form fields in the UI). */
public record ClaimRequest(
        @Schema(description = "Members who did it with you (sub or username). They must have made a claim of their "
                + "own before. The points are split equally; any remainder goes to you.")
        List<String> coClaimers,
        @Schema(description = "Values for the task's extra fields, keyed by field key (dates as yyyy-MM-dd)")
        Map<String, String> data) {

    public static final ClaimRequest NONE = new ClaimRequest(List.of(), Map.of());

    public List<String> coClaimers() {
        return coClaimers == null ? List.of() : coClaimers;
    }

    public Map<String, String> data() {
        return data == null ? Map.of() : data;
    }
}
