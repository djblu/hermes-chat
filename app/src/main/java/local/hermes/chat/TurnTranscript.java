package local.hermes.chat;

import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;

final class TurnTranscript {
    static long newestId(JSONArray rows) {
        long newest = 0;
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null) newest = Math.max(newest, row.optLong("id"));
        }
        return newest;
    }

    static boolean hasReply(JSONArray rows, long userRowId, long beforeSubmit, String prompt) {
        return !reply(rows, userRowId, beforeSubmit, prompt).isEmpty();
    }

    static String reply(JSONArray rows, long userRowId, long beforeSubmit, String prompt) {
        return replyMatching(rows, userRowId, beforeSubmit, prompt::equals);
    }

    static boolean hasReplyForHash(JSONArray rows, long userRowId, long beforeSubmit, String hash) {
        return !replyMatching(rows, userRowId, beforeSubmit, text -> ReplyNotifications.digest(text).equals(hash)).isEmpty();
    }

    private static String replyMatching(JSONArray rows, long userRowId, long beforeSubmit, Predicate<String> matches) {
        if (rows == null) return "";
        boolean foundPrompt = false;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null || "hidden".equals(row.optString("display_kind"))) continue;
            long id = row.optLong("id");
            String role = row.optString("role");
            if ("user".equals(role)) {
                if (foundPrompt) return "";
                foundPrompt = userRowId > 0 ? id == userRowId
                        : id > beforeSubmit && matches.test(row.optString("content"));
            } else if (foundPrompt && "assistant".equals(role)) {
                Object content = row.opt("content");
                JSONArray tools = row.optJSONArray("tool_calls");
                if (content instanceof String && !((String) content).trim().isEmpty()
                        && (tools == null || tools.length() == 0)) return (String) content;
            }
        }
        return "";
    }
}
