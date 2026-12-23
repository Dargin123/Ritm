package app.ritm.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

final class ScheduleStore {
    private static final Object LOCK = new Object();
    private static final Object SYNC_LOCK = new Object();
    private static ScheduleConfig cachedConfig;
    private final SharedPreferences preferences;

    ScheduleStore(Context context) {
        preferences = context.getSharedPreferences("schedule", Context.MODE_PRIVATE);
    }

    long lastSync() {
        return preferences.getLong("sync_at", 0);
    }

    String group() {
        return preferences.getString("nsu_group", "");
    }

    void setGroup(String group) {
        synchronized (LOCK) {
            if (group.equals(group())) return;
            preferences.edit().putString("nsu_group", group)
                    .remove("university_calendar").remove("sync_at").apply();
        }
    }

    boolean universityReminders() {
        return preferences.getBoolean("university_reminders", true);
    }

    void setUniversityReminders(boolean enabled) {
        preferences.edit().putBoolean("university_reminders", enabled).apply();
    }

    Event personalEvent(String id) {
        return personal().stream().filter(event -> event.id().equals(id)).findFirst().orElse(null);
    }

    void save(Event event) {
        synchronized (LOCK) {
            List<Event> events = personal();
            events.removeIf(existing -> existing.id().equals(event.id()));
            events.add(event);
            savePersonal(events);
        }
    }

    void delete(String id) {
        synchronized (LOCK) {
            List<Event> events = personal();
            events.removeIf(existing -> existing.id().equals(id));
            savePersonal(events);
        }
    }

    ScheduleConfig scheduleConfig() {
        synchronized (LOCK) {
            String json = preferences.getString("schedule_config", "");
            if (json.isEmpty()) return null;
            LocalDate importedOn = LocalDate.ofEpochDay(preferences.getLong("schedule_config_date", 0));
            if (cachedConfig == null || !cachedConfig.json().equals(json) || !cachedConfig.importedOn().equals(importedOn)) {
                cachedConfig = ScheduleConfig.parse(json, importedOn);
            }
            return cachedConfig;
        }
    }

    ScheduleConfig.Profile activeProfile() {
        synchronized (LOCK) {
            String id = preferences.getString("schedule_config_mode", "");
            if (id.isEmpty()) return null;
            ScheduleConfig config = scheduleConfig();
            return config == null ? null : config.profile(id);
        }
    }

    void installConfig(ScheduleConfig config, String profileId) {
        synchronized (LOCK) {
            ScheduleConfig old = scheduleConfig();
            boolean samePlan = old != null && old.name().equals(config.name());
            if (samePlan) config = ScheduleConfig.parse(config.json(), old.importedOn());
            SharedPreferences.Editor editor = preferences.edit().putString("schedule_config", config.json())
                    .putLong("schedule_config_date", config.importedOn().toEpochDay())
                    .putString("schedule_config_mode", profileId);
            if (!samePlan) editor.remove("schedule_config_edits");
            if (group().isEmpty() && !config.nsuGroup().isEmpty()) editor.putString("nsu_group", config.nsuGroup());
            editor.apply();
            cachedConfig = config;
        }
    }

    void selectProfile(String id) {
        synchronized (LOCK) {
            preferences.edit().putString("schedule_config_mode", id).apply();
        }
    }

    ConfigEdits configEdits(String profileId) {
        synchronized (LOCK) {
            return new ConfigEdits(readEdits().optString(profileId, "{}"));
        }
    }

    void editConfigEvent(String profileId, ConfigEdits.Target target, Event replacement) {
        synchronized (LOCK) {
            JSONObject all = readEdits();
            ConfigEdits edits = new ConfigEdits(all.optString(profileId, "{}"));
            edits.put(target, replacement);
            try {
                all.put(profileId, edits.json());
            } catch (JSONException error) {
                throw new IllegalStateException("Could not save config edits", error);
            }
            preferences.edit().putString("schedule_config_edits", all.toString()).apply();
        }
    }

    private JSONObject readEdits() {
        try {
            return new JSONObject(preferences.getString("schedule_config_edits", "{}"));
        } catch (JSONException error) {
            throw new IllegalStateException("Could not read config edits", error);
        }
    }

    List<Event> schedule(Instant from, Instant until) {
        List<Event> events = new ArrayList<>();
        ScheduleConfig.Profile profile;
        ConfigEdits edits;
        String calendar;
        synchronized (LOCK) {
            profile = activeProfile();
            edits = profile == null ? null : configEdits(profile.id());
            calendar = group().isEmpty() ? "" : preferences.getString("university_calendar", "");
        }
        for (Event event : personal()) events.addAll(event.instances(from, until));
        List<Event> planned = profile == null ? List.of() : edits.events(profile.events(), from, until);
        boolean includeNsu = profile == null || profile.includeNsu();
        if (!calendar.isEmpty() && (includeNsu || planned.stream().anyMatch(Event::university))) {
            List<Event> original = new ArrayList<>();
            if (includeNsu && profile != null) {
                for (Event event : profile.events()) if (event.university()) original.addAll(event.instances(from, until));
            }
            events.addAll(NsuDetails.merge(planned, NsuCalendar.read(calendar, from, until), original, includeNsu));
        } else {
            events.addAll(planned);
        }
        events.sort(Event.ORDER);
        return events;
    }

    void sync() throws IOException {
        synchronized (SYNC_LOCK) {
            String group = group();
            if (group.isEmpty()) return;
            HttpURLConnection connection = (HttpURLConnection) new URL(NsuCalendar.calendarUrl(group))
                    .openConnection();
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(12000);
            connection.setRequestProperty("Accept", "text/calendar, */*;q=0.1");
            try {
                if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + connection.getResponseCode());
                }
                String calendar;
                try (InputStream stream = connection.getInputStream();
                     ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    for (int size; (size = stream.read(buffer)) != -1; ) {
                        if (bytes.size() + size > 1_000_000) throw new IOException("Calendar is too large");
                        bytes.write(buffer, 0, size);
                    }
                    calendar = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                }
                Instant now = Instant.now();
                try {
                    NsuCalendar.read(calendar, now.minus(14, ChronoUnit.DAYS), now.plus(365, ChronoUnit.DAYS));
                } catch (RuntimeException error) {
                    throw new IOException("Unexpected NSU calendar format", error);
                }
                synchronized (LOCK) {
                    if (group.equals(group()) && !preferences.edit().putString("university_calendar", calendar)
                            .putLong("sync_at", now.toEpochMilli()).commit()) {
                        throw new IOException("Could not save schedule");
                    }
                }
            } finally {
                connection.disconnect();
            }
        }
    }

    private List<Event> personal() {
        List<Event> events = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(preferences.getString("personal", "[]"));
            for (int index = 0; index < array.length(); index++) {
                JSONObject entry = array.getJSONObject(index);
                events.add(new Event(entry.getString("id"), entry.getString("title"), entry.optString("place"),
                        Instant.ofEpochMilli(entry.getLong("start")), Instant.ofEpochMilli(entry.getLong("end")),
                        false, entry.optBoolean("reminder", true), entry.optBoolean("weekly")));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not read personal events", error);
        }
        return events;
    }

    private void savePersonal(List<Event> events) {
        JSONArray array = new JSONArray();
        try {
            for (Event event : events) {
                array.put(new JSONObject().put("id", event.id()).put("title", event.title())
                        .put("place", event.place()).put("start", event.start().toEpochMilli())
                        .put("end", event.end().toEpochMilli()).put("reminder", event.reminder())
                        .put("weekly", event.weekly()));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not encode personal events", error);
        }
        preferences.edit().putString("personal", array.toString()).apply();
    }
}
