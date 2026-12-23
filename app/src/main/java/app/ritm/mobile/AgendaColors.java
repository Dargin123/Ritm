package app.ritm.mobile;

import android.content.Context;

final class AgendaColors {
    private AgendaColors() {}

    static int lesson(Context context, LessonKind kind) {
        return context.getColor(switch (kind) {
            case LAB -> R.color.ritm_lab;
            case LECTURE -> R.color.ritm_lecture;
            case SEMINAR -> R.color.ritm_seminar;
            case PERSONAL -> R.color.ritm_accent;
            case OTHER -> R.color.ritm_muted;
        });
    }
}
