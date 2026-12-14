package ggsuite.script;

import java.util.List;

import ggsuite.script.api.Http;
import ggsuite.script.api.HttpRequestResponse;
import ggsuite.script.api.Issue;
import ggsuite.script.api.Utilities;

/** A scan check: looks at one request and response, may send requests of its own during a scan, and returns what it found. */
public interface CheckFn {
    List<Issue> check(HttpRequestResponse base, Utilities utilities, Http http) throws Exception;
}
