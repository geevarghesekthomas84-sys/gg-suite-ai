package ggsuite.script;

import ggsuite.script.api.HttpRequestResponse;
import ggsuite.script.api.Utilities;

/** A compiled custom action: the script's body is the body of {@link #action}. */
public interface CustomActionFn {
    void action(HttpRequestResponse requestResponse, Utilities utilities) throws Exception;
}
