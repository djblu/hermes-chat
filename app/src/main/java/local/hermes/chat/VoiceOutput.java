package local.hermes.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;

final class VoiceOutput implements AutoCloseable {
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable unavailable;
    private TextToSpeech engine;
    private boolean ready, closed;
    private String queued = "";

    VoiceOutput(Context context, Runnable unavailable) {
        this.context = context;
        this.unavailable = unavailable;
    }

    void speak(String reply) {
        if (closed || reply.trim().isEmpty()) return;
        queued = reply;
        if (engine == null) {
            engine = new TextToSpeech(context, status -> main.post(() -> {
                if (closed) return;
                ready = status == TextToSpeech.SUCCESS;
                if (ready) {
                    engine.setSpeechRate(1.0f);
                    engine.setPitch(1.0f);
                    playQueued();
                } else {
                    engine.shutdown();
                    engine = null;
                    if (!queued.isEmpty()) unavailable.run();
                    queued = "";
                }
            }));
        } else if (ready) {
            playQueued();
        }
    }

    private void playQueued() {
        String text = queued;
        queued = "";
        if (text.isEmpty()) return;
        int max = TextToSpeech.getMaxSpeechInputLength();
        for (int from = 0; from < text.length();) {
            int to = Math.min(from + max, text.length());
            if (to < text.length()) {
                int space = text.lastIndexOf(' ', to - 1);
                if (space > from + max / 2) to = space + 1;
                else if (Character.isHighSurrogate(text.charAt(to - 1))) to--;
            }
            int mode = from == 0 ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            if (engine.speak(text.substring(from, to), mode, null, "hermes-" + from) != TextToSpeech.SUCCESS) {
                unavailable.run();
                return;
            }
            from = to;
        }
    }

    void stop() {
        queued = "";
        if (engine != null && ready) engine.stop();
    }

    @Override public void close() {
        closed = true;
        stop();
        if (engine != null) engine.shutdown();
    }
}
