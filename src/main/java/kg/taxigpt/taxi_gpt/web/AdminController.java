package kg.taxigpt.taxi_gpt.web;

import jakarta.servlet.http.HttpSession;
import kg.taxigpt.taxi_gpt.core.AdminService;
import kg.taxigpt.taxi_gpt.core.OrderStatus;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.User;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Optional;

/** Administrative read APIs and the controlled user-role operation. */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    public record RoleChangeRequest(Role role) {}

    private final AdminService adminService;
    private final UserService userService;
    private final AccessService accessService;

    public AdminController(AdminService adminService, UserService userService, AccessService accessService) {
        this.adminService = adminService;
        this.userService = userService;
        this.accessService = accessService;
    }

    @GetMapping("/overview")
    public AdminService.Overview overview() {
        return adminService.overview();
    }

    @GetMapping("/users")
    public AdminService.Page<AdminService.UserRow> users(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Role role,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        checkPage(page, size);
        return adminService.users(search, role, page, size);
    }

    @GetMapping("/drivers")
    public AdminService.Page<AdminService.DriverRow> drivers(
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        checkPage(page, size);
        return adminService.drivers(search, page, size);
    }

    @GetMapping("/orders")
    public AdminService.Page<AdminService.OrderRow> orders(
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) OrderType type,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size) {
        checkPage(page, size);
        return adminService.orders(status, type, search, page, size);
    }

    @PatchMapping("/users/{id}/role")
    public Map<String, Object> changeRole(@PathVariable long id,
                                          @RequestBody(required = false) RoleChangeRequest request,
                                          HttpSession session) {
        if (request == null || request.role() == null) {
            throw new IllegalArgumentException("Роль не указана");
        }
        Object sessionUserId = session.getAttribute(AuthController.SESSION_USER_ID);
        if (!(sessionUserId instanceof Number number)) {
            throw new IllegalStateException("Нужно войти");
        }
        long actorId = number.longValue();
        Optional<User> actor = accessService.findUser(actorId);
        if (actor.isEmpty() || actor.get().role() != Role.ADMIN) {
            throw new IllegalStateException("Нет доступа");
        }
        if (actorId == id && actor.get().role() != request.role()) {
            throw new IllegalStateException("Нельзя менять собственную роль");
        }
        Role role = userService.changeRole(id, request.role());
        return Map.of("id", id, "role", role.name());
    }

    private static void checkPage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Параметры страницы должны быть: page >= 0, size от 1 до 100");
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidRequest(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> operationConflict(IllegalStateException e) {
        HttpStatus status = "Нужно войти".equals(e.getMessage()) ? HttpStatus.UNAUTHORIZED : HttpStatus.CONFLICT;
        return error(status, e.getMessage());
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message == null ? "Ошибка" : message));
    }
}
