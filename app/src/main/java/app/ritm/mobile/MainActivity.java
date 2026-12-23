package app.ritm.mobile;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
import android.widget.Button;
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
import java.util.Locale;
import java.util.UUID;

public final class MainActivity extends Activity {
    private static final Locale RU = Locale.forLanguageTag("ru-RU");
    private static final DateTimeFormatter CALENDAR_DAY = DateTimeFormatter.ofPattern("d MMMM", RU);
    private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EE", RU);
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
    private LocalDate lastToday;
    private LinearLayout root;
    private LinearLayout agenda;
    private ScrollView scroll;
    private boolean syncing;
    private boolean syncFailed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new ScheduleStore(this);
        selectedDay = state == null ? today() : LocalDate.parse(state.getString("day", today().toString()));
        lastToday = today();
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        root = column();
        root.setBackgroundColor(getColor(R.color.ritm_background));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        scroll = new DayScrollView(this, offset -> stepDay(offset));
        scroll.setFillViewport(true);
        agenda = column();
        agenda.setPadding(dp(16), dp(16), dp(16), dp(16));
        scroll.addView(agenda);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout bottom = row();
        bottom.setPadding(dp(16), dp(8), dp(16), dp(12));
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
        LocalDate currentDay = now.atZone(Event.NSU_ZONE).toLocalDate();
        if (selectedDay.equals(lastToday)) selectedDay = currentDay;
        lastToday = currentDay;
        Instant start = selectedDay.atStartOfDay(Event.NSU_ZONE).toInstant();
        Instant end = selectedDay.plusDays(1).atStartOfDay(Event.NSU_ZONE).toInstant();
        List<Event> day = store.schedule(start, end);
        boolean showingToday = selectedDay.equals(currentDay);

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        String group = store.group();
        LinearLayout identity = column();
        TextView heading = title("Расписание", 29, getColor(R.color.ritm_text));
        heading.setLetterSpacing(-0.035f);
        heading.setAccessibilityHeading(true);
        identity.addView(heading);
        if (!group.isEmpty()) identity.addView(label("НГУ · группа " + group, 13, getColor(R.color.ritm_muted)));
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action("Настройки", false, ignored -> settings()));
        agenda.addView(header);
        gap(agenda, 16);
        calendar(currentDay, showingToday);
        gap(agenda, 16);

        if (showingToday) showNowNext(Event.at(store.schedule(start, now.plus(180, ChronoUnit.DAYS)), now), now);

        LinearLayout section = row();
        section.setGravity(Gravity.CENTER_VERTICAL);
        TextView sectionTitle = title("План дня", 20, getColor(R.color.ritm_text));
        sectionTitle.setAccessibilityHeading(true);
        section.addView(sectionTitle, new LinearLayout.LayoutParams(0, -2, 1));
        TextView update = action(group.isEmpty() ? "Подключить НГУ" : syncing ? "Загрузка…" : "Обновить",
                false, ignored -> {
                    if (store.group().isEmpty()) editGroup();
                    else sync(true);
                });
        update.setEnabled(!syncing);
        section.addView(update);
        agenda.addView(section);
        if (syncFailed) {
            agenda.addView(label(store.lastSync() > 0 ? "НГУ недоступен. Показаны сохранённые пары."
                    : "Не удалось загрузить пары НГУ.", 13, getColor(R.color.ritm_muted)));
        } else if (store.lastSync() > 0) {
            Instant updated = Instant.ofEpochMilli(store.lastSync());
            String date = AgendaText.sameDay(now, updated) ? "" : CALENDAR_DAY.format(updated.atZone(Event.NSU_ZONE)) + " · ";
            agenda.addView(label("Обновлено " + date + AgendaText.clock(updated), 12, getColor(R.color.ritm_muted)));
        }
        gap(agenda, 8);

        if (day.isEmpty()) {
            TextView empty = label("На этот день событий нет", 15, getColor(R.color.ritm_muted));
            empty.setPadding(dp(16), dp(16), dp(16), dp(16));
            empty.setBackground(background(getColor(R.color.ritm_surface), 16));
            agenda.addView(empty);
        }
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
            agenda.addView(eventRow(event, overlaps, now));
            gap(agenda, 8);
            if (previous == null || event.end().isAfter(previous.end())) previous = event;
        }
        scroll.post(() -> scroll.scrollTo(0, scrollY));
    }

    private void calendar(LocalDate currentDay, boolean showingToday) {
        int text = getColor(R.color.ritm_text);
        int accent = getColor(R.color.ritm_accent);
        LinearLayout panel = column();
        panel.setBackground(background(getColor(R.color.ritm_surface), 20));
        panel.setPadding(dp(4), dp(4), dp(4), dp(8));

        LinearLayout dates = row();
        dates.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = action("‹", false, ignored -> stepDay(-1));
        TextView forward = action("›", false, ignored -> stepDay(1));
        back.setTextSize(25);
        forward.setTextSize(25);
        back.setContentDescription("Предыдущий день");
        forward.setContentDescription("Следующий день");
        dates.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        String caption = (showingToday ? "Сегодня · " : "") + CALENDAR_DAY.format(selectedDay);
        TextView date = action(caption, false, ignored -> pickDay(selectedDay, this::select));
        date.setTextColor(showingToday ? accent : text);
        date.setTextSize(15);
        date.setContentDescription(caption + ", выбрать дату");
        dates.addView(date, new LinearLayout.LayoutParams(0, dp(48), 1));
        dates.addView(forward, new LinearLayout.LayoutParams(dp(48), dp(48)));
        panel.addView(dates);

        LocalDate monday = selectedDay.minusDays(selectedDay.getDayOfWeek().getValue() - 1L);
        LinearLayout week = row();
        for (int offset = 0; offset < 7; offset++) {
            LocalDate day = monday.plusDays(offset);
            boolean selected = day.equals(selectedDay);
            boolean isToday = day.equals(currentDay);
            TextView cell = action(WEEKDAY.format(day) + "\n" + day.getDayOfMonth(), selected, ignored -> select(day));
            cell.setPadding(0, dp(4), 0, dp(4));
            cell.setTextColor(selected ? getColor(R.color.ritm_on_accent) : isToday ? accent : text);
            if (isToday && !selected) cell.setBackground(touchBackground(Color.TRANSPARENT, accent, 12));
            cell.setSelected(selected);
            cell.setContentDescription(AgendaText.day(day.atStartOfDay(Event.NSU_ZONE).toInstant())
                    + (isToday ? ", сегодня" : "") + (selected ? ", выбрано" : ""));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, dp(58), 1);
            size.setMargins(dp(1), 0, dp(1), 0);
            week.addView(cell, size);
        }
        panel.addView(week);
        if (!showingToday) {
            TextView returnToday = action("К сегодняшнему дню", false, ignored -> select(today()));
            returnToday.setTextColor(accent);
            panel.addView(returnToday, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        agenda.addView(panel);
    }

    private void showNowNext(Event.NowNext selection, Instant now) {
        Event current = selection.now();
        Event next = selection.next();
        if (current == null && (next == null || !AgendaText.sameDay(now, next.start()))) return;

        LinearLayout overview = column();
        overview.setPadding(dp(16), dp(14), dp(16), dp(14));
        overview.setBackground(background(getColor(R.color.ritm_panel), 20));
        int text = getColor(R.color.ritm_text);
        int muted = getColor(R.color.ritm_muted);
        int accent = current == null ? getColor(R.color.ritm_accent) : AgendaColors.lesson(this, LessonKind.of(current));
        overview.addView(title("Сейчас", 13, accent));
        overview.addView(title(current == null ? "Свободно" : LessonKind.title(current), 20, text));
        if (current != null) {
            long remaining = Math.max(1, (Duration.between(now, current.end()).getSeconds() + 59) / 60);
            overview.addView(label(AgendaText.range(current) + " · осталось " + remaining + " мин"
                    + (selection.concurrent() > 1 ? " · пересечение" : ""), 13, muted));
        } else {
            overview.addView(label("До " + AgendaText.clock(next.start()), 13, muted));
        }
        if (next != null) {
            gap(overview, 10);
            String nextDate = AgendaText.sameDay(now, next.start()) ? ""
                    : CALENDAR_DAY.format(next.start().atZone(Event.NSU_ZONE)) + " · ";
            overview.addView(title("Дальше · " + nextDate + AgendaText.clock(next.start()), 13, muted));
            overview.addView(label(LessonKind.title(next), 15, text));
        }
        agenda.addView(overview);
        gap(agenda, 12);
    }

    private View eventRow(Event event, boolean overlaps, Instant now) {
        LinearLayout card = row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        LessonKind kind = LessonKind.of(event);
        boolean active = !event.start().isAfter(now) && event.end().isAfter(now);
        int accent = AgendaColors.lesson(this, kind);
        int muted = getColor(R.color.ritm_muted);
        int text = getColor(R.color.ritm_text);
        card.setBackground(touchBackground(getColor(R.color.ritm_surface),
                active ? accent : Color.TRANSPARENT, 16));
        View stripe = new View(this);
        stripe.setBackground(background(accent, 2));
        card.addView(stripe, new LinearLayout.LayoutParams(dp(3), dp(38)));

        LinearLayout times = column();
        times.setPadding(dp(10), 0, 0, 0);
        times.addView(title(AgendaText.clock(event.start()), 15, text));
        times.addView(label(AgendaText.clock(event.end()), 13, muted));
        card.addView(times, new LinearLayout.LayoutParams(dp(64), -2));
        LinearLayout detail = column();
        detail.addView(title(kind.label + (active ? " · идёт сейчас" : ""), 12, accent));
        detail.addView(title(LessonKind.title(event), 17, text));
        String detailText = event.place().trim();
        if (overlaps) detailText += detailText.isEmpty() ? "Пересечение" : " · пересечение";
        if (!detailText.isEmpty()) detail.addView(label(detailText, 13, muted));
        card.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
        card.setFocusable(true);
        card.setOnClickListener(ignored -> {
            if (event.university()) {
                new AlertDialog.Builder(this).setTitle(LessonKind.title(event))
                        .setMessage(kind.label + " · " + AgendaText.range(event)
                                + (event.place().trim().isEmpty() ? "" : "\n" + event.place()))
                        .setPositiveButton("Закрыть", null).show();
            } else {
                edit(store.personalEvent(event.id()));
            }
        });
        return card;
    }

    private void select(LocalDate day) {
        lastToday = today();
        selectedDay = day;
        render(false);
    }

    private void stepDay(int offset) {
        agenda.animate().cancel();
        select(selectedDay.plusDays(offset));
        agenda.setAlpha(1);
        agenda.setTranslationX(0);
        if (ValueAnimator.areAnimatorsEnabled()) {
            agenda.setAlpha(0.7f);
            agenda.setTranslationX(dp(18) * Integer.signum(offset));
            agenda.animate().alpha(1).translationX(0).setDuration(180).start();
        }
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
                        : "Включить напоминания о парах", system, alarm, "Группа НГУ"},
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
        Button view = new Button(this);
        view.setText(value);
        view.setAllCaps(false);
        view.setTextSize(14);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(primary ? getColor(R.color.ritm_on_accent) : getColor(R.color.ritm_text));
        view.setStateListAnimator(null);
        view.setGravity(Gravity.CENTER);
        view.setMinimumWidth(0);
        view.setMinWidth(0);
        view.setMinHeight(dp(48));
        view.setMinimumHeight(dp(48));
        view.setPadding(dp(8), dp(6), dp(8), dp(6));
        view.setBackground(touchBackground(primary ? getColor(R.color.ritm_accent) : Color.TRANSPARENT,
                Color.TRANSPARENT, 12));
        view.setOnClickListener(listener);
        return view;
    }

    private RippleDrawable touchBackground(int color, int outline, int radius) {
        GradientDrawable surface = background(color, radius);
        if (outline != Color.TRANSPARENT) surface.setStroke(dp(1), outline);
        return new RippleDrawable(ColorStateList.valueOf(getColor(R.color.ritm_press)),
                surface, background(Color.WHITE, radius));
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
