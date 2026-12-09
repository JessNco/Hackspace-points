package space.hackspace.points.domain;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** Someone who has used the app, keyed by the IdP's stable "sub". Upserted on UI and API use. */
@Entity
@Table(name = "app_member")
public class Member {

    @Id
    @Column(length = 255)
    private String sub;

    @Column(nullable = false, length = 255)
    private String displayName;

    @Column(nullable = false)
    private Instant firstSeen;

    @Column(nullable = false)
    private Instant lastSeen;

    /** Small string-to-string settings map, stored as JSON (e.g. "celebration" → "calm"). */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, length = 4000)
    private Map<String, String> preferences = new LinkedHashMap<>();

    protected Member() {
    }

    public Member(String sub, String displayName, Instant now) {
        this.sub = sub;
        this.displayName = displayName;
        this.firstSeen = now;
        this.lastSeen = now;
    }

    public void seen(String displayName, Instant now) {
        this.displayName = displayName;
        if (now.isAfter(lastSeen)) {
            this.lastSeen = now;
        }
    }

    public String preference(String key) {
        return preferences.get(key);
    }

    public void setPreference(String key, String value) {
        Map<String, String> copy = new LinkedHashMap<>(preferences);
        if (value == null) {
            copy.remove(key);
        } else {
            copy.put(key, value);
        }
        this.preferences = copy; // new instance so dirty checking notices
    }

    public String getSub() { return sub; }
    public String getDisplayName() { return displayName; }
    public Instant getFirstSeen() { return firstSeen; }
    public Instant getLastSeen() { return lastSeen; }
    public Map<String, String> getPreferences() { return Map.copyOf(preferences); }
}
