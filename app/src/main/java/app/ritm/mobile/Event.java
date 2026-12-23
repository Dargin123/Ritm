package app.ritm.mobile;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

record Event(String id, String title, String place, Instant start, Instant end,
             boolean university, boolean reminder, boolean weekly,
             int weekInterval, String category, Integer accentColor, String teacher) {
    static final ZoneId NSU_ZONE = ZoneId.of("Asia/Novosibirsk");
    static final Comparator<Event> ORDER = Comparator.comparing(Event::start)
            .thenComparing(event -> !event.university()).thenComparing(Event::id);

    record NowNext(Event now, Event next, long concurrent) {}

    Event(String id, String title, String place, Instant start, Instant end,
          boolean university, boolean reminder, boolean weekly) {
        this(id, title, place, start, end, university, reminder, weekly, 1, "", null, "");
    }

    Event(String id, String title, String place, Instant start, Instant end,
          boolean university, boolean reminder, boolean weekly, int weekInterval, String category, Integer accentColor) {
        this(id, title, place, start, end, university, reminder, weekly, weekInterval, category, accentColor, "");
    }

    Event revised(String id, String title, String place, String teacher, Instant start, Instant end,
                  boolean reminder, boolean weekly) {
        return new Event(id, title, place, start, end, university, reminder, weekly,
                weekInterval, category, accentColor, teacher);
    }

    boolean fromConfig() {
        return id.startsWith("config:");
    }

    static NowNext at(List<Event> events, Instant time) {
        List<Event> active = events.stream()
                .filter(event -> !event.start().isAfter(time) && event.end().isAfter(time))
                .sorted(Comparator.comparing((Event event) -> !event.university()).thenComparing(ORDER))
                .collect(java.util.stream.Collectors.toList());
        Event next = events.stream().filter(event -> event.start().isAfter(time))
                .min(ORDER).orElse(null);
        return new NowNext(active.isEmpty() ? null : active.get(0), next, active.size());
    }

    List<Event> instances(Instant from, Instant until) {
        if (!weekly) {
            return end.isAfter(from) && start.isBefore(until) ? List.of(this) : List.of();
        }
        var first = start.atZone(NSU_ZONE);
        var firstEnd = end.atZone(NSU_ZONE);
        long offset = Math.max(0, java.time.temporal.ChronoUnit.WEEKS.between(
                first.toLocalDate(), from.atZone(NSU_ZONE).toLocalDate()) - 1);
        offset -= offset % weekInterval;
        List<Event> result = new ArrayList<>();
        for (long week = offset; first.plusWeeks(week).toInstant().isBefore(until); week += weekInterval) {
            Instant occurrenceStart = first.plusWeeks(week).toInstant();
            Instant occurrenceEnd = firstEnd.plusWeeks(week).toInstant();
            if (occurrenceEnd.isAfter(from)) {
                result.add(new Event(id, title, place, occurrenceStart, occurrenceEnd,
                        university, reminder, true, weekInterval, category, accentColor, teacher));
            }
        }
        return result;
    }
}
