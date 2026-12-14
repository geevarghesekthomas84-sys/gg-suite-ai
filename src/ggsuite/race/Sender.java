package ggsuite.race;

import ggsuite.core.HttpClient;
import ggsuite.core.HttpMessage;
import ggsuite.core.HttpService;

/** Sends one request and returns what came back; the real one is {@code HttpClient}, tests give a fake. */
@FunctionalInterface
public interface Sender {
    HttpClient.Result send(HttpService service, HttpMessage request, HttpClient.Options options);

    static Sender http() { return (svc, req, opt) -> new HttpClient().send(svc, req, opt); }
}
