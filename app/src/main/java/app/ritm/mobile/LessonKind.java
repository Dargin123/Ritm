package app.ritm.mobile;

import java.util.Locale;

enum LessonKind {
    LAB("Лабораторная"), LECTURE("Лекция"), SEMINAR("Семинар"), OTHER("Пара"), PERSONAL("Личное");

    final String label;

    LessonKind(String label) {
        this.label = label;
    }

    static LessonKind of(Event event) {
        if (!event.university()) return PERSONAL;
        int suffix = typeSuffix(event.title());
        return suffix < 0 ? OTHER : fromSuffix(event.title().substring(suffix + 1, event.title().length() - 1));
    }

    static String title(Event event) {
        if (of(event) == OTHER || !event.university()) return event.title();
        return event.title().substring(0, typeSuffix(event.title())).trim();
    }

    private static int typeSuffix(String title) {
        int index = title.lastIndexOf('(');
        return index > 0 && title.endsWith(")") && !title.substring(0, index).trim().isEmpty() ? index : -1;
    }

    private static LessonKind fromSuffix(String value) {
        String type = value.toLowerCase(Locale.ROOT).trim();
        if (type.startsWith("лаборатор") || type.equals("лаб.")) return LAB;
        if (type.startsWith("лекц") || type.equals("лек.")) return LECTURE;
        if (type.startsWith("семинар") || type.startsWith("практическ")
                || type.equals("практика") || type.equals("пр.")) return SEMINAR;
        return OTHER;
    }
}
