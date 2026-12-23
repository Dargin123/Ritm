package app.ritm.mobile;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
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

    static void render(Context context, int[] ids, List<Event> events, Instant time) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        Event.NowNext selection = Event.at(events, time);
        Event current = selection.now();
        Event next = selection.next();
        boolean hasNextToday = next != null && AgendaText.sameDay(time, next.start());
        RemoteViews view = new RemoteViews(context.getPackageName(), R.layout.widget_schedule);
        view.setTextViewText(R.id.widget_now, current == null
                ? (hasNextToday ? "Свободно" : "На сегодня всё") : current.title());
        view.setTextViewText(R.id.widget_now_time, current == null
                ? (hasNextToday ? "До " + AgendaText.clock(next.start()) : "")
                : AgendaText.range(current) + (selection.concurrent() > 1 ? " · есть пересечение" : ""));
        view.setTextViewText(R.id.widget_next, next == null ? "Нет запланированных событий" : next.title());
        view.setTextViewText(R.id.widget_next_time, next == null ? ""
                : (hasNextToday ? "" : AgendaText.day(next.start()) + " · ") + AgendaText.range(next));
        countdown(view, R.id.widget_now_countdown, current == null ? null : current.end(), "Осталось %s", time);
        countdown(view, R.id.widget_next_countdown, next != null && time.until(next.start(), ChronoUnit.HOURS) < 24
                ? next.start() : null, "Через %s", time);
        view.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 0,
                new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        manager.updateAppWidget(ids, view);
    }

    private static void countdown(RemoteViews view, int id, Instant target, String format, Instant now) {
        view.setViewVisibility(id, target == null ? View.GONE : View.VISIBLE);
        if (target == null) return;
        long base = SystemClock.elapsedRealtime() + target.toEpochMilli() - now.toEpochMilli();
        view.setChronometer(id, base, format, true);
        view.setChronometerCountDown(id, true);
    }
}
