package app.ritm.mobile;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

public final class ScheduleConfigCheck {
    public static void main(String[] args) throws Exception {
        LocalDate anchor = LocalDate.of(2026, 12, 23);
        ScheduleConfig config = ScheduleConfig.parse("""
                {
                  "version": 1,
                  "oddWeekMonday": "2026-12-21",
                  "nsuGroup": "12345",
                  "categories": {"class": {"name": "Пары", "color": "#3B82F6", "university": true}},
                  "profiles": [
                    {"id":"study", "name":"Учёба", "includeNsu":false, "events":[
                      {"weekday":"Monday", "start":"16:20", "end":"17:55", "title":"Чётная пара", "parity":"even", "category":"class"},
                      {"weekday":"Monday", "start":"16:20", "end":"17:30", "title":"Нечётный блок", "parity":"odd"},
                      {"weekday":"Monday", "start":"22:30", "end":"00:00", "title":"Вечер"},
                      {"dayOffset":2, "start":"08:00", "end":"09:00", "title":"Через два дня", "reminder":true}
                    ]}
                  ]
                }
                """, anchor);
        ScheduleConfig.Profile study = config.profile("study");
        check(study != null && !study.includeNsu(), "imported-only academic profile");
        check(config.oddMonday().equals(LocalDate.of(2026, 12, 21)) && config.nsuGroup().equals("12345"),
                "calendar details imported");
        Event even = find(study, "Чётная пара");
        Event odd = find(study, "Нечётный блок");
        check(even.university() && even.accentColor() == 0xFF3B82F6, "configured category");
        check(even.start().equals(Instant.parse("2026-12-28T09:20:00Z")), "first even week");
        check(odd.start().equals(Instant.parse("2026-12-21T09:20:00Z")), "first odd week");
        check(even.instances(Instant.parse("2026-12-21T00:00:00Z"), Instant.parse("2027-01-19T00:00:00Z"))
                .stream().map(Event::start).toList().equals(List.of(
                        Instant.parse("2026-12-28T09:20:00Z"), Instant.parse("2027-01-11T09:20:00Z"))),
                "every other week");
        check(find(study, "Вечер").end().equals(Instant.parse("2026-12-21T17:00:00Z")), "ends at next midnight");
        Event relative = find(study, "Через два дня");
        check(relative.reminder() && relative.start().equals(Instant.parse("2026-12-25T01:00:00Z")),
                "offset and reminders");
        checkEdits(even);
        try {
            ScheduleConfig.parse("{\"version\":1,\"events\":[{\"date\":\"2026-02-31\",\"title\":\"Ошибка\","
                    + "\"start\":\"09:00\",\"end\":\"10:00\"}]}", anchor);
            throw new AssertionError("Invalid date accepted");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("Задача 1"), "the failing entry is identified");
        }

        if (args.length > 0) {
            try (InputStream input = Files.newInputStream(Path.of(args[0]))) {
                ScheduleConfig real = ScheduleConfig.read(input, anchor);
                check(real.profiles().size() == 3, "all requested modes loaded");
                Instant from = Instant.parse("2026-12-20T17:00:00Z");
                Instant until = Instant.parse("2027-01-03T17:00:00Z");
                for (ScheduleConfig.Profile profile : real.profiles()) {
                    List<Event> occurrences = new ArrayList<>();
                    for (Event event : profile.events()) occurrences.addAll(event.instances(from, until));
                    occurrences.sort(Event.ORDER);
                    Event previous = null;
                    for (Event event : occurrences) {
                        check(event.end().isAfter(event.start()), "positive duration");
                        check(previous == null || !previous.end().isAfter(event.start()),
                                "overlap in " + profile.id() + " at " + event.start());
                        previous = event;
                    }
                    System.out.println(profile.id() + ": " + profile.events().size() + " templates, "
                            + occurrences.size() + " occurrences in two weeks");
                }
            }
        }
        System.out.println("Schedule config checks passed");
    }

    private static void checkEdits(Event template) {
        ConfigEdits edits = new ConfigEdits("{}");
        ConfigEdits.Target target = ConfigEdits.Target.at(template);
        Instant moved = template.start().plusSeconds(86_400);
        Event replacement = template.revised(template.id(), "Перенос", "103", "", moved,
                moved.plusSeconds(3600), false, false);
        edits.put(target, replacement);
        edits = new ConfigEdits(edits.json());
        check(edits.events(List.of(template), template.start(), moved).isEmpty(), "original date hidden");
        Event movedEvent = edits.events(List.of(template), moved, moved.plusSeconds(86_400)).get(0);
        check(movedEvent.title().equals("Перенос") && ConfigEdits.Target.at(movedEvent).equals(target),
                "moved date and edit identity persist");
        Instant next = template.start().plusSeconds(14 * 86_400);
        check(edits.events(List.of(template), next, next.plusSeconds(86_400)).get(0).title().equals(template.title()),
                "other occurrences preserved");
        edits.put(target, null);
        check(edits.events(List.of(template), moved, moved.plusSeconds(86_400)).isEmpty(), "one occurrence removed");
        edits.put(target.series(), template.revised(template.id(), "Новый заголовок", "", "",
                template.start(), template.end(), false, true));
        check(edits.events(List.of(template), next, next.plusSeconds(86_400)).get(0).title().equals("Новый заголовок"),
                "series edit retains parity and replaces other occurrences");
        edits.put(target.series(), null);
        check(edits.events(List.of(template), next, next.plusSeconds(86_400)).isEmpty(), "series removed");
    }

    private static Event find(ScheduleConfig.Profile profile, String title) {
        return profile.events().stream().filter(event -> event.title().equals(title)).findFirst().orElseThrow();
    }

    private static void check(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
