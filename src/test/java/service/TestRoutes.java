package service;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TestRoutes {

    @GetMapping("/things/{id}")
    String thing(@PathVariable String id) {
        return id;
    }

    @GetMapping("/slow")
    void slow() throws InterruptedException {
        Thread.sleep(10_000);
    }

    @GetMapping("/broken")
    void broken() {
        throw new IllegalStateException("the reason");
    }
}
