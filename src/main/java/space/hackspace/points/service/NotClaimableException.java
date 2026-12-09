package space.hackspace.points.service;

import java.time.Instant;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** A claim during dead time: 409 on the API, a friendly message in the UI. */
public class NotClaimableException extends ResponseStatusException {

    private final Instant claimableAt;

    public NotClaimableException(String slug, Instant claimableAt) {
        super(HttpStatus.CONFLICT, "Task " + slug + " was just done; it can be claimed again from " + claimableAt);
        this.claimableAt = claimableAt;
    }

    public Instant getClaimableAt() {
        return claimableAt;
    }
}
