package kg.taxigpt.taxi_gpt.web;

import kg.taxigpt.taxi_gpt.core.DemoService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Administrative server-side controls for DEMO mode. */
@RestController
@RequestMapping("/api/admin/demo")
public class DemoController {

    private final DemoService demoService;

    public DemoController(DemoService demoService) {
        this.demoService = demoService;
    }

    @GetMapping("/status")
    public DemoService.Status status() {
        return demoService.status();
    }

    @PostMapping("/on")
    public DemoService.Status enable() {
        demoService.enable();
        return demoService.status();
    }

    @PostMapping("/off")
    public DemoService.Status disable() {
        demoService.disable();
        return demoService.status();
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> conflict(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", e.getMessage() == null ? "Операция DEMO не выполнена" : e.getMessage()));
    }
}
