package aiassist;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.function.BiConsumer;

/** Reads a Server-Sent Events stream and hands each event's name and data to the consumer. */
final class Sse {
    private Sse() {}

    static void read(BufferedReader in, BiConsumer<String, String> onEvent) throws IOException {
        String event = "";
        StringBuilder data = new StringBuilder();
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isEmpty()) {
                if (!data.isEmpty()) onEvent.accept(event, data.toString());
                event = "";
                data.setLength(0);
                continue;
            }
            if (line.startsWith(":")) continue;
            int colon = line.indexOf(':');
            String field = colon < 0 ? line : line.substring(0, colon);
            String value = colon < 0 ? "" : line.substring(colon + 1);
            if (value.startsWith(" ")) value = value.substring(1);
            if (field.equals("event")) event = value;
            else if (field.equals("data")) {
                if (!data.isEmpty()) data.append('\n');
                data.append(value);
            }
        }
        if (!data.isEmpty()) onEvent.accept(event, data.toString());
    }
}
