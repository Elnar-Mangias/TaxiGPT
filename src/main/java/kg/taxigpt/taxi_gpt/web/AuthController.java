package kg.taxigpt.taxi_gpt.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.User;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

// Регистрация, вход, выход и «кто я». Пароль в ответах не отдаётся никогда.
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    // Имя атрибута сессии, где лежит id вошедшего
    public static final String SESSION_USER_ID = "userId";

    private final UserService userService;
    private final AccessService accessService;

    public AuthController(UserService userService, AccessService accessService) {
        this.userService = userService;
        this.accessService = accessService;
    }

    @PostMapping("/register")
    public ResponseEntity<Map<String, Object>> register(
            @RequestBody(required = false) Map<String, Object> body, HttpSession session) {
        Map<String, Object> b = body == null ? Map.of() : body;
        String login = text(b.get("login"));
        String password = text(b.get("password"));
        String name = text(b.get("name"));
        String roleText = text(b.get("role")).trim().toUpperCase();

        // Регистрироваться можно только клиентом или водителем
        Role role;
        if (roleText.equals("CLIENT")) {
            role = Role.CLIENT;
        } else if (roleText.equals("DRIVER")) {
            role = Role.DRIVER;
        } else {
            return error(HttpStatus.BAD_REQUEST, "Роль должна быть CLIENT или DRIVER");
        }

        try {
            long id = userService.register(login, password, role, name);
            Optional<User> user = accessService.findUser(id);
            if (user.isEmpty()) {
                return error(HttpStatus.BAD_REQUEST, "Не удалось создать пользователя");
            }
            // Сразу входим
            session.setAttribute(SESSION_USER_ID, id);
            return ResponseEntity.status(HttpStatus.CREATED).body(userJson(user.get()));
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(
            @RequestBody(required = false) Map<String, Object> body, HttpSession session) {
        Map<String, Object> b = body == null ? Map.of() : body;
        String login = text(b.get("login"));
        String password = text(b.get("password"));

        Optional<User> user;
        try {
            user = userService.login(login, password);
        } catch (IllegalArgumentException e) {
            user = Optional.empty();
        }
        if (user.isEmpty()) {
            return error(HttpStatus.UNAUTHORIZED, "Неверный логин или пароль");
        }
        session.setAttribute(SESSION_USER_ID, user.get().id());
        return ResponseEntity.ok(userJson(user.get()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/me")
    public ResponseEntity<Map<String, Object>> me(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object id = session == null ? null : session.getAttribute(SESSION_USER_ID);
        if (!(id instanceof Number number)) {
            return error(HttpStatus.UNAUTHORIZED, "Нужно войти");
        }
        Optional<User> user = accessService.findUser(number.longValue());
        if (user.isEmpty()) {
            session.invalidate();
            return error(HttpStatus.UNAUTHORIZED, "Нужно войти");
        }
        return ResponseEntity.ok(userJson(user.get()));
    }

    // JSON пользователя без пароля
    private Map<String, Object> userJson(User u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("login", u.login());
        m.put("name", u.name());
        m.put("role", u.role().name());
        return m;
    }

    private ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message == null ? "Ошибка" : message));
    }

    // Любое значение из JSON превращаем в строку (null -> пустая строка)
    private String text(Object o) {
        return o == null ? "" : o.toString();
    }
}
