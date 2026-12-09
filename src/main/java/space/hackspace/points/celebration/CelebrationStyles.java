package space.hackspace.points.celebration;

import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Component;

/** Registry of all {@link CelebrationStyle} beans. Unknown or missing ids fall back to the default (first) style. */
@Component
public class CelebrationStyles {

    public static final String PREFERENCE = "celebration";

    private final List<CelebrationStyle> styles;

    public CelebrationStyles(List<CelebrationStyle> styles) {
        this.styles = styles.stream().sorted(Comparator.comparingInt(CelebrationStyle::order)
                .thenComparing(CelebrationStyle::id)).toList();
        if (this.styles.isEmpty()) {
            throw new IllegalStateException("No celebration styles registered");
        }
    }

    public List<CelebrationStyle> all() {
        return styles;
    }

    public CelebrationStyle defaultStyle() {
        return styles.get(0);
    }

    public CelebrationStyle get(String id) {
        return styles.stream().filter(s -> s.id().equals(id)).findFirst().orElse(defaultStyle());
    }

    public boolean exists(String id) {
        return styles.stream().anyMatch(s -> s.id().equals(id));
    }
}
