package space.hackspace.points.celebration;

/**
 * One way of celebrating a claim on /t/{slug}/done/{id}. To add a style: one {@code @Component} implementing this,
 * plus {@code templates/celebrate/<id>.html} with a {@code th:fragment="celebration"} (it gets the model attribute
 * {@code c}, a {@link Celebration}). Members pick theirs on /me/settings.
 */
public interface CelebrationStyle {

    /** Stable id, stored in member preferences and used as the template name. Lower-case, no spaces. */
    String id();

    /** Short name for the settings page. */
    String label();

    /** One line for the settings page. */
    String description();

    /** Position on the settings page (lower first). The first one is the default. */
    default int order() {
        return 100;
    }

    /** Template holding the {@code celebration} fragment. */
    default String template() {
        return "celebrate/" + id();
    }
}
