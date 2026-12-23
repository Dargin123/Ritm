package app.ritm.mobile;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class AgendaText {
    private static final Locale RU = Locale.forLanguageTag("ru-RU");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", RU).withZone(Event.NSU_ZONE);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE, d MMMM", RU).withZone(Event.NSU_ZONE);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", RU).withZone(Event.NSU_ZONE);

    private AgendaText() {}

    static String clock(Instant time) { return CLOCK.format(time); }
    static String day(Instant time) { return DAY.format(time); }
    static String shortDay(Instant time) { return SHORT_DAY.format(time); }
    static String range(Event event) { return clock(event.start()) + "–" + clock(event.end()); }
    static String location(Event event) {
        String place = event.place().trim();
        return place.isEmpty() || !event.university() || place.toLowerCase(RU).startsWith("ауд")
                ? place : "ауд. " + place;
    }

    static String details(Event event) {
        String place = location(event);
        if (place.isEmpty()) return event.teacher();
        return event.teacher().isEmpty() ? place : place + " · " + event.teacher();
    }
    static boolean sameDay(Instant first, Instant second) {
        return first.atZone(Event.NSU_ZONE).toLocalDate().equals(second.atZone(Event.NSU_ZONE).toLocalDate());
    }
}
