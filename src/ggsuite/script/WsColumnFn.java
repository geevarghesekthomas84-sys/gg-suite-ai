package ggsuite.script;

import ggsuite.script.api.Utilities;
import ggsuite.script.api.WebSocketMessage;

/** A WebSockets history custom column's body: the value to show for one message. */
@FunctionalInterface
public interface WsColumnFn {
    Object column(WebSocketMessage message, Utilities utilities) throws Exception;
}
