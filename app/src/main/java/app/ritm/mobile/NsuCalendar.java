package app.ritm.mobile;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class NsuCalendar {
    static final String BASE_URL = "https://table.nsu.ru/";
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss");
    private static final Map<String, DayOfWeek> DAYS = Map.of(
            "MO", DayOfWeek.MONDAY, "TU", DayOfWeek.TUESDAY, "WE", DayOfWeek.WEDNESDAY,
            "TH", DayOfWeek.THURSDAY, "FR", DayOfWeek.FRIDAY, "SA", DayOfWeek.SATURDAY,
            "SU", DayOfWeek.SUNDAY);
    private static final Set<String> RULE_KEYS = Set.of("FREQ", "INTERVAL", "BYDAY", "WKST", "UNTIL", "COUNT");

    private record Property(String key, String value) {
        ZoneId zone() {
            for (String part : key.split(";")) {
                if (part.startsWith("TZID=")) {
                    return ZoneId.of(part.substring(5).replace("\"", ""));
                }
            }
            return Event.NSU_ZONE;
        }
    }

    private NsuCalendar() {}

    static boolean validGroup(String group) {
        return group.matches("[0-9]{1,10}");
    }

    static String calendarUrl(String group) {
        if (!validGroup(group)) throw new IllegalArgumentException("Invalid group number");
        return BASE_URL + "ics/group/" + group;
    }

    static List<Event> read(String calendar, Instant from, Instant until) {
        String text = calendar.replace("\r\n", "\n").replace("\n ", "").replace("\n\t", "").trim();
        if (!text.startsWith("BEGIN:VCALENDAR\n") || !text.endsWith("\nEND:VCALENDAR")
                || !text.contains("\nVERSION:2.0\n")) {
            throw new IllegalArgumentException("Invalid calendar");
        }
        Map<String, Event> events = new LinkedHashMap<>();
        List<Property> entry = null;
        for (String line : text.split("\n")) {
            if (line.equals("BEGIN:VEVENT")) {
                if (entry != null) throw new IllegalArgumentException("Nested event");
                entry = new ArrayList<>();
            } else if (line.equals("END:VEVENT")) {
                if (entry == null) throw new IllegalArgumentException("Unpaired event");
                append(entry, from, until, events);
                entry = null;
            } else if (entry != null && line.contains(":")) {
                int separator = line.indexOf(':');
                entry.add(new Property(line.substring(0, separator), line.substring(separator + 1)));
            }
        }
        if (entry != null) throw new IllegalArgumentException("Incomplete university event");
        return events.values().stream().sorted(Event.ORDER).collect(java.util.stream.Collectors.toList());
    }

    private static void append(List<Property> entry, Instant from, Instant until, Map<String, Event> result) {
        if (value(entry, "STATUS", "").equals("CANCELLED")) return;
        if (find(entry, "RECURRENCE-ID") != null || find(entry, "RDATE") != null) {
            throw new IllegalArgumentException("Unsupported recurrence exception");
        }
        Property startProperty = required(entry, "DTSTART");
        ZoneId zone = startProperty.value().endsWith("Z") ? ZoneId.of("UTC") : startProperty.zone();
        Instant start = instant(startProperty.value(), zone);
        Instant end = timestamp(required(entry, "DTEND"));
        Duration duration = Duration.between(start, end);
        if (duration.isNegative() || duration.isZero()) throw new IllegalArgumentException("Invalid duration");

        String uid = required(entry, "UID").value();
        String title = unescape(required(entry, "SUMMARY").value());
        String place = unescape(value(entry, "LOCATION", "")).replaceFirst("^Аудитория:\\s*", "");
        String teacher = Arrays.stream(unescape(value(entry, "DESCRIPTION", "")).split("\n"))
                .filter(line -> line.startsWith("Преподаватель:"))
                .map(line -> line.substring("Преподаватель:".length()).trim())
                .findFirst().orElse("");
        List<Instant> excluded = entry.stream().filter(property -> name(property).equals("EXDATE"))
                .flatMap(property -> Arrays.stream(property.value().split(","))
                        .map(date -> instant(date, property.zone()))).collect(java.util.stream.Collectors.toList());
        Property recurrence = find(entry, "RRULE");
        if (recurrence == null) {
            add(result, uid, title, place, teacher, start, duration, from, until, excluded);
            return;
        }

        Map<String, String> rule = new LinkedHashMap<>();
        for (String pair : recurrence.value().split(";")) {
            String[] parts = pair.split("=", 2);
            if (parts.length != 2 || !RULE_KEYS.contains(parts[0])) {
                throw new IllegalArgumentException("Unknown recurrence field");
            }
            rule.put(parts[0], parts[1]);
        }
        if (!"WEEKLY".equals(rule.get("FREQ"))) throw new IllegalArgumentException("Unsupported recurrence");
        int interval = Integer.parseInt(rule.getOrDefault("INTERVAL", "1"));
        int count = Integer.parseInt(rule.getOrDefault("COUNT", "20000"));
        if (interval < 1 || count < 1) throw new IllegalArgumentException("Invalid recurrence");
        Instant last = rule.containsKey("UNTIL") ? instant(rule.get("UNTIL"), zone) : until;
        LocalDateTime initial = LocalDateTime.ofInstant(start, zone);
        DayOfWeek weekStart = DAYS.get(rule.getOrDefault("WKST", "MO"));
        if (weekStart == null) throw new IllegalArgumentException("Invalid week start");
        LocalDate firstWeek = initial.toLocalDate().with(TemporalAdjusters.previousOrSame(weekStart));
        List<DayOfWeek> days = rule.containsKey("BYDAY")
                ? Arrays.stream(rule.get("BYDAY").split(",")).map(DAYS::get)
                        .collect(java.util.stream.Collectors.toList())
                : List.of(initial.getDayOfWeek());
        if (days.stream().anyMatch(day -> day == null)) throw new IllegalArgumentException("Invalid BYDAY");
        LocalDate lastDate = (last.isBefore(until) ? last : until).atZone(zone).toLocalDate();
        Instant rangeStart = from.minus(duration);
        LocalDate scanStart = rule.containsKey("COUNT") ? initial.toLocalDate() : rangeStart.atZone(zone).toLocalDate();
        if (scanStart.isBefore(initial.toLocalDate())) scanStart = initial.toLocalDate();
        for (LocalDate day = scanStart; !day.isAfter(lastDate) && count > 0; day = day.plusDays(1)) {
            long week = ChronoUnit.WEEKS.between(firstWeek, day.with(TemporalAdjusters.previousOrSame(weekStart)));
            if (week % interval != 0 || !days.contains(day.getDayOfWeek())) continue;
            Instant occurrence = day.atTime(initial.toLocalTime()).atZone(zone).toInstant();
            if (occurrence.isBefore(start) || occurrence.isAfter(last)) continue;
            count--;
            add(result, uid, title, place, teacher, occurrence, duration, from, until, excluded);
        }
    }

    private static void add(Map<String, Event> result, String uid, String title, String place, String teacher, Instant start,
                            Duration duration, Instant from, Instant until, List<Instant> excluded) {
        Instant end = start.plus(duration);
        if (!end.isAfter(from) || !start.isBefore(until) || excluded.contains(start)) return;
        String id = "nsu:" + uid + ":" + start;
        result.put(id, new Event(id, title, place, start, end, true, true, false, 1, "", null, teacher));
    }

    private static String name(Property property) {
        return property.key().split(";", 2)[0];
    }

    private static Property find(List<Property> entry, String key) {
        return entry.stream().filter(property -> name(property).equals(key)).findFirst().orElse(null);
    }

    private static Property required(List<Property> entry, String key) {
        Property property = find(entry, key);
        if (property == null) throw new IllegalArgumentException("Missing " + key);
        return property;
    }

    private static String value(List<Property> entry, String key, String fallback) {
        Property property = find(entry, key);
        return property == null ? fallback : property.value();
    }

    private static Instant timestamp(Property property) {
        return instant(property.value(), property.zone());
    }

    private static Instant instant(String value, ZoneId zone) {
        if (value.length() == 8) {
            return LocalDate.parse(value, DateTimeFormatter.BASIC_ISO_DATE).atStartOfDay(zone).toInstant();
        }
        if (value.endsWith("Z")) {
            return LocalDateTime.parse(value.substring(0, value.length() - 1), DATE_TIME)
                    .atZone(ZoneId.of("UTC")).toInstant();
        }
        return LocalDateTime.parse(value, DATE_TIME).atZone(zone).toInstant();
    }

    private static String unescape(String value) {
        return value.replace("\\n", "\n").replace("\\N", "\n")
                .replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\");
    }
}
