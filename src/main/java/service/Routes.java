package service;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** All routes. /healthz and /readyz are for the kubelet; replace /v1/hello with the app's own. */
@RestController
class Routes {

    private final Readiness readiness;

    Routes(Readiness readiness) {
        this.readiness = readiness;
    }

    record Greeting(String name) {}

    record Message(String message) {}

    /** The process answers. It asks no other system: a restart would not repair that one. */
    @GetMapping("/healthz")
    void healthz() {}

    /** Fails while the app shuts down, so that the endpoint leaves the Service. */
    @GetMapping("/readyz")
    ResponseEntity<Void> readyz() {
        var status = readiness.isReady() ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE;
        return ResponseEntity.status(status).build();
    }

    @GetMapping("/v1/hello")
    Message hello() {
        return new Message("hello");
    }

    @PostMapping("/v1/hello")
    Message greet(@RequestBody Greeting greeting) {
        return new Message("hello " + greeting.name());
    }
}
