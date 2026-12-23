package app.ritm.mobile;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class NsuDetails {
    private static final Set<String> IGNORED = Set.of("основы", "введение", "и", "в", "по");

    private NsuDetails() {}

    static List<Event> merge(List<Event> planned, List<Event> live, List<Event> replaced, boolean includeLive) {
        Map<Instant, List<Event>> byStart = new HashMap<>();
        for (Event event : live) byStart.computeIfAbsent(event.start(), ignored -> new ArrayList<>()).add(event);
        Set<String> matched = new HashSet<>();
        List<Event> output = new ArrayList<>();
        for (Event event : planned) {
            Event official = event.university() ? match(event, byStart.getOrDefault(event.start(), List.of())) : null;
            if (official == null) {
                output.add(event);
                continue;
            }
            matched.add(official.id());
            output.add(event.revised(event.id(), event.title(),
                    event.place().isEmpty() ? official.place() : event.place(),
                    official.teacher().isEmpty() ? event.teacher() : official.teacher(),
                    event.start(), event.end(), event.reminder(), event.weekly()));
        }
        if (includeLive) {
            for (Event event : replaced) {
                if (!event.university()) continue;
                Event original = match(event, byStart.getOrDefault(event.start(), List.of()));
                if (original != null) matched.add(original.id());
            }
            for (Event event : live) {
                if (!matched.contains(event.id())) output.add(event);
            }
        }
        return output;
    }

    private static Event match(Event planned, List<Event> candidates) {
        Set<String> name = words(LessonKind.title(planned));
        if (name.isEmpty()) return null;
        LessonKind kind = LessonKind.of(planned);
        Event result = null;
        for (Event candidate : candidates) {
            LessonKind candidateKind = LessonKind.of(candidate);
            if (kind != LessonKind.OTHER && candidateKind != LessonKind.OTHER && kind != candidateKind) continue;
            Set<String> other = words(LessonKind.title(candidate));
            if (other.isEmpty() || (!name.containsAll(other) && !other.containsAll(name))) continue;
            if (result != null && (!result.place().equals(candidate.place())
                    || !result.teacher().equals(candidate.teacher()))) return null;
            result = candidate;
        }
        return result;
    }

    private static Set<String> words(String title) {
        String normalized = title.toLowerCase(Locale.ROOT).replace('ё', 'е')
                .replaceAll("(?<![а-я])ос(?![а-я])", "операционные системы");
        Set<String> words = new HashSet<>();
        for (String word : normalized.split("[^а-яa-z0-9]+")) {
            if (word.length() > 2 && !IGNORED.contains(word)) words.add(word.substring(0, Math.min(4, word.length())));
        }
        return words;
    }
}
