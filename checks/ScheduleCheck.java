package app.ritm.mobile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

public final class ScheduleCheck {
    public static void main(String[] args) throws Exception {
        String feed = """
                BEGIN:VCALENDAR
                VERSION:2.0
                BEGIN:VEVENT
                UID:lab
                SUMMARY:Лабораторная\\, практика
                LOCATION:Аудитория: 207 КПА
                DESCRIPTION:Кафедра\\nПреподаватель: Иванов И.И.
                DTSTART;TZID=Asia/Novosibirsk:20261202T090000
                DTEND;TZID=Asia/Novosibirsk:20261202T103500
                RRULE:FREQ=WEEKLY;INTERVAL=2;BYDAY=WE;UNTIL=20261230T103500;WKST=MO
                EXDATE;TZID=Asia/Novosibirsk:20261216T090000
                END:VEVENT
                END:VCALENDAR
                """;
        Instant first = Instant.parse("2026-12-02T02:00:00Z");
        Instant last = Instant.parse("2027-01-06T00:00:00Z");
        List<Event> events = NsuCalendar.read(feed, first, last);
        check(events.size() == 2, "biweekly and exception");
        check(events.get(0).start().equals(first), "Novosibirsk timezone");
        check(events.get(1).start().equals(Instant.parse("2026-12-30T02:00:00Z")), "UNTIL");
        check(events.get(0).title().equals("Лабораторная, практика"), "escaped iCalendar text");
        check(NsuCalendar.calendarUrl("12345").endsWith("/ics/group/12345"), "group-specific calendar URL");
        check(!NsuCalendar.validGroup("12345/../../"), "group input must be numeric");
        check(events.get(0).place().equals("207 КПА"), "room");
        check(events.get(0).teacher().equals("Иванов И.И."), "teacher from the description");
        Event live = events.get(0).revised("nsu:os", "Операционные системы (лекция)", "207 КПА",
                "Иванов И.И.", first, first.plusSeconds(5700), false, false);
        Event planned = new Event("config:os", "Введение в ОС", "", first, first.plusSeconds(5700),
                true, false, false);
        List<Event> enriched = NsuDetails.merge(List.of(planned), List.of(live), List.of(), true);
        check(enriched.size() == 1 && enriched.get(0).id().equals(planned.id()), "online duplicate is suppressed");
        check(enriched.get(0).place().equals(live.place()) && enriched.get(0).teacher().equals(live.teacher()),
                "matching configured class gets the room and teacher");
        Event other = planned.revised("config:physics", "Физика", "", "", first, planned.end(), false, false);
        check(NsuDetails.merge(List.of(other), List.of(live), List.of(), false).equals(List.of(other)),
                "different subject cannot inherit the room");
        check(NsuDetails.merge(List.of(), List.of(live), List.of(planned), true).isEmpty(),
                "a removed configured class does not come back as an online class");
        check(Event.at(events, first).now() == events.get(0), "start inclusive");
        check(Event.at(events, events.get(0).end()).now() == null, "end exclusive");
        check(Event.at(events, events.get(0).end()).next() == events.get(1), "next after a gap");
        check(NsuCalendar.read("BEGIN:VCALENDAR\nVERSION:2.0\nEND:VCALENDAR", first, last).isEmpty(),
                "official calendar can be empty");
        try {
            NsuCalendar.read("<html>NSU is temporarily unavailable</html>", first, last);
            throw new AssertionError("HTML error accepted as schedule");
        } catch (IllegalArgumentException expected) {
            // A failed download must never replace a valid schedule snapshot.
        }
        Event personal = new Event("personal", "Гитара", "", first, first.plusSeconds(1800),
                false, true, true);
        check(LessonKind.of(personal) == LessonKind.PERSONAL, "personal tasks have their own presentation");
        checkKind("Физика (лабораторное занятие)", LessonKind.LAB, first);
        checkKind("Физика (лекция)", LessonKind.LECTURE, first);
        checkKind("Физика (практическое занятие)", LessonKind.SEMINAR, first);
        checkKind("Физика (семинар)", LessonKind.SEMINAR, first);
        Event exam = new Event("nsu:exam", "Физика (экзамен)", "", first, first.plusSeconds(3600),
                true, false, false);
        check(LessonKind.of(exam) == LessonKind.OTHER && LessonKind.title(exam).equals(exam.title()),
                "unknown types keep their original names");
        check(personal.instances(first, last).size() == 5, "personal weekly");
        Event.NowNext conflict = Event.at(List.of(personal, events.get(0)), first);
        check(conflict.concurrent() == 2 && conflict.now().university(), "university shown first");
        checkWindows(first);
        if (args.length > 0) {
            List<Event> official = NsuCalendar.read(Files.readString(Path.of(args[0])),
                    Instant.parse("2026-09-01T00:00:00Z"), last);
            check(official.size() > 20, "real NSU recurrences expand");
            check(official.stream().anyMatch(event -> !event.place().isEmpty()), "real NSU rooms");
            check(official.stream().anyMatch(event -> !event.teacher().isEmpty()), "real NSU teachers");
            check(official.stream().map(Event::id).distinct().count() == official.size(), "no duplicate occurrences");
            System.out.println("Official NSU calendar: " + official.size() + " occurrences");
        }
        System.out.println("Schedule checks passed");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static void checkKind(String title, LessonKind kind, Instant time) {
        Event event = new Event("nsu:sample", title, "", time, time.plusSeconds(3600), true, false, false);
        check(LessonKind.of(event) == kind, "classifies " + title);
        check(LessonKind.title(event).equals("Физика"), "label is not duplicated for " + title);
    }

    private static void checkWindows(Instant time) {
        Event first = block("first", time, 0, 95, true);
        Event afterBreak = block("next", time, 110, 205, true);
        Event afterWindow = block("later", time, 220, 315, true);
        check(ScheduleWindows.visibleGaps(List.of(first, afterBreak)).isEmpty(),
                "ordinary fifteen-minute break is hidden");
        check(ScheduleWindows.visibleGaps(List.of(first, afterWindow)).equals(
                List.of(new ScheduleWindows.Window(first.end(), afterWindow.start(), true))),
                "long unoccupied interval between classes is shown");
        Event task = block("personal", time, 130, 180, false);
        check(ScheduleWindows.visibleGaps(List.of(first, task, afterWindow)).isEmpty(),
                "a task occupying the open period prevents a misleading window");
        check(ScheduleWindows.visibleGaps(List.of(first, block("personal", time, 220, 315, false))).equals(
                List.of(new ScheduleWindows.Window(first.end(), afterWindow.start(), false))),
                "free time outside classes preserves the personal gap");
        Event overlap = block("overlap", time, 80, 120, true);
        check(ScheduleWindows.visibleGaps(List.of(first, overlap, afterWindow)).equals(
                List.of(new ScheduleWindows.Window(overlap.end(), afterWindow.start(), true))),
                "overlap extends the occupied interval");
    }

    private static Event block(String id, Instant time, long start, long end, boolean university) {
        return new Event(id, id, "", time.plusSeconds(start * 60), time.plusSeconds(end * 60),
                university, false, false);
    }
}
