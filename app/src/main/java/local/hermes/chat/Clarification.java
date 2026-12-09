package local.hermes.chat;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

final class Clarification {
    static final class Question {
        final String id, text;
        final List<String> choices = new ArrayList<>();
        final boolean multiple;

        Question(JSONObject row, String id) {
            this.id = id;
            text = row.optString("question", "");
            multiple = row.optBoolean("multi_select");
            JSONArray options = row.optJSONArray("choices");
            if (options != null) for (int i = 0; i < options.length(); i++) {
                String choice = options.optString(i, "");
                if (!choice.isEmpty()) choices.add(choice);
            }
        }
    }

    final Object id;
    final String session;
    final long generation;
    final boolean canonical;
    final List<Question> questions = new ArrayList<>();

    private Clarification(Object id, String session, long generation, boolean canonical) {
        this.id = id;
        this.session = session;
        this.generation = generation;
        this.canonical = canonical;
    }

    static Clarification request(JSONObject frame) {
        JSONObject params = frame.optJSONObject("params");
        Object id = frame.opt("id");
        if (!"clarify".equals(frame.optString("method")) || params == null
                || (!(id instanceof String) && !(id instanceof Number))) return null;
        Clarification clarify = new Clarification(id, params.optString("session_id"), 0, false);
        JSONArray rows = params.optJSONArray("questions");
        JSONObject prior = params.optJSONObject("answers");
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String qid = row.optString("qid");
            if (!qid.isEmpty() && !row.optString("question").isEmpty() && (prior == null || !prior.has(qid))) {
                clarify.questions.add(new Question(row, qid));
            }
        }
        return clarify.questions.isEmpty() ? null : clarify;
    }

    static Clarification canonical(String session, JSONObject payload) {
        String id = payload.optString("prompt_id");
        if (id.isEmpty() || payload.optString("question").isEmpty() || !payload.has("execution_generation")) return null;
        Clarification clarify = new Clarification(id, session, payload.optLong("execution_generation"), true);
        clarify.questions.add(new Question(payload, id));
        return clarify;
    }

    String key() { return (canonical ? "prompt/" : "request/") + id; }
}
