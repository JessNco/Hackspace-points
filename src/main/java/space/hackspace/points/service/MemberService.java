package space.hackspace.points.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import space.hackspace.points.domain.Member;
import space.hackspace.points.domain.MemberRepository;
import space.hackspace.points.security.CurrentUser;

/** Keeps the member table up to date as people use the app. */
@Service
public class MemberService {

    /** lastSeen is only rewritten when it is older than this, so busy API clients don't write on every call. */
    static final Duration SEEN_RESOLUTION = Duration.ofMinutes(5);

    private final MemberRepository members;
    private final Clock clock;

    public MemberService(MemberRepository members, Clock clock) {
        this.members = members;
        this.clock = clock;
    }

    /**
     * Insert or refresh the member for this user. Runs in its own transaction; a concurrent first sighting may
     * lose the insert race with a DataIntegrityViolationException, which callers can ignore.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Member seen(CurrentUser who) {
        Instant now = clock.instant();
        Optional<Member> existing = members.findById(who.sub());
        if (existing.isEmpty()) {
            return members.save(new Member(who.sub(), who.displayName(), now));
        }
        Member m = existing.get();
        if (!m.getDisplayName().equals(who.displayName())
                || Duration.between(m.getLastSeen(), now).compareTo(SEEN_RESOLUTION) >= 0) {
            m.seen(who.displayName(), now);
        }
        return m;
    }

    @Transactional(readOnly = true)
    public Optional<Member> find(String sub) {
        return members.findById(sub);
    }

    @Transactional
    public void setPreference(CurrentUser who, String key, String value) {
        Member m = members.findById(who.sub()).orElseGet(() -> members.save(new Member(who.sub(), who.displayName(),
                clock.instant())));
        m.setPreference(key, value);
    }
}
