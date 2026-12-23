package app.ritm.mobile;

import android.content.Context;

final class AgendaColors {
    private AgendaColors() {}

    static int event(Context context, Event event) {
        LessonKind kind = LessonKind.of(event);
        if (event.accentColor() != null && (kind == LessonKind.OTHER || kind == LessonKind.PERSONAL)) {
            return event.accentColor();
        }
        return context.getColor(switch (kind) {
            case LAB -> R.color.ritm_lab;
            case LECTURE -> R.color.ritm_lecture;
            case SEMINAR -> R.color.ritm_seminar;
            case PERSONAL -> R.color.ritm_accent;
            case OTHER -> R.color.ritm_muted;
        });
    }

    static String label(Event event) {
        LessonKind kind = LessonKind.of(event);
        if (event.category().isEmpty() || (kind != LessonKind.OTHER && kind != LessonKind.PERSONAL)) {
            return kind.label;
        }
        return event.category();
    }
}
