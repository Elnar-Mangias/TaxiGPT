package kg.taxigpt.taxi_gpt.web;

import jakarta.servlet.http.HttpSession;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

// Проверочные адреса: права уже проверил AccessInterceptor
@RestController
@RequestMapping("/api")
public class PingController {

    private final AccessService accessService;

    public PingController(AccessService accessService) {
        this.accessService = accessService;
    }

    @GetMapping("/client/ping")
    public Map<String, Object> clientPing(HttpSession session) {
        return pong(session);
    }

    @GetMapping("/driver/ping")
    public Map<String, Object> driverPing(HttpSession session) {
        return pong(session);
    }

    @GetMapping("/admin/ping")
    public Map<String, Object> adminPing(HttpSession session) {
        return pong(session);
    }

    @GetMapping("/demo/ping")
    public Map<String, Object> demoPing(HttpSession session) {
        return pong(session);
    }

    // {"ok": true, "role": "<роль вошедшего>"}
    private Map<String, Object> pong(HttpSession session) {
        Object id = session.getAttribute(AuthController.SESSION_USER_ID);
        String role = "UNKNOWN";
        if (id instanceof Number number) {
            role = accessService.findUser(number.longValue()).map(u -> u.role().name()).orElse("UNKNOWN");
        }
        return Map.of("ok", true, "role", role);
    }
}