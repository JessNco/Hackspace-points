package space.hackspace.points.celebration;

import org.springframework.stereotype.Component;

@Component
class ConfettiStyle implements CelebrationStyle {

    @Override
    public String id() { return "confetti"; }

    @Override
    public String label() { return "Confetti 🎉"; }

    @Override
    public String description() { return "Big number and falling confetti (CSS only; no confetti if you prefer reduced motion)."; }

    @Override
    public int order() { return 0; }
}
