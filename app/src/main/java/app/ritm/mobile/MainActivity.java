package app.ritm.mobile;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.ActivityNotFoundException;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.InputStream;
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
    private static final int PICK_SCHEDULE = 42;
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
    private Instant pageTime;
    private LocalDate cacheStart;
    private LocalDate cacheEnd;
    private List<Event> cachedEvents;
    private List<Event> upcoming;
    private DayPager pager;
    private LinearLayout fixedHeader;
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
        LinearLayout root = column();
        root.setBackgroundColor(getColor(R.color.ritm_background));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        fixedHeader = column();
        fixedHeader.setPadding(dp(16), dp(12), dp(16), dp(4));
        root.addView(fixedHeader, new LinearLayout.LayoutParams(-1, -2));
        pager = new DayPager(this, this::createPage, offset -> {
            lastToday = today();
            selectedDay = selectedDay.plusDays(offset);
            renderHeader();
        });
        root.addView(pager, new LinearLayout.LayoutParams(-1, 0, 1));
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

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_SCHEDULE || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri file = data.getData();
        new Thread(() -> {
            try (InputStream input = getContentResolver().openInputStream(file)) {
                if (input == null) throw new IOException("Missing config stream");
                ScheduleConfig config = ScheduleConfig.read(input, today());
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) previewConfig(config);
                });
            } catch (IllegalArgumentException error) {
                runOnUiThread(() -> showConfigError(error.getMessage()));
            } catch (IOException | SecurityException error) {
                runOnUiThread(() -> showConfigError("Не удалось открыть выбранный файл."));
            }
        }, "ritm-config-import").start();
    }

    private void render(boolean preserveScroll) {
        if (pager.deferRefresh(() -> render(preserveScroll))) return;
        pageTime = Instant.now();
        LocalDate currentDay = pageTime.atZone(Event.NSU_ZONE).toLocalDate();
        if (selectedDay.equals(lastToday)) selectedDay = currentDay;
        lastToday = currentDay;
        cacheStart = null;
        upcoming = null;
        renderHeader();
        pager.reset(preserveScroll);
    }

    private void renderHeader() {
        fixedHeader.removeAllViews();
        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        String group = store.group();
        ScheduleConfig.Profile profile = store.activeProfile();
        LinearLayout identity = column();
        TextView heading = title("Расписание", 29, getColor(R.color.ritm_text));
        heading.setLetterSpacing(-0.035f);
        heading.setAccessibilityHeading(true);
        identity.addView(heading);
        if (profile != null) {
            identity.addView(label(profile.name(), 13, getColor(R.color.ritm_muted)));
        } else if (!group.isEmpty()) {
            identity.addView(label("НГУ · группа " + group, 13, getColor(R.color.ritm_muted)));
        }
        header.addView(identity, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(action("Настройки", false, ignored -> settings()));
        fixedHeader.addView(header);
        gap(fixedHeader, 8);
        calendar(fixedHeader, selectedDay, today(), selectedDay.equals(today()));
    }

    private ScrollView createPage(int offset) {
        LocalDate dateOnPage = selectedDay.plusDays(offset);
        Instant now = pageTime;
        LocalDate currentDay = now.atZone(Event.NSU_ZONE).toLocalDate();
        if (cacheStart == null || dateOnPage.isBefore(cacheStart) || !dateOnPage.isBefore(cacheEnd)) {
            cacheStart = dateOnPage.minusDays(7);
            cacheEnd = dateOnPage.plusDays(8);
            cachedEvents = store.schedule(startOf(cacheStart), startOf(cacheEnd));
        }
        Instant start = startOf(dateOnPage);
        Instant end = startOf(dateOnPage.plusDays(1));
        List<Event> day = cachedEvents.stream().filter(event -> event.end().isAfter(start)
                && event.start().isBefore(end)).collect(java.util.stream.Collectors.toList());
        boolean showingToday = dateOnPage.equals(currentDay);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(getColor(R.color.ritm_background));
        LinearLayout agenda = column();
        agenda.setPadding(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(agenda);

        String group = store.group();
        ScheduleConfig.Profile profile = store.activeProfile();

        if (showingToday) {
            if (upcoming == null) upcoming = store.schedule(start, now.plus(180, ChronoUnit.DAYS));
            showNowNext(agenda, Event.at(upcoming, now), now);
        }

        LinearLayout section = row();
        section.setGravity(Gravity.CENTER_VERTICAL);
        TextView sectionTitle = title("План дня", 20, getColor(R.color.ritm_text));
        sectionTitle.setAccessibilityHeading(true);
        section.addView(sectionTitle, new LinearLayout.LayoutParams(0, -2, 1));
        TextView update = action(profile != null ? "Режим" : group.isEmpty() ? "Подключить НГУ" : syncing ? "Загрузка…" : "Обновить",
                false, ignored -> {
                    if (profile != null) chooseProfile();
                    else if (store.group().isEmpty()) editGroup();
                    else sync(true);
                });
        update.setEnabled(profile != null || !syncing);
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
        var windows = ScheduleWindows.visibleGaps(day).iterator();
        ScheduleWindows.Window window = windows.hasNext() ? windows.next() : null;
        for (Event event : day) {
            if (window != null && !window.end().isAfter(event.start())) {
                agenda.addView(window.classWindow() ? windowRow(window) : personalGap(window));
                if (window.classWindow()) gap(agenda, 8);
                window = windows.hasNext() ? windows.next() : null;
            }
            boolean overlaps = day.stream().anyMatch(other -> other != event
                    && other.start().isBefore(event.end()) && event.start().isBefore(other.end()));
            agenda.addView(eventRow(event, overlaps, now));
            gap(agenda, 8);
        }
        return scroll;
    }

    private void calendar(LinearLayout agenda, LocalDate dateOnPage, LocalDate currentDay, boolean showingToday) {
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
        String caption = (showingToday ? "Сегодня · " : "") + CALENDAR_DAY.format(dateOnPage);
        TextView date = action(caption, false, ignored -> pickDay(dateOnPage, this::select));
        date.setTextColor(showingToday ? accent : text);
        date.setTextSize(15);
        date.setContentDescription(caption + ", выбрать дату");
        dates.addView(date, new LinearLayout.LayoutParams(0, dp(48), 1));
        dates.addView(forward, new LinearLayout.LayoutParams(dp(48), dp(48)));
        panel.addView(dates);

        LocalDate monday = dateOnPage.minusDays(dateOnPage.getDayOfWeek().getValue() - 1L);
        LinearLayout week = row();
        for (int offset = 0; offset < 7; offset++) {
            LocalDate day = monday.plusDays(offset);
            boolean selected = day.equals(dateOnPage);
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
        LinearLayout status = row();
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(dp(12), 0, dp(4), 0);
        ScheduleConfig config = store.scheduleConfig();
        LocalDate anchor = config == null || config.oddMonday() == null
                ? LocalDate.of(2026, 12, 21) : config.oddMonday();
        boolean odd = Math.floorMod(ChronoUnit.WEEKS.between(anchor, monday), 2) == 0;
        status.addView(title(odd ? "Нечётная неделя" : "Чётная неделя", 13, getColor(R.color.ritm_muted)),
                new LinearLayout.LayoutParams(0, -2, 1));
        TextView returnToday = action("К сегодня", false, ignored -> select(today()));
        returnToday.setEnabled(!showingToday);
        returnToday.setTextColor(accent);
        returnToday.setVisibility(showingToday ? View.INVISIBLE : View.VISIBLE);
        status.addView(returnToday);
        panel.addView(status);
        agenda.addView(panel);
    }

    private void showNowNext(LinearLayout agenda, Event.NowNext selection, Instant now) {
        Event current = selection.now();
        Event next = selection.next();
        if (current == null && (next == null || !AgendaText.sameDay(now, next.start()))) return;

        LinearLayout overview = column();
        overview.setPadding(dp(16), dp(14), dp(16), dp(14));
        overview.setBackground(background(getColor(R.color.ritm_panel), 20));
        int text = getColor(R.color.ritm_text);
        int muted = getColor(R.color.ritm_muted);
        int accent = current == null ? getColor(R.color.ritm_accent) : AgendaColors.event(this, current);
        overview.addView(title("Сейчас", 13, AgendaColors.readable(this, accent, R.color.ritm_panel)));
        overview.addView(title(current == null ? "Свободно" : LessonKind.title(current), 20, text));
        if (current != null) {
            long remaining = Math.max(1, (Duration.between(now, current.end()).getSeconds() + 59) / 60);
            overview.addView(label(AgendaText.range(current) + " · осталось " + remaining + " мин"
                    + (selection.concurrent() > 1 ? " · пересечение" : ""), 13, muted));
            if (!AgendaText.details(current).isEmpty()) overview.addView(label(AgendaText.details(current), 13, muted));
        } else {
            overview.addView(label("До " + AgendaText.clock(next.start()), 13, muted));
        }
        if (next != null) {
            gap(overview, 10);
            String nextDate = AgendaText.sameDay(now, next.start()) ? ""
                    : CALENDAR_DAY.format(next.start().atZone(Event.NSU_ZONE)) + " · ";
            overview.addView(title("Дальше · " + nextDate + AgendaText.clock(next.start()), 13, muted));
            overview.addView(label(LessonKind.title(next), 15, text));
            if (!AgendaText.details(next).isEmpty()) overview.addView(label(AgendaText.details(next), 13, muted));
        }
        agenda.addView(overview);
        gap(agenda, 12);
    }

    private View eventRow(Event event, boolean overlaps, Instant now) {
        boolean active = !event.start().isAfter(now) && event.end().isAfter(now);
        int accent = AgendaColors.event(this, event);
        String category = AgendaColors.label(event);
        int muted = getColor(R.color.ritm_muted);
        int text = getColor(R.color.ritm_text);
        LinearLayout card = scheduleCard(event.start(), event.end(), accent, active);
        LinearLayout detail = column();
        detail.addView(title(category + (active ? " · идёт сейчас" : ""), 12,
                AgendaColors.readable(this, accent, R.color.ritm_surface)));
        detail.addView(title(LessonKind.title(event), 17, text));
        String detailText = AgendaText.details(event);
        if (overlaps) detailText += detailText.isEmpty() ? "Пересечение" : " · пересечение";
        if (!detailText.isEmpty()) detail.addView(label(detailText, 13, muted));
        card.addView(detail, new LinearLayout.LayoutParams(0, -2, 1));
        card.setFocusable(true);
        card.setOnClickListener(ignored -> {
            if (event.university() || event.fromConfig()) {
                showEvent(event);
            } else {
                edit(store.personalEvent(event.id()));
            }
        });
        return card;
    }

    private void showEvent(Event event) {
        String details = AgendaText.details(event);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(LessonKind.title(event))
                .setMessage(AgendaColors.label(event) + " · " + AgendaText.range(event)
                        + (details.isEmpty() ? "" : "\n" + details))
                .setNegativeButton("Закрыть", null);
        if (event.fromConfig()) {
            dialog.setPositiveButton("Редактировать", (ignored, button) -> editConfigEvent(event));
        }
        dialog.show();
    }

    private record ConfigTarget(String profileId, ConfigEdits.Target target, Event seriesTemplate) {}

    private void editConfigEvent(Event event) {
        ScheduleConfig.Profile profile = store.activeProfile();
        if (profile == null) return;
        ConfigEdits.Target target = ConfigEdits.Target.at(event);
        Runnable one = () -> new TaskEditor(event, event.start(), event.end(),
                new ConfigTarget(profile.id(), target, null)).show();
        if (!event.weekly()) {
            one.run();
            return;
        }
        Event template = profile.events().stream().filter(item -> item.id().equals(target.templateId()))
                .findFirst().orElse(null);
        Event effective = template == null ? null : store.configEdits(profile.id()).effective(template);
        if (effective == null) return;
        new AlertDialog.Builder(this).setTitle("Что изменить?")
                .setItems(new String[]{"Только этот блок", "Всю серию"}, (dialog, option) -> {
                    if (option == 0) one.run();
                    else new TaskEditor(event, event.start(), event.end(),
                            new ConfigTarget(profile.id(), target.series(), effective)).show();
                }).setNegativeButton("Отмена", null).show();
    }

    private LinearLayout scheduleCard(Instant start, Instant end, int accent, boolean active) {
        LinearLayout card = row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(dp(88));
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setBackground(touchBackground(getColor(R.color.ritm_surface),
                active ? accent : Color.TRANSPARENT, 16));
        View stripe = new View(this);
        stripe.setBackground(background(accent, 2));
        card.addView(stripe, new LinearLayout.LayoutParams(dp(3), dp(38)));
        LinearLayout times = column();
        times.setPadding(dp(10), 0, 0, 0);
        times.addView(title(AgendaText.clock(start), 15, getColor(R.color.ritm_text)));
        times.addView(label(AgendaText.clock(end), 13, getColor(R.color.ritm_muted)));
        card.addView(times, new LinearLayout.LayoutParams(dp(64), -2));
        return card;
    }

    private View windowRow(ScheduleWindows.Window window) {
        LinearLayout card = scheduleCard(window.start(), window.end(), getColor(R.color.ritm_line), false);
        card.addView(title("Окно в расписании", 17, getColor(R.color.ritm_muted)),
                new LinearLayout.LayoutParams(0, -2, 1));
        card.setFocusable(true);
        card.setOnClickListener(ignored -> new TaskEditor(null, window.start(),
                window.start().plus(30, ChronoUnit.MINUTES)).show());
        return card;
    }

    private View personalGap(ScheduleWindows.Window window) {
        long minutes = Duration.between(window.start(), window.end()).toMinutes();
        return action("Свободно · " + minutes + " мин", false, ignored ->
                new TaskEditor(null, window.start(),
                        window.start().plus(Math.min(minutes, 30), ChronoUnit.MINUTES)).show());
    }

    private void select(LocalDate day) {
        if (pager.deferRefresh(() -> select(day))) return;
        lastToday = today();
        selectedDay = day;
        render(false);
    }

    private void stepDay(int offset) {
        pager.step(offset);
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
                        : "Включить напоминания о парах", system, alarm, "Группа НГУ",
                        "Импорт расписания", "Режим расписания"},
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
                        case 4 -> pickScheduleConfig();
                        case 5 -> chooseProfile();
                    }
                }).show();
    }

    private void pickScheduleConfig() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("*/*");
        try {
            startActivityForResult(pick, PICK_SCHEDULE);
        } catch (ActivityNotFoundException error) {
            showConfigError("На устройстве недоступен выбор файлов.");
        }
    }

    private void previewConfig(ScheduleConfig config) {
        int[] selected = {0};
        String[] options = config.profiles().stream()
                .map(profile -> profile.name() + " · блоков: " + profile.events().size())
                .toArray(String[]::new);
        boolean replaces = store.scheduleConfig() != null;
        new AlertDialog.Builder(this)
                .setTitle((replaces ? "Заменить конфиг · " : "Импорт · ") + config.name())
                .setSingleChoiceItems(options, 0, (dialog, choice) -> selected[0] = choice)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Импортировать", (dialog, button) -> {
                    ScheduleConfig.Profile profile = config.profiles().get(selected[0]);
                    store.installConfig(config, profile.id());
                    applyProfile(profile);
                    if (!store.group().isEmpty()) {
                        SyncJob.schedule(this);
                        if (store.lastSync() == 0) sync(false);
                    }
                }).show();
    }

    private void chooseProfile() {
        ScheduleConfig config = store.scheduleConfig();
        if (config == null) {
            pickScheduleConfig();
            return;
        }
        ScheduleConfig.Profile current = store.activeProfile();
        String[] options = new String[config.profiles().size() + 1];
        options[0] = "Конфиг выключен";
        int selected = 0;
        for (int index = 0; index < config.profiles().size(); index++) {
            ScheduleConfig.Profile profile = config.profiles().get(index);
            options[index + 1] = profile.name();
            if (profile.equals(current)) selected = index + 1;
        }
        new AlertDialog.Builder(this).setTitle("Режим расписания")
                .setSingleChoiceItems(options, selected, (dialog, choice) -> {
                    ScheduleConfig.Profile profile = choice == 0 ? null : config.profiles().get(choice - 1);
                    store.selectProfile(profile == null ? "" : profile.id());
                    dialog.dismiss();
                    applyProfile(profile);
                }).setNegativeButton("Отмена", null).show();
    }

    private void applyProfile(ScheduleConfig.Profile profile) {
        ScheduleReceiver.refresh(this);
        if (profile != null && profile.events().stream().anyMatch(Event::reminder)) askNotifications();
        LocalDate day = today();
        if (profile != null && profile.events().stream().noneMatch(Event::weekly)) {
            day = profile.events().stream().map(event -> event.start().atZone(Event.NSU_ZONE).toLocalDate())
                    .filter(date -> !date.isBefore(today())).findFirst()
                    .orElse(profile.events().get(0).start().atZone(Event.NSU_ZONE).toLocalDate());
        }
        select(day);
    }

    private void showConfigError(String message) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setTitle("Импорт расписания")
                .setMessage(message).setPositiveButton("Закрыть", null).show();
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
        private final ConfigTarget configTarget;
        private final EditText name = new EditText(MainActivity.this);
        private final EditText place = new EditText(MainActivity.this);
        private final CheckBox weekly = new CheckBox(MainActivity.this);
        private final CheckBox reminder = new CheckBox(MainActivity.this);
        private LocalDate date;
        private LocalTime start;
        private LocalTime end;
        private boolean overnight;

        TaskEditor(Event event, Instant initial, Instant initialEnd) {
            this(event, initial, initialEnd, null);
        }

        TaskEditor(Event event, Instant initial, Instant initialEnd, ConfigTarget configTarget) {
            original = event;
            this.configTarget = configTarget;
            ZonedDateTime from = (event == null ? initial : event.start()).atZone(Event.NSU_ZONE);
            ZonedDateTime until = (event == null ? initialEnd : event.end()).atZone(Event.NSU_ZONE);
            date = from.toLocalDate();
            start = from.toLocalTime();
            end = until.toLocalTime();
            overnight = !until.toLocalDate().equals(date);
        }

        void show() {
            Dialog dialog = new Dialog(MainActivity.this);
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            LinearLayout sheet = column();
            sheet.setBackground(background(getColor(R.color.ritm_background), 24));
            sheet.setPadding(dp(16), dp(12), dp(16), dp(12));
            sheet.setFocusableInTouchMode(true);

            LinearLayout header = row();
            header.setGravity(Gravity.CENTER_VERTICAL);
            boolean series = configTarget != null ? configTarget.seriesTemplate() != null
                    : original != null && original.weekly();
            String heading = original == null ? "Новая задача" : series ? "Редактировать серию" : "Редактировать задачу";
            TextView sheetTitle = title(heading, 23, getColor(R.color.ritm_text));
            sheetTitle.setAccessibilityHeading(true);
            header.addView(sheetTitle, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(action("Отмена", false, view -> dialog.dismiss()));
            sheet.addView(header);

            LinearLayout form = column();
            form.setPadding(dp(0), dp(8), dp(0), dp(8));
            if (original != null) {
                name.setText(original.title());
                place.setText(original.place());
            }
            form.addView(textField("Название", "Например, подготовка к зачёту", name));
            gap(form, 12);
            form.addView(textField("Место или заметка", "По желанию", place));
            gap(form, 20);
            TextView day = fieldAction(DATE.format(date), view -> pickDay(date, chosen -> {
                date = chosen;
                ((TextView) view).setText(DATE.format(date));
                view.setContentDescription("Дата, " + DATE.format(date));
            }));
            form.addView(field("Дата", day));
            day.setContentDescription("Дата, " + DATE.format(date));
            gap(form, 12);
            LinearLayout times = row();
            TextView startView = fieldAction(TIME.format(start), view -> pickTime(start, chosen -> {
                start = chosen;
                ((TextView) view).setText(TIME.format(start));
                view.setContentDescription("Начало, " + TIME.format(start));
            }));
            startView.setContentDescription("Начало, " + TIME.format(start));
            LinearLayout.LayoutParams startSize = new LinearLayout.LayoutParams(0, -2, 1);
            startSize.setMarginEnd(dp(8));
            times.addView(field("Начало", startView), startSize);
            TextView endView = fieldAction(TIME.format(end), view -> pickTime(end, chosen -> {
                end = chosen;
                ((TextView) view).setText(TIME.format(end));
                view.setContentDescription("Конец, " + TIME.format(end));
            }));
            endView.setContentDescription("Конец, " + TIME.format(end));
            times.addView(field("Конец", endView), new LinearLayout.LayoutParams(0, -2, 1));
            form.addView(times);
            gap(form, 12);

            LinearLayout options = column();
            options.setPadding(dp(10), 0, dp(10), 0);
            options.setBackground(background(getColor(R.color.ritm_surface), 16));
            CheckBox nextDay = new CheckBox(MainActivity.this);
            nextDay.setText("Заканчивается на следующий день");
            nextDay.setChecked(overnight);
            nextDay.setOnCheckedChangeListener((button, checked) -> overnight = checked);
            weekly.setText("Повторять каждую неделю");
            weekly.setChecked(original != null && original.weekly());
            reminder.setText("Напомнить за 10 минут");
            reminder.setChecked(original == null || original.reminder());
            for (CheckBox option : configTarget == null ? new CheckBox[]{nextDay, weekly, reminder}
                    : new CheckBox[]{nextDay, reminder}) {
                option.setMinHeight(dp(48));
                option.setTextColor(getColor(R.color.ritm_text));
                options.addView(option);
            }
            form.addView(options);
            if (original != null) {
                gap(form, 8);
                form.addView(action("Удалить", false, view -> confirmDeletion(dialog)));
            }
            ScrollView formScroll = new ScrollView(MainActivity.this);
            formScroll.addView(form);
            sheet.addView(formScroll, new LinearLayout.LayoutParams(-1, 0, 1));
            gap(sheet, 8);
            TextView save = action("Сохранить", true, view -> save(dialog));
            sheet.addView(save, new LinearLayout.LayoutParams(-1, dp(52)));
            dialog.setContentView(sheet);
            Window window = dialog.getWindow();
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setGravity(Gravity.BOTTOM);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            sheet.requestFocus();
            dialog.show();
            var metrics = getWindowManager().getCurrentWindowMetrics();
            var insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int height = metrics.getBounds().height() - insets.top - insets.bottom;
            window.setLayout(Math.min(metrics.getBounds().width() - insets.left - insets.right, dp(540)),
                    Math.min(height - dp(12), dp(600)));
        }

        private LinearLayout textField(String title, String hint, EditText input) {
            input.setId(View.generateViewId());
            input.setHint(hint);
            input.setSingleLine(true);
            input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            input.setTextColor(getColor(R.color.ritm_text));
            input.setHintTextColor(getColor(R.color.ritm_muted));
            input.setTextSize(16);
            input.setMinHeight(dp(50));
            input.setPadding(dp(12), dp(6), dp(12), dp(6));
            GradientDrawable focused = background(getColor(R.color.ritm_surface), 12);
            focused.setStroke(dp(1), getColor(R.color.ritm_accent));
            StateListDrawable fieldBackground = new StateListDrawable();
            fieldBackground.addState(new int[]{android.R.attr.state_focused}, focused);
            fieldBackground.addState(new int[0], background(getColor(R.color.ritm_surface), 12));
            input.setBackground(fieldBackground);
            return field(title, input);
        }

        private LinearLayout field(String caption, View input) {
            LinearLayout wrapper = column();
            TextView captionView = title(caption, 13, getColor(R.color.ritm_muted));
            if (input.getId() != View.NO_ID) captionView.setLabelFor(input.getId());
            wrapper.addView(captionView);
            gap(wrapper, 4);
            wrapper.addView(input, new LinearLayout.LayoutParams(-1, -2));
            return wrapper;
        }

        private TextView fieldAction(String value, View.OnClickListener listener) {
            TextView view = action(value, false, listener);
            view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            view.setPadding(dp(12), dp(6), dp(12), dp(6));
            view.setTextSize(17);
            view.setBackground(touchBackground(getColor(R.color.ritm_surface), Color.TRANSPARENT, 12));
            return view;
        }

        private void save(Dialog dialog) {
            String caption = name.getText().toString().trim();
            if (caption.isEmpty()) {
                name.setError("Укажи название");
                name.requestFocus();
                return;
            }
            Instant from = date.atTime(start).atZone(Event.NSU_ZONE).toInstant();
            Instant until = date.plusDays(overnight ? 1 : 0).atTime(end).atZone(Event.NSU_ZONE).toInstant();
            if (!until.isAfter(from) || Duration.between(from, until).toHours() >= 24) {
                Toast.makeText(MainActivity.this, "Укажи время окончания в пределах 24 часов",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            String location = place.getText().toString().trim();
            if (configTarget == null) {
                String id = original == null ? UUID.randomUUID().toString() : original.id();
                store.save(new Event(id, caption, location, from, until, false, reminder.isChecked(), weekly.isChecked()));
            } else {
                Event template = configTarget.seriesTemplate();
                Duration offset = template == null ? Duration.ZERO : Duration.between(template.start(), original.start());
                Event replacement = original.revised(original.id(), caption, location, original.teacher(),
                        from.minus(offset), until.minus(offset), reminder.isChecked(), template != null);
                store.editConfigEvent(configTarget.profileId(), configTarget.target(), replacement);
            }
            dialog.dismiss();
            if (reminder.isChecked()) askNotifications();
            ScheduleReceiver.refresh(MainActivity.this);
            select(date);
        }

        private void confirmDeletion(Dialog editor) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle((configTarget == null ? original.weekly() : configTarget.seriesTemplate() != null)
                            ? "Удалить всю серию?" : "Удалить задачу?")
                    .setNegativeButton("Отмена", null).setPositiveButton("Удалить", (dialog, choice) -> {
                        if (configTarget == null) store.delete(original.id());
                        else store.editConfigEvent(configTarget.profileId(), configTarget.target(), null);
                        editor.dismiss();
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
    private static Instant startOf(LocalDate date) { return date.atStartOfDay(Event.NSU_ZONE).toInstant(); }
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
