package aiassist;

import java.util.List;
import java.util.function.Consumer;

/** One way of reaching a model: an HTTP API, or a command-line agent run as a child process. */
public interface Provider {

    /**
     * One turn of a conversation. {@code raw} holds what the provider needs to
     * send the turn back unchanged on the next request (the Claude API's full
     * content blocks, thinking and its signature included); null for plain text.
     */
    record Msg(String role, String text, Object raw) {
        public static Msg user(String text) { return new Msg("user", text, null); }
    }

    /** A request in flight: {@link #cancel()} stops it from any thread. */
    final class Call {
        private volatile boolean cancelled;
        private volatile Runnable abort = () -> { };
        public void onCancel(Runnable r) { abort = r; if (cancelled) r.run(); }
        public void cancel() { cancelled = true; abort.run(); }
        public boolean cancelled() { return cancelled; }
    }

    /** Raised for an answer the user should see as it is: an API error, a refusal, a missing key. */
    final class Failure extends Exception {
        public Failure(String message) { super(message); }
    }

    /** The name shown in the provider list. */
    String label();

    /** Where the data goes, as shown beside the Send button. */
    String destination();

    /** True when nothing leaves this computer. */
    boolean local();

    /**
     * Sends the conversation and streams the answer's text to {@code onText} as
     * it arrives. Returns the assistant turn to append to the history.
     */
    Msg chat(String system, List<Msg> history, Consumer<String> onText, Call call) throws Exception;
}
