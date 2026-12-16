package kg.taxigpt.taxi_gpt.web;

import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Optional;

// Правила доступа по ролям. action = путь запроса, например "/api/admin/overview".
@Service
public class AccessService {

    private final JdbcTemplate jdbc;

    public AccessService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Поиск пользователя по id (в UserService такого метода нет)
    public Optional<User> findUser(long id) {
        return jdbc.query(
                        "SELECT id, login, role, name, is_virtual, created_at FROM users WHERE id = ?",
                        (rs, i) -> new User(
                                rs.getLong("id"),
                                rs.getString("login"),
                                Role.valueOf(rs.getString("role")),
                                rs.getString("name"),
                                rs.getBoolean("is_virtual"),
                                rs.getTimestamp("created_at").toLocalDateTime()),
                        id)
                .stream()
                .findFirst();
    }

    public boolean checkAccess(long userId, String action) {
        if (action == null || !pathIsClean(action)) {
            return false;
        }
        Optional<User> found = findUser(userId);
        if (found.isEmpty()) {
            return false;
        }
        Role role = found.get().role();

        if (isPublic(action)) {
            return true;
        }
        if (under(action, "/api/client")) {
            return role == Role.CLIENT || role == Role.ADMIN;
        }
        if (under(action, "/api/driver")) {
            return role == Role.DRIVER || role == Role.ADMIN;
        }
        if (under(action, "/api/admin")) {
            return role == Role.ADMIN;
        }
        if (under(action, "/api/demo")) {
            return true; // любая вошедшая роль
        }
        return false; // всё остальное под /api/ запрещено
    }

    // Пути, доступные без входа
    public static boolean isPublic(String path) {
        return path != null && pathIsClean(path)
                && (under(path, "/api/auth") || under(path, "/api/map"));
    }

    // Путь «/api/x» или «/api/x/что-угодно» (а не «/api/xyz»)
    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    // Защита от трюков вроде /api/map/../admin/ping
    private static boolean pathIsClean(String path) {
        return !path.contains("..") && !path.contains("//") && !path.contains(";")
                && !path.contains("%") && !path.contains("\\");
    }
}