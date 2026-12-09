package space.hackspace.points.celebration;

import org.springframework.stereotype.Component;

@Component
class CalmStyle implements CelebrationStyle {

    @Override
    public String id() { return "calm"; }

    @Override
    public String label() { return "Calm ✓"; }

    @Override
    public String description() { return "A quiet thank-you and the essentials. No movement."; }

    @Override
    public int order() { return 10; }
}
