package space.hackspace.points.celebration;

import org.springframework.stereotype.Component;

@Component
class StatsNerdStyle implements CelebrationStyle {

    @Override
    public String id() { return "stats"; }

    @Override
    public String label() { return "Stats nerd 📊"; }

    @Override
    public String description() { return "All the numbers: curve position, share of the max, rank movement, timings."; }

    @Override
    public int order() { return 20; }
}
