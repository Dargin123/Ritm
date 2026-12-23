package app.ritm.mobile;

import android.content.Context;
import android.graphics.Color;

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

    static int readable(Context context, int color, int background) {
        float target = 4.5f * (Color.luminance(context.getColor(background)) + 0.05f) - 0.05f;
        int adjusted = color;
        for (int lightness = 10; Color.luminance(adjusted) < target && lightness <= 100; lightness += 10) {
            adjusted = Color.rgb(towardsWhite(Color.red(color), lightness),
                    towardsWhite(Color.green(color), lightness), towardsWhite(Color.blue(color), lightness));
        }
        return adjusted;
    }

    private static int towardsWhite(int channel, int percent) {
        return channel + (255 - channel) * percent / 100;
    }
}
