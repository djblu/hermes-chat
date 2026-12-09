package local.hermes.chat;

import org.json.JSONArray;
import org.json.JSONObject;

final class UnreadReplies {
    static boolean after(JSONObject row, long readId, long firstUseMillis) {
        long id = row.optLong("id");
        if (readId > 0 && id > 0) return id > readId;
        return row.optDouble("timestamp", 0) * 1000 > firstUseMillis;
    }

    static int count(JSONArray rows, long readId, long firstUseMillis) {
        int unread = 0;
        if (rows == null) return unread;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || !after(row, readId, firstUseMillis)
                    || !"assistant".equals(row.optString("role"))
                    || "hidden".equals(row.optString("display_kind"))) continue;
            Object text = row.isNull("display_content") ? row.opt("content") : row.opt("display_content");
            if (text instanceof String && !((String) text).trim().isEmpty()) unread++;
            else if (text instanceof JSONArray) {
                JSONArray parts = (JSONArray) text;
                for (int part = 0; part < parts.length(); part++) {
                    JSONObject block = parts.optJSONObject(part);
                    if (block != null && (!block.optString("text", "").trim().isEmpty()
                            || block.optString("type", "").contains("image"))) {
                        unread++;
                        break;
                    }
                }
            }
        }
        return unread;
    }
}
