package app.ritm.mobile;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;

public final class ScheduleReceiver extends BroadcastReceiver {
    private static final String REMINDER = "app.ritm.mobile.REMINDER";
    private static final String WIDGET = "app.ritm.mobile.WIDGET";
    private static final String CHANNEL = "event_reminders";
    private static final int NOTICE_MINUTES = 10;

    @Override public void onReceive(Context context, Intent intent) {
        Instant now = Instant.now();
        ScheduleStore store = new ScheduleStore(context);
        if (REMINDER.equals(intent.getAction()) && allowed(context)) {
            long expected = intent.getLongExtra("time", 0);
            for (Event event : store.schedule(now, now.plus(1, ChronoUnit.DAYS))) {
                if (scheduled(event, store) && event.start().isAfter(now)
                        && reminderTime(event).toEpochMilli() == expected) {
                    notify(context, event);
                }
            }
        }
        refresh(context);
        SyncJob.schedule(context);
    }

    static void refresh(Context context) {
        Instant now = Instant.now();
        ScheduleStore store = new ScheduleStore(context);
        List<Event> events = store.schedule(now, now.plus(180, ChronoUnit.DAYS));
        int[] ids = AppWidgetManager.getInstance(context)
                .getAppWidgetIds(new ComponentName(context, RitmWidget.class));
        Instant nextBoundary = null;
        if (ids.length > 0) {
            RitmWidget.render(context, ids, events, now);
            Instant midnight = now.atZone(Event.NSU_ZONE).toLocalDate().plusDays(1)
                    .atStartOfDay(Event.NSU_ZONE).toInstant();
            nextBoundary = Stream.concat(Stream.of(midnight),
                            events.stream().flatMap(event -> Stream.of(event.start(), event.end())))
                    .filter(time -> time.isAfter(now)).min(Instant::compareTo).orElse(midnight);
        }
        setAlarm(context, WIDGET, nextBoundary);
        Instant nextReminder = allowed(context) ? events.stream().filter(event -> scheduled(event, store))
                .map(ScheduleReceiver::reminderTime).filter(time -> time.isAfter(now))
                .min(Instant::compareTo).orElse(null) : null;
        setAlarm(context, REMINDER, nextReminder);
    }

    static boolean allowed(Context context) {
        return context.getSystemService(NotificationManager.class).areNotificationsEnabled()
                && (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED);
    }

    static boolean exactAvailable(Context context) {
        return Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    private static boolean scheduled(Event event, ScheduleStore store) {
        return event.reminder() && (!event.university() || store.universityReminders());
    }

    private static Instant reminderTime(Event event) {
        return event.start().minus(NOTICE_MINUTES, ChronoUnit.MINUTES);
    }

    private static void setAlarm(Context context, String action, Instant time) {
        AlarmManager alarms = context.getSystemService(AlarmManager.class);
        long timestamp = time == null ? 0 : time.toEpochMilli();
        PendingIntent operation = PendingIntent.getBroadcast(context, 0,
                new Intent(context, ScheduleReceiver.class).setAction(action).putExtra("time", timestamp),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (time == null) {
            alarms.cancel(operation);
            return;
        }
        if (exactAvailable(context)) {
            try {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timestamp, operation);
                return;
            } catch (SecurityException ignored) {
                // The exact-alarm permission can be revoked while the timer is being scheduled.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timestamp, operation);
    }

    private static void notify(Context context, Event event) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "Напоминания о расписании",
                NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String details = AgendaText.range(event) + (event.place().trim().isEmpty() ? "" : " · " + event.place());
        Notification notice = new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_ritm).setContentTitle(event.title()).setContentText(details)
                .setContentIntent(open).setAutoCancel(true).build();
        manager.notify(event.id() + ":" + event.start(), 1, notice);
    }
}
