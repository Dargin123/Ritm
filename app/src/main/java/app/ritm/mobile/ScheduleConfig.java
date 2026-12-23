package app.ritm.mobile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

record ScheduleConfig(String name, List<ScheduleConfig.Profile> profiles, String json, LocalDate importedOn,
                      LocalDate oddMonday, String nsuGroup) {
    private static final int MAX_BYTES = 1_000_000;
    private static final int MAX_EVENTS = 1000;

    record Profile(String id, String name, boolean includeNsu, List<Event> events) {}
    private record Category(String name, Integer color, boolean university) {}

    Profile profile(String id) {
        for (Profile profile : profiles) {
            if (profile.id().equals(id)) return profile;
        }
        return null;
    }

    static ScheduleConfig read(InputStream input, LocalDate today) throws IOException {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int count; (count = input.read(buffer)) != -1;) {
                if (output.size() + count > MAX_BYTES) throw new IllegalArgumentException("Файл больше 1 МБ.");
                output.write(buffer, 0, count);
            }
            return parse(new String(output.toByteArray(), StandardCharsets.UTF_8), today);
        }
    }

    static ScheduleConfig parse(String text, LocalDate today) {
        try {
            if (text.startsWith("\uFEFF")) text = text.substring(1);
            JSONTokener tokens = new JSONTokener(text);
            if (!(tokens.nextValue() instanceof JSONObject root) || tokens.nextClean() != 0) {
                throw new IllegalArgumentException("Ожидается один JSON-объект с расписанием.");
            }
            if (!(root.opt("version") instanceof Number version) || version.doubleValue() != 1) {
                throw new IllegalArgumentException("Поддерживается версия конфига 1.");
            }
            String name = string(root, "name", "Расписание");
            LocalDate anchor = root.has("startDate") ? parseDate(string(root, "startDate", "")) : today;
            LocalDate oddMonday = root.has("oddWeekMonday") ? parseDate(string(root, "oddWeekMonday", "")) : null;
            if (oddMonday != null && oddMonday.getDayOfWeek() != DayOfWeek.MONDAY) {
                throw new IllegalArgumentException("oddWeekMonday должен быть понедельником.");
            }
            String nsuGroup = string(root, "nsuGroup", "");
            if (!nsuGroup.isEmpty() && !NsuCalendar.validGroup(nsuGroup)) {
                throw new IllegalArgumentException("nsuGroup должен содержать номер группы НГУ.");
            }
            Map<String, Category> categories = categories(root);
            List<Profile> profiles = new ArrayList<>();
            if (root.has("profiles")) {
                if (!(root.opt("profiles") instanceof JSONArray modes) || modes.length() == 0 || modes.length() > 20) {
                    throw new IllegalArgumentException("В profiles должно быть от 1 до 20 режимов.");
                }
                HashSet<String> ids = new HashSet<>();
                for (int index = 0; index < modes.length(); index++) {
                    if (!(modes.opt(index) instanceof JSONObject mode)) {
                        throw new IllegalArgumentException("Каждый режим должен быть JSON-объектом.");
                    }
                    String id = string(mode, "id", "");
                    String label = string(mode, "name", "");
                    if (id.isEmpty() || label.isEmpty() || !ids.add(id)) {
                        throw new IllegalArgumentException("У каждого режима должны быть имя и уникальный id.");
                    }
                    profiles.add(new Profile(id, label, flag(mode, "includeNsu", true),
                            events(mode, anchor, oddMonday, root.has("startDate"), categories)));
                }
            } else {
                profiles.add(new Profile("default", name, flag(root, "includeNsu", true),
                        events(root, anchor, oddMonday, root.has("startDate"), categories)));
            }
            return new ScheduleConfig(name.isEmpty() ? "Расписание" : name, List.copyOf(profiles), text, today,
                    oddMonday, nsuGroup);
        } catch (JSONException error) {
            throw new IllegalArgumentException("Не удалось прочитать JSON-файл.", error);
        }
    }

    private static Map<String, Category> categories(JSONObject root) {
        Map<String, Category> categories = new HashMap<>();
        if (!root.has("categories")) return categories;
        if (!(root.opt("categories") instanceof JSONObject definitions)) {
            throw new IllegalArgumentException("Поле categories должно быть JSON-объектом.");
        }
        Iterator<?> keys = definitions.keys();
        while (keys.hasNext()) {
            String id = (String) keys.next();
            if (!(definitions.opt(id) instanceof JSONObject definition)) {
                throw new IllegalArgumentException("Категория должна быть JSON-объектом.");
            }
            String color = string(definition, "color", "");
            if (!color.isEmpty() && !color.matches("#[0-9a-fA-F]{6}")) {
                throw new IllegalArgumentException("Цвет категории должен быть в формате #RRGGBB.");
            }
            Integer value = color.isEmpty() ? null : 0xFF000000 | Integer.parseInt(color.substring(1), 16);
            categories.put(id, new Category(string(definition, "name", id), value,
                    flag(definition, "university", false)));
        }
        return categories;
    }

    private static List<Event> events(JSONObject mode, LocalDate anchor, LocalDate oddMonday,
                                      boolean fixedAnchor, Map<String, Category> categories) {
        if (!(mode.opt("events") instanceof JSONArray entries) || entries.length() == 0
                || entries.length() > MAX_EVENTS) {
            throw new IllegalArgumentException("Режим должен содержать от 1 до 1000 задач.");
        }
        List<Event> events = new ArrayList<>();
        HashSet<String> ids = new HashSet<>();
        for (int index = 0; index < entries.length(); index++) {
            try {
                if (!(entries.opt(index) instanceof JSONObject entry)) {
                    throw new IllegalArgumentException("Ожидается JSON-объект.");
                }
                Event event = event(entry, anchor, oddMonday, fixedAnchor, categories);
                if (ids.add(event.id())) events.add(event);
            } catch (IllegalArgumentException | DateTimeException error) {
                throw new IllegalArgumentException("Задача " + (index + 1) + ". " + error.getMessage(), error);
            }
        }
        events.sort(Event.ORDER);
        return List.copyOf(events);
    }

    private static Event event(JSONObject entry, LocalDate anchor, LocalDate oddMonday,
                               boolean fixedAnchor, Map<String, Category> categories) {
        String title = string(entry, "title", "");
        if (title.isEmpty()) throw new IllegalArgumentException("Укажи название в поле title.");
        String place = string(entry, "place", "");
        boolean hasDate = entry.has("date");
        boolean hasWeekday = entry.has("weekday");
        boolean hasOffset = entry.has("dayOffset");
        if ((hasDate ? 1 : 0) + (hasWeekday ? 1 : 0) + (hasOffset ? 1 : 0) != 1) {
            throw new IllegalArgumentException("Укажи одно из полей date, weekday или dayOffset.");
        }

        LocalDate date;
        String dateKey;
        if (hasDate) {
            date = parseDate(string(entry, "date", ""));
            dateKey = date.toString();
        } else if (hasWeekday) {
            DayOfWeek weekday;
            try {
                weekday = DayOfWeek.valueOf(string(entry, "weekday", "").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("День недели указывается по-английски, от Monday до Sunday.", error);
            }
            date = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    .plusDays(weekday.getValue() - 1L);
            dateKey = fixedAnchor ? date.toString() : weekday.name();
        } else {
            if (!(entry.opt("dayOffset") instanceof Number offset) || offset.doubleValue() != offset.intValue()
                    || offset.intValue() < 0 || offset.intValue() > 3650) {
                throw new IllegalArgumentException("dayOffset — целое число от 0 до 3650.");
            }
            date = anchor.plusDays(offset.intValue());
            dateKey = fixedAnchor ? date.toString() : "offset:" + offset.intValue();
        }
        LocalTime start = parseTime(entry, "start");
        LocalTime end = parseTime(entry, "end");
        if (start.equals(end)) throw new IllegalArgumentException("Начало и конец задачи совпадают.");
        boolean weekly = flag(entry, "weekly", hasWeekday);
        boolean reminder = flag(entry, "reminder", false);
        String parity = string(entry, "parity", "");
        int interval = 1;
        if (!parity.isEmpty()) {
            if (!weekly || !hasWeekday || oddMonday == null || (!parity.equals("odd") && !parity.equals("even"))) {
                throw new IllegalArgumentException("Для чётности нужны weekday, oddWeekMonday и значение odd или even.");
            }
            LocalDate monday = date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
            boolean odd = Math.floorMod(ChronoUnit.WEEKS.between(oddMonday, monday), 2) == 0;
            if (odd != parity.equals("odd")) date = date.plusWeeks(1);
            interval = 2;
        }
        String categoryId = string(entry, "category", "");
        Category category = categories.get(categoryId);
        if (!categoryId.isEmpty() && category == null) {
            throw new IllegalArgumentException("Неизвестная категория " + categoryId + ".");
        }

        JSONArray identity = new JSONArray().put(title).put(place).put(dateKey)
                .put(start.toString()).put(end.toString()).put(weekly).put(parity).put(categoryId);
        String id = "config:" + UUID.nameUUIDFromBytes(identity.toString().getBytes(StandardCharsets.UTF_8));
        return new Event(id, title, place, date.atTime(start).atZone(Event.NSU_ZONE).toInstant(),
                date.plusDays(end.isBefore(start) ? 1 : 0).atTime(end).atZone(Event.NSU_ZONE).toInstant(),
                category != null && category.university(), reminder, weekly, interval,
                category == null ? "" : category.name(), category == null ? null : category.color());
    }

    private static LocalDate parseDate(String value) {
        try {
            if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new DateTimeException("Invalid date format");
            return LocalDate.parse(value);
        } catch (DateTimeException error) {
            throw new IllegalArgumentException("Дата должна быть в формате ГГГГ-ММ-ДД.", error);
        }
    }

    private static LocalTime parseTime(JSONObject object, String field) {
        String value = string(object, field, "");
        try {
            if (!value.matches("[0-9]{2}:[0-9]{2}")) throw new DateTimeException("Invalid time format");
            return LocalTime.parse(value);
        } catch (DateTimeException error) {
            throw new IllegalArgumentException("В поле " + field + " нужно указать время ЧЧ:ММ.", error);
        }
    }

    private static String string(JSONObject object, String field, String fallback) {
        if (!object.has(field)) return fallback;
        if (!(object.opt(field) instanceof String value)) {
            throw new IllegalArgumentException("Поле " + field + " должно быть текстом.");
        }
        return value.trim();
    }

    private static boolean flag(JSONObject object, String field, boolean fallback) {
        if (!object.has(field)) return fallback;
        if (!(object.opt(field) instanceof Boolean value)) {
            throw new IllegalArgumentException("Поле " + field + " должно быть true или false.");
        }
        return value;
    }
}
