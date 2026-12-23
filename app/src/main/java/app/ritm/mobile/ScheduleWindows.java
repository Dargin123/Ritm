package app.ritm.mobile;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

final class ScheduleWindows {
    private static final Duration CLASS_LENGTH = Duration.ofMinutes(90);

    record Window(Instant start, Instant end, boolean classWindow) {}

    private ScheduleWindows() {}

    static List<Window> visibleGaps(List<Event> day) {
        int first = -1;
        int last = -1;
        for (int index = 0; index < day.size(); index++) {
            if (day.get(index).university()) {
                if (first < 0) first = index;
                last = index;
            }
        }
        List<Window> windows = new ArrayList<>();
        Instant occupiedUntil = null;
        for (int index = 0; index < day.size(); index++) {
            Event event = day.get(index);
            if (occupiedUntil != null) {
                boolean classWindow = first >= 0 && index > first && index <= last;
                Duration gap = Duration.between(occupiedUntil, event.start());
                if (gap.compareTo(classWindow ? CLASS_LENGTH : Duration.ofMinutes(1)) >= 0) {
                    windows.add(new Window(occupiedUntil, event.start(), classWindow));
                }
            }
            if (occupiedUntil == null || event.end().isAfter(occupiedUntil)) occupiedUntil = event.end();
        }
        return windows;
    }
}
