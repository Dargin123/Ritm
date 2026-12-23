package app.ritm.mobile;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

final class ConfigEdits {
    record Target(String templateId, Instant occurrence) {
        static Target at(Event event) {
            int marker = event.id().lastIndexOf('@');
            return marker < 0 ? new Target(event.id(), event.start())
                    : new Target(event.id().substring(0, marker),
                            Instant.ofEpochMilli(Long.parseLong(event.id().substring(marker + 1))));
        }

        Target series() { return new Target(templateId, null); }

        String key() {
            return occurrence == null ? templateId : templateId + "@" + occurrence.toEpochMilli();
        }
    }

    private final JSONObject edits;

    ConfigEdits(String json) {
        try {
            edits = new JSONObject(json);
        } catch (JSONException error) {
            throw new IllegalStateException("Could not read config edits", error);
        }
    }

    void put(Target target, Event replacement) {
        try {
            if (replacement == null) {
                edits.put(target.key(), JSONObject.NULL);
            } else {
                edits.put(target.key(), new JSONObject()
                        .put("title", replacement.title()).put("place", replacement.place())
                        .put("teacher", replacement.teacher())
                        .put("start", replacement.start().toEpochMilli()).put("end", replacement.end().toEpochMilli())
                        .put("reminder", replacement.reminder()));
            }
        } catch (JSONException error) {
            throw new IllegalStateException("Could not write config edit", error);
        }
    }

    String json() { return edits.toString(); }

    Event effective(Event template) {
        if (!edits.has(template.id())) return template;
        if (edits.isNull(template.id())) return null;
        return replacement(template, template.id(), template.weekly());
    }

    List<Event> events(List<Event> templates, Instant from, Instant until) {
        List<Event> result = new ArrayList<>();
        for (Event original : templates) {
            Event template = effective(original);
            if (template == null) continue;
            for (Event occurrence : template.instances(from, until)) {
                if (!edits.has(Target.at(occurrence).key())) result.add(occurrence);
            }
        }
        // A moved occurrence can enter the requested range from a different day.
        java.util.Iterator<?> keys = edits.keys();
        while (keys.hasNext()) {
            String key = (String) keys.next();
            int marker = key.lastIndexOf('@');
            if (marker < 0 || edits.isNull(key)) continue;
            String id = key.substring(0, marker);
            for (Event original : templates) {
                if (!original.id().equals(id)) continue;
                Event template = effective(original);
                if (template != null) result.addAll(replacement(template, key, false).instances(from, until));
                break;
            }
        }
        return result;
    }

    private Event replacement(Event template, String key, boolean weekly) {
        try {
            JSONObject item = edits.getJSONObject(key);
            return template.revised(key, item.getString("title"), item.getString("place"), item.optString("teacher"),
                    Instant.ofEpochMilli(item.getLong("start")), Instant.ofEpochMilli(item.getLong("end")),
                    item.getBoolean("reminder"), weekly);
        } catch (JSONException error) {
            throw new IllegalStateException("Could not read config edit", error);
        }
    }
}
