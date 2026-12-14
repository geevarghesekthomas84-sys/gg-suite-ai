package ggsuite.script;

import ggsuite.script.api.HttpRequestResponse;
import ggsuite.script.api.Utilities;

/** A compiled filter script: the script's body is the body of {@link #matches}; true keeps the item on show. */
public interface FilterFn {
    boolean matches(HttpRequestResponse requestResponse, Utilities utilities) throws Exception;
}
