package app.ritm.mobile;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

public final class RitmWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        ScheduleReceiver.refresh(context);
    }

    @Override public void onDisabled(Context context) {
        ScheduleReceiver.refresh(context);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        ScheduleReceiver.refresh(context);
    }

    static void render(Context context, int[] ids, List<Event> events, Instant time) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        Event.NowNext selection = Event.at(events, time);
        Event current = selection.now();
        Event next = selection.next();
        boolean hasNextToday = next != null && AgendaText.sameDay(time, next.start());
        RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.widget_schedule);
        view.setTextViewText(R.id.widget_now, current == null
                ? (hasNextToday ? "Свободно" : "На сегодня всё") : LessonKind.title(current));
        String currentTime = current == null
                ? (hasNextToday ? "До " + AgendaText.clock(next.start()) : "")
                : scheduleLine(current)
                        + (selection.concurrent() > 1 ? " · пересечение" : "");
        setDetails(view, R.id.widget_now_time, currentTime);
        view.setTextColor(R.id.widget_now_label, current == null ? context.getColor(R.color.ritm_accent)
                : AgendaColors.readable(context, AgendaColors.event(context, current), R.color.ritm_surface));
        view.setTextViewText(R.id.widget_next, next == null ? "Событий нет" : LessonKind.title(next));
        view.setTextColor(R.id.widget_next_label, next == null ? context.getColor(R.color.ritm_muted)
                : AgendaColors.readable(context, AgendaColors.event(context, next), R.color.ritm_surface));
        setDetails(view, R.id.widget_next_time, next == null ? ""
                : (hasNextToday ? "" : AgendaText.shortDay(next.start()) + " · ") + scheduleLine(next));
        countdown(view, R.id.widget_now_countdown, current == null ? null : current.end(), "До конца %s", time);
        countdown(view, R.id.widget_next_countdown, next != null && time.until(next.start(), ChronoUnit.HOURS) < 24
                ? next.start() : null, "Через %s", time);
        view.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        for (int id : ids) {
            RemoteViews sized = view.clone();
            boolean showTeacher = manager.getAppWidgetOptions(id)
                    .getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 136) >= 160;
            setDetails(sized, R.id.widget_now_teacher, showTeacher && current != null ? current.teacher() : "");
            setDetails(sized, R.id.widget_next_teacher, showTeacher && next != null ? next.teacher() : "");
            manager.updateAppWidget(id, sized);
        }
    }

    private static String scheduleLine(Event event) {
        String place = AgendaText.location(event);
        return place.isEmpty() ? AgendaText.range(event) : AgendaText.range(event) + " · " + place;
    }

    private static void setDetails(RemoteViews view, int id, String text) {
        view.setTextViewText(id, text);
        view.setViewVisibility(id, text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static void countdown(RemoteViews view, int id, Instant target, String format, Instant now) {
        view.setViewVisibility(id, target == null ? View.GONE : View.VISIBLE);
        if (target == null) {
            view.setChronometer(id, SystemClock.elapsedRealtime(), format, false);
            return;
        }
        long base = SystemClock.elapsedRealtime() + target.toEpochMilli() - now.toEpochMilli();
        view.setChronometer(id, base, format, true);
        view.setChronometerCountDown(id, true);
    }
}
