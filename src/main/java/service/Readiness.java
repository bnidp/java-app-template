package service;

import org.springframework.stereotype.Component;

/** What /readyz answers: yes from the start until the app shuts down. */
@Component
class Readiness {

    private volatile boolean stopping;

    boolean isReady() {
        return !stopping;
    }

    void stop() {
        stopping = true;
    }
}
