package app.ritm.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

public final class MainActivity extends Activity {
    private static final int PAPER = Color.rgb(247, 246, 242);
    private static final int INK = Color.rgb(30, 34, 49);
    private static final int MUTED = Color.rgb(81, 87, 105);
    private static final int NAVY = Color.rgb(37, 43, 80);
    private static final int LAVENDER = Color.rgb(222, 220, 255);
    private static final int WHITE = Color.WHITE;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render(true);
            handler.postDelayed(this, 60000 - Math.floorMod(System.currentTimeMillis(), 60000));
        }
    };
    private ScheduleStore store;
    private LocalDate selectedDay;
    private LinearLayout root;
    private LinearLayout agenda;
    private ScrollView scroll;
    private boolean syncing;
    private boolean syncFailed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new ScheduleStore(this);
        selectedDay = state == null ? today() : LocalDate.parse(state.getString("day", today().toString()));
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        root = column();
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return WindowInsets.CONSUMED;
        });
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        agenda = column();
        agenda.setPadding(dp(20), dp(14), dp(20), dp(16));
        scroll.addView(agenda);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bottom = row();
        bottom.setPadding(dp(20), dp(8), dp(20), dp(14));
        TextView add = action("＋  Добавить задачу", true, ignored -> edit(null));
        bottom.addView(add, new LinearLayout.LayoutParams(-1, dp(52)));
        root.addView(bottom);
        setContentView(root);
    }

    @Override public void onSaveInstanceState(Bundle state) {
        state.putString("day", selectedDay.toString());
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(tick);
        ScheduleReceiver.refresh(this);
        SyncJob.schedule(this);
        if (!store.group().isEmpty()
                && System.currentTimeMillis() - store.lastSync() > Duration.ofMinutes(30).toMillis()) sync(false);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        ScheduleReceiver.refresh(this);
    }

    private void render(boolean preserveScroll) {
        int scrollY = preserveScroll ? scroll.getScrollY() : 0;
        agenda.removeAllViews();
        Instant now = Instant.now();
        Instant start = selectedDay.atStartOfDay(Event.NSU_ZONE).toInstant();
        Instant end = selectedDay.plusDays(1).atStartOfDay(Event.NSU_ZONE).toInstant();
        List<Event> day = store.schedule(start, end);

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title("Ритм", 32, INK), new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action("Настройки", false, ignored -> settings()));
        agenda.addView(header);
        String group = store.group();
        TextView subtitle = label(group.isEmpty() ? "Личное расписание" : "НГУ · группа " + group, 13, MUTED);
        agenda.addView(subtitle);
        gap(agenda, 22);

        LinearLayout dates = row();
        dates.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = action("‹", false, ignored -> select(selectedDay.minusDays(1)));
        back.setContentDescription("Предыдущий день");
        dates.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        String dateTitle = selectedDay.equals(today()) ? "Сегодня" : AgendaText.day(start);
        TextView date = action(dateTitle, false, ignored -> pickDay(selectedDay, this::select));
        date.setGravity(Gravity.CENTER);
        dates.addView(date, new LinearLayout.LayoutParams(0, dp(48), 1));
        TextView forward = action("›", false, ignored -> select(selectedDay.plusDays(1)));
        forward.setContentDescription("Следующий день");
        dates.addView(forward, new LinearLayout.LayoutParams(dp(48), dp(48)));
        agenda.addView(dates, new LinearLayout.LayoutParams(-1, -2));
        weekStrip();
        gap(agenda, 12);

        if (selectedDay.equals(today())) {
            Event.NowNext selection = Event.at(store.schedule(start, now.plus(180, ChronoUnit.DAYS)), now);
            Event current = selection.now();
            Event next = selection.next();
            LinearLayout overview = column();
            overview.setPadding(dp(18), dp(14), dp(18), dp(14));
            overview.setBackground(background(NAVY, 20));
            overview.addView(label("СЕЙЧАС", 11, LAVENDER));
            String currentTitle = current != null ? current.title()
                    : next != null && AgendaText.sameDay(now, next.start()) ? "Свободно" : "На сегодня всё";
            overview.addView(title(currentTitle, 21, WHITE));
            if (current != null) {
                long remaining = Math.max(1, (Duration.between(now, current.end()).getSeconds() + 59) / 60);
                overview.addView(label(AgendaText.range(current) + " · осталось " + remaining + " мин"
                        + (selection.concurrent() > 1 ? " · пересечение" : ""), 13, LAVENDER));
            } else if (next != null && AgendaText.sameDay(now, next.start())) {
                overview.addView(label("До " + AgendaText.clock(next.start()), 13, LAVENDER));
            }
            if (next != null) {
                gap(overview, 14);
                overview.addView(label("ДАЛЬШЕ", 11, LAVENDER));
                overview.addView(title(next.title(), 16, WHITE));
                overview.addView(label((AgendaText.sameDay(now, next.start()) ? "" : AgendaText.day(next.start()) + " · ")
                        + AgendaText.range(next), 13, LAVENDER));
            }
            agenda.addView(overview);
            gap(agenda, 22);
        }

        LinearLayout section = row();
        section.setGravity(Gravity.CENTER_VERTICAL);
        section.addView(title("Расписание", 20, INK), new LinearLayout.LayoutParams(0, -2, 1));
        section.addView(action(group.isEmpty() ? "Подключить НГУ" : syncing ? "Загрузка…" : "Обновить",
                false, ignored -> {
                    if (store.group().isEmpty()) editGroup();
                    else sync(true);
                }));
        agenda.addView(section);
        if (syncFailed || store.lastSync() > 0) {
            String message = syncFailed ? (store.lastSync() > 0 ? "НГУ недоступен. Показаны сохранённые пары."
                    : "Не удалось загрузить пары НГУ.")
                    : "Обновлено: " + AgendaText.day(Instant.ofEpochMilli(store.lastSync()))
                    + ", " + AgendaText.clock(Instant.ofEpochMilli(store.lastSync()));
            agenda.addView(label(message, 12, MUTED));
        }
        gap(agenda, 8);

        if (day.isEmpty()) agenda.addView(label("На этот день событий нет", 15, MUTED));
        Event previous = null;
        for (Event event : day) {
            if (previous != null && previous.end().isBefore(event.start())) {
                Instant freeFrom = previous.end();
                long minutes = Duration.between(freeFrom, event.start()).toMinutes();
                if (minutes > 0) {
                    TextView free = action("Свободно · " + minutes + " мин", false,
                            ignored -> new TaskEditor(null, freeFrom,
                                    freeFrom.plus(Math.min(minutes, 30), ChronoUnit.MINUTES)).show());
                    agenda.addView(free);
                }
            }
            boolean overlaps = day.stream().anyMatch(other -> other != event
                    && other.start().isBefore(event.end()) && event.start().isBefore(other.end()));
            agenda.addView(eventRow(event, overlaps));
            gap(agenda, 8);
            if (previous == null || event.end().isAfter(previous.end())) previous = event;
        }
        scroll.post(() -> scroll.scrollTo(0, scrollY));
    }

    private void weekStrip() {
        LocalDate monday = selectedDay.minusDays(selectedDay.getDayOfWeek().getValue() - 1L);
        DateTimeFormatter weekday = DateTimeFormatter.ofPattern("EE", java.util.Locale.forLanguageTag("ru-RU"));
        LinearLayout week = row();
        for (int offset = 0; offset < 7; offset++) {
            LocalDate day = monday.plusDays(offset);
            TextView cell = action(weekday.format(day) + "\n" + day.getDayOfMonth(),
                    day.equals(selectedDay), ignored -> select(day));
            cell.setContentDescription(AgendaText.day(day.atStartOfDay(Event.NSU_ZONE).toInstant()));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(52), 1);
            size.setMargins(dp(2), 0, dp(2), 0);
            week.addView(cell, size);
        }
        agenda.addView(week);
    }

    private View eventRow(Event event, boolean overlaps) {
        LinearLayout card = row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(13), dp(11), dp(13), dp(11));
        card.setBackground(background(event.university() ? 0xFFE9E9F8 : WHITE, 14));
        TextView time = title(AgendaText.clock(event.start()) + "\n" + AgendaText.clock(event.end()), 13, NAVY);
        card.addView(time, new LinearLayout.LayoutParams(dp(57), -2));
        LinearLayout detail = column();
        detail.addView(title(event.title(), 16, INK));
        String description = event.university() ? "Пара" : "Личное";
        if (!event.place().trim().isEmpty()) description += " · " + event.place();
        if (overlaps) description += " · пересечение";
        detail.addView(label(description, 12, MUTED));
        card.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
        card.setOnClickListener(ignored -> {
            if (event.university()) {
                new AlertDialog.Builder(this).setTitle(event.title())
                        .setMessage(AgendaText.range(event) + (event.place().trim().isEmpty() ? "" : "\n" + event.place()))
                        .setPositiveButton("Закрыть", null).show();
            } else {
                edit(store.personalEvent(event.id()));
            }
        });
        return card;
    }

    private void select(LocalDate day) {
        selectedDay = day;
        render(false);
    }

    private void sync(boolean manual) {
        String group = store.group();
        if (syncing || group.isEmpty()) return;
        syncing = true;
        render(true);
        new Thread(() -> {
            boolean success;
            try {
                store.sync();
                ScheduleReceiver.refresh(getApplicationContext());
                success = true;
            } catch (IOException error) {
                success = false;
            }
            boolean saved = success;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                syncing = false;
                if (!group.equals(store.group())) {
                    render(true);
                    sync(false);
                    return;
                }
                syncFailed = !saved;
                render(true);
                if (manual) Toast.makeText(this, saved ? "Расписание обновлено" : "Не удалось обновить расписание",
                        Toast.LENGTH_SHORT).show();
            });
        }, "ritm-foreground-sync").start();
    }

    private void settings() {
        String alarm = ScheduleReceiver.exactAvailable(this) ? "Точное время включено" : "Разрешить точное время";
        String system = ScheduleReceiver.allowed(this) ? "Настройки уведомлений Android" : "Включить уведомления";
        new AlertDialog.Builder(this).setTitle("Настройки")
                .setItems(new String[]{store.universityReminders() ? "Отключить напоминания о парах"
                        : "Включить напоминания о парах", system, alarm, "Группа НГУ", "Открыть расписание НГУ"},
                        (dialog, option) -> {
                    switch (option) {
                        case 0 -> {
                            store.setUniversityReminders(!store.universityReminders());
                            if (store.universityReminders()) askNotifications();
                            ScheduleReceiver.refresh(this);
                        }
                        case 1 -> {
                            if (!askNotifications()) startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                        }
                        case 2 -> {
                            if (Build.VERSION.SDK_INT >= 31 && !ScheduleReceiver.exactAvailable(this)) {
                                startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:" + getPackageName())));
                            }
                        }
                        case 3 -> editGroup();
                        case 4 -> {
                            String group = store.group();
                            if (group.isEmpty()) editGroup();
                            else startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(NsuCalendar.groupUrl(group, false))));
                        }
                    }
                }).show();
    }

    private void editGroup() {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setHint("Номер группы");
        input.setText(store.group());
        LinearLayout form = column();
        form.setPadding(dp(20), 0, dp(20), 0);
        form.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Группа НГУ").setView(form)
                .setPositiveButton("Подключить", null).setNegativeButton("Отмена", null)
                .setNeutralButton("Отключить", (ignored, option) -> changeGroup("")).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(ignored -> {
            String group = input.getText().toString().trim();
            if (!NsuCalendar.validGroup(group)) {
                input.setError("Введи номер группы");
                return;
            }
            dialog.dismiss();
            changeGroup(group);
        });
    }

    private void changeGroup(String group) {
        store.setGroup(group);
        syncFailed = false;
        ScheduleReceiver.refresh(this);
        SyncJob.schedule(this);
        render(true);
        sync(true);
    }

    private boolean askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            return true;
        }
        return false;
    }

    private void edit(Event event) {
        ZonedDateTime time = ZonedDateTime.now(Event.NSU_ZONE);
        time = selectedDay.equals(today()) ? time.plusHours(1).withMinute(0).withSecond(0).withNano(0)
                : selectedDay.atTime(12, 0).atZone(Event.NSU_ZONE);
        edit(event, time.toInstant());
    }

    private void edit(Event event, Instant initial) {
        new TaskEditor(event, initial, initial.plus(30, ChronoUnit.MINUTES)).show();
    }

    private final class TaskEditor {
        private final Event original;
        private final EditText name = new EditText(MainActivity.this);
        private final EditText place = new EditText(MainActivity.this);
        private final CheckBox weekly = new CheckBox(MainActivity.this);
        private final CheckBox reminder = new CheckBox(MainActivity.this);
        private LocalDate date;
        private LocalTime start;
        private LocalTime end;
        private boolean overnight;

        TaskEditor(Event event, Instant initial, Instant initialEnd) {
            original = event;
            ZonedDateTime from = (event == null ? initial : event.start()).atZone(Event.NSU_ZONE);
            ZonedDateTime until = (event == null ? initialEnd : event.end()).atZone(Event.NSU_ZONE);
            date = from.toLocalDate();
            start = from.toLocalTime();
            end = until.toLocalTime();
            overnight = !until.toLocalDate().equals(date);
        }

        void show() {
            LinearLayout form = column();
            form.setPadding(dp(20), dp(4), dp(20), dp(10));
            name.setHint("Название");
            name.setSingleLine();
            place.setHint("Место или заметка");
            place.setSingleLine();
            if (original != null) {
                name.setText(original.title());
                place.setText(original.place());
            }
            form.addView(name);
            form.addView(place);
            TextView day = action("Дата · " + DATE.format(date), false, view -> pickDay(date, chosen -> {
                date = chosen;
                ((TextView) view).setText("Дата · " + DATE.format(date));
            }));
            form.addView(day);
            LinearLayout times = row();
            TextView startView = action("Начало · " + TIME.format(start), false, view -> pickTime(start, chosen -> {
                start = chosen;
                ((TextView) view).setText("Начало · " + TIME.format(start));
            }));
            times.addView(startView, new LinearLayout.LayoutParams(0, -2, 1));
            times.addView(action("Конец · " + TIME.format(end), false, view -> pickTime(end, chosen -> {
                end = chosen;
                ((TextView) view).setText("Конец · " + TIME.format(end));
            })), new LinearLayout.LayoutParams(0, -2, 1));
            form.addView(times);
            CheckBox nextDay = new CheckBox(MainActivity.this);
            nextDay.setText("Заканчивается на следующий день");
            nextDay.setChecked(overnight);
            nextDay.setOnCheckedChangeListener((button, checked) -> overnight = checked);
            form.addView(nextDay);
            weekly.setText("Повторять каждую неделю");
            weekly.setChecked(original != null && original.weekly());
            reminder.setText("Напомнить за 10 минут");
            reminder.setChecked(original == null || original.reminder());
            form.addView(weekly);
            form.addView(reminder);

            ScrollView formScroll = new ScrollView(MainActivity.this);
            formScroll.addView(form);
            AlertDialog.Builder builder = new AlertDialog.Builder(MainActivity.this)
                    .setTitle(original == null ? "Новая задача" : original.weekly() ? "Вся серия" : "Задача")
                    .setView(formScroll).setPositiveButton("Сохранить", null).setNegativeButton("Отмена", null);
            if (original != null) builder.setNeutralButton("Удалить", (dialog, which) -> confirmDeletion());
            AlertDialog dialog = builder.create();
            dialog.show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String caption = name.getText().toString().trim();
                if (caption.isEmpty()) {
                    name.setError("Укажи название");
                    return;
                }
                Instant from = date.atTime(start).atZone(Event.NSU_ZONE).toInstant();
                Instant until = date.plusDays(overnight ? 1 : 0).atTime(end).atZone(Event.NSU_ZONE).toInstant();
                if (!until.isAfter(from) || Duration.between(from, until).toHours() >= 24) {
                    Toast.makeText(MainActivity.this, "Укажи время окончания в пределах 24 часов",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                String id = original == null ? UUID.randomUUID().toString() : original.id();
                store.save(new Event(id, caption, place.getText().toString().trim(), from, until,
                        false, reminder.isChecked(), weekly.isChecked()));
                dialog.dismiss();
                if (reminder.isChecked()) askNotifications();
                ScheduleReceiver.refresh(MainActivity.this);
                select(date);
            });
        }

        private void confirmDeletion() {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(original.weekly() ? "Удалить всю серию?" : "Удалить задачу?")
                    .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, choice) -> {
                        store.delete(original.id());
                        ScheduleReceiver.refresh(MainActivity.this);
                        render(true);
                    }).show();
        }
    }

    private void pickDay(LocalDate date, java.util.function.Consumer<LocalDate> result) {
        new DatePickerDialog(this, (view, year, month, day) -> result.accept(LocalDate.of(year, month + 1, day)),
                date.getYear(), date.getMonthValue() - 1, date.getDayOfMonth()).show();
    }

    private void pickTime(LocalTime time, java.util.function.Consumer<LocalTime> result) {
        new TimePickerDialog(this, (view, hour, minute) -> result.accept(LocalTime.of(hour, minute)),
                time.getHour(), time.getMinute(), true).show();
    }

    private static LocalDate today() { return LocalDate.now(Event.NSU_ZONE); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout row() { return new LinearLayout(this); }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        return view;
    }

    private TextView title(String value, int size, int color) {
        TextView view = label(value, size, color);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private TextView action(String value, boolean primary, View.OnClickListener listener) {
        TextView view = title(value, 14, primary ? WHITE : NAVY);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(44));
        view.setPadding(dp(8), dp(6), dp(8), dp(6));
        if (primary) view.setBackground(background(NAVY, 14));
        view.setOnClickListener(listener);
        return view;
    }

    private GradientDrawable background(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(this), new LinearLayout.LayoutParams(1, dp(height)));
    }
}
