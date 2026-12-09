package local.hermes.chat;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;

final class SlashCommands {
    private SlashCommands() { }

    static Map<String, String> menu(JSONObject catalog) {
        Map<String, String> commands = new LinkedHashMap<>();
        commands.put("/new", "Start a new chat");
        commands.put("/stop", "Stop the current response");
        if (catalog == null) return commands;
        JSONArray pairs = catalog.optJSONArray("pairs");
        JSONObject metadata = catalog.optJSONObject("commands");
        Set<String> skills = skills(catalog);
        if (pairs == null) return commands;
        for (int i = 0; i < pairs.length(); i++) {
            JSONArray row = pairs.optJSONArray(i);
            if (row == null) continue;
            String name = row.optString(0);
            JSONObject command = metadata == null ? null : metadata.optJSONObject(name);
            if (skills.contains(name) || (command != null && command.optBoolean("slash_exec"))) {
                commands.putIfAbsent(name, row.optString(1));
            }
        }
        JSONObject aliases = catalog.optJSONObject("canon");
        if (aliases != null) {
            for (java.util.Iterator<String> keys = aliases.keys(); keys.hasNext();) {
                String alias = keys.next();
                String target = aliases.optString(alias);
                if (!alias.equals(target) && commands.containsKey(target)) {
                    commands.putIfAbsent(alias, "Alias for " + target);
                }
            }
        }
        return commands;
    }

    static Set<String> skills(JSONObject catalog) {
        Set<String> skills = new HashSet<>();
        JSONObject rows = catalog.optJSONObject("skills");
        if (rows != null) for (java.util.Iterator<String> keys = rows.keys(); keys.hasNext();) {
            skills.add(keys.next());
        }
        return skills;
    }

    static String prefix(String draft) {
        return draft.matches("/[a-zA-Z0-9_:-]*") ? draft.toLowerCase(Locale.ROOT) : null;
    }

    static String name(String draft) {
        int end = 0;
        while (end < draft.length() && !Character.isWhitespace(draft.charAt(end))) end++;
        String first = draft.substring(0, end);
        return first.length() > 1 ? prefix(first) : null;
    }
}
