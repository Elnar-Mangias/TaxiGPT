package kg.taxigpt.taxi_gpt.core;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

/**
 * Регистрация и вход (задача A2).
 * Пароль в базе хранится только в виде хэша (PBKDF2 + случайная соль),
 * сам пароль нигде не сохраняется.
 */
@Service
public class UserService {

    private static final int ITERATIONS = 65536;
    private static final int KEY_BITS = 256;
    private static final int SALT_BYTES = 16;

    private final JdbcTemplate jdbc;
    private final SettingsService settingsService;
    private final SecureRandom random = new SecureRandom();

    public UserService(JdbcTemplate jdbc, SettingsService settingsService) {
        this.jdbc = jdbc;
        this.settingsService = settingsService;
    }

    /**
     * Создаёт обычного (не виртуального) пользователя и возвращает его id.
     * Пустые поля или занятый логин -> IllegalArgumentException.
     */
    @Transactional
    public long register(String login, String password, Role role, String name) {
        return register(login, password, role, name, false);
    }

    /**
     * То же, но с признаком isVirtual.
     * Админа регистрировать нельзя. Для водителя в той же транзакции
     * создаётся строка в drivers.
     */
    @Transactional
    public long register(String login, String password, Role role, String name, boolean isVirtual) {
        checkFields(login, password, role, name);
        if (role == Role.ADMIN) {
            throw new IllegalArgumentException("Администратора регистрировать нельзя");
        }

        long id = insertUser(login.trim(), password, role, name.trim(), isVirtual);

        if (role == Role.DRIVER) {
            createDriverRow(id);
        }
        return id;
    }

    /** Creates an explicitly DEMO-owned account without changing the public registration path. */
    @Transactional
    public long createDemoUserIfMissing(String login, String password, Role role, String name,
                                        boolean isVirtual) {
        checkFields(login, password, role, name);
        if (role == Role.ADMIN) {
            throw new IllegalArgumentException("DEMO-пользователю нельзя назначить роль ADMIN");
        }
        String cleanLogin = login.trim();
        List<DemoUserFlags> existing = jdbc.query(
                "SELECT id, role, is_virtual, is_demo FROM users WHERE login = ? FOR UPDATE",
                (rs, row) -> new DemoUserFlags(rs.getLong("id"), Role.valueOf(rs.getString("role")),
                        rs.getBoolean("is_virtual"), rs.getBoolean("is_demo")), cleanLogin);
        if (!existing.isEmpty()) {
            DemoUserFlags user = existing.get(0);
            if (user.role() != role || user.isVirtual() != isVirtual || !user.isDemo()) {
                throw new IllegalStateException("Логин DEMO уже занят обычной или несовместимой учётной записью: " + cleanLogin);
            }
            return user.id();
        }

        long id = insertUser(cleanLogin, password, role, name.trim(), isVirtual, true);
        if (role == Role.DRIVER) {
            createDriverRow(id);
        }
        return id;
    }

    /**
     * Создаёт админа, если такого логина ещё нет, и возвращает id.
     * Логин уже у админа -> просто возвращает его id.
     * Логин занят не админом -> IllegalStateException.
     */
    @Transactional
    public long createAdminIfMissing(String login, String password, String name) {
        checkFields(login, password, Role.ADMIN, name);
        String cleanLogin = login.trim();

        Optional<Row> existing = findByLogin(cleanLogin);
        if (existing.isPresent()) {
            User user = existing.get().user();
            if (user.role() == Role.ADMIN) {
                return user.id();
            }
            throw new IllegalStateException("Логин занят не админом");
        }
        return insertUser(cleanLogin, password, Role.ADMIN, name.trim(), false);
    }

    /** Changes a user's role without dropping driver history or leaving an active trip inconsistent. */
    @Transactional
    public Role changeRole(long userId, Role newRole) {
        if (newRole == null) {
            throw new IllegalArgumentException("Роль не указана");
        }

        // Serialize role changes and registrations so two requests cannot demote the last admins together.
        jdbc.execute("LOCK TABLE users IN SHARE ROW EXCLUSIVE MODE");
        List<RoleState> roles = jdbc.query("SELECT role, is_demo FROM users WHERE id = ? FOR UPDATE",
                (rs, row) -> new RoleState(Role.valueOf(rs.getString("role")), rs.getBoolean("is_demo")), userId);
        if (roles.isEmpty()) {
            throw new IllegalArgumentException("Пользователь не найден: " + userId);
        }
        Role oldRole = roles.get(0).role();
        if (oldRole == newRole) {
            return oldRole;
        }
        if (roles.get(0).isDemo()) {
            throw new IllegalStateException("Нельзя менять роль DEMO-пользователя");
        }

        if (hasUnfinishedOperations(userId)) {
            throw new IllegalStateException("Нельзя изменить роль: у пользователя есть незавершённые операции");
        }
        if (oldRole == Role.ADMIN) {
            Long admins = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE role = 'ADMIN'", Long.class);
            if (admins == null || admins <= 1) {
                throw new IllegalStateException("Нельзя изменить роль последнего администратора");
            }
        }

        if (newRole == Role.DRIVER) {
            Integer driverExists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM drivers WHERE user_id = ?", Integer.class, userId);
            if (driverExists == null || driverExists == 0) {
                createDriverRow(userId);
            } else {
                jdbc.update("UPDATE drivers SET is_online = false, is_busy = false WHERE user_id = ?", userId);
            }
        } else {
            // Keep any existing row for historical foreign keys, but take every non-driver off the line.
            jdbc.update("UPDATE drivers SET is_online = false, is_busy = false WHERE user_id = ?", userId);
        }

        jdbc.update("UPDATE users SET role = ? WHERE id = ?", newRole.name(), userId);
        return newRole;
    }

    private boolean hasUnfinishedOperations(long userId) {
        Integer orders = jdbc.queryForObject(
                "SELECT COUNT(*) FROM orders WHERE "
                        + "(client_id = ? AND status IN ('SEARCHING','OFFERED','DRIVER_EN_ROUTE','IN_PROGRESS','WAITING_AT_STOP')) "
                        + "OR (driver_id = ? AND status IN ('OFFERED','DRIVER_EN_ROUTE','IN_PROGRESS','WAITING_AT_STOP'))",
                Integer.class, userId, userId);
        Integer offers = jdbc.queryForObject(
                "SELECT COUNT(*) FROM offers WHERE driver_id = ? AND result = 'PENDING'",
                Integer.class, userId);
        return (orders != null && orders > 0) || (offers != null && offers > 0);
    }

    /**
     * Проверяет логин и пароль. Если всё верно, возвращает пользователя,
     * иначе пустой Optional (отказ). Причину отказа специально не раскрываем.
     */
    public Optional<User> login(String login, String password) {
        if (login == null || password == null) {
            return Optional.empty();
        }
        return findByLogin(login.trim())
                .filter(row -> verify(password, row.hash()))
                .map(Row::user);
    }

    // ---------- внутренняя кухня ----------

    /** Проверка обязательных полей. */
    private void checkFields(String login, String password, Role role, String name) {
        if (login == null || login.isBlank()) {
            throw new IllegalArgumentException("Логин не может быть пустым");
        }
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Пароль не может быть пустым");
        }
        if (role == null) {
            throw new IllegalArgumentException("Роль не указана");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Имя не может быть пустым");
        }
    }
    /** Вставляет строку в users (поля уже проверены и обрезаны). */
    private long insertUser(String cleanLogin, String password, Role role, String cleanName,
                            boolean isVirtual) {
        return insertUser(cleanLogin, password, role, cleanName, isVirtual, false);
    }

    private long insertUser(String cleanLogin, String password, Role role, String cleanName,
                            boolean isVirtual, boolean isDemo) {
        if (findByLogin(cleanLogin).isPresent()) {
            throw new IllegalArgumentException("Логин уже занят: " + cleanLogin);
        }

        String hash = encode(password);

        try {
            Long id = jdbc.queryForObject(
                    "INSERT INTO users (login, password_hash, role, name, is_virtual, is_demo, created_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP) RETURNING id",
                    Long.class,
                    cleanLogin, hash, role.name(), cleanName, isVirtual, isDemo);
            return id;
        } catch (DuplicateKeyException e) {
            // Два запроса с одним логином одновременно: базу не обмануть, у неё login unique
            throw new IllegalArgumentException("Логин уже занят: " + cleanLogin);
        }
    }

    /** Строка водителя: стартовый рейтинг из настроек, свободный стиль, не на заказе, не на линии. */
    private void createDriverRow(long userId) {
        int startRating = (int) settingsService.getNumber("driver_start_rating");
        jdbc.update(
                "INSERT INTO drivers (user_id, rating, style, is_busy, is_online, lat, lon) "
                        + "VALUES (?, ?, 'FREE', false, false, NULL, NULL)",
                userId, startRating);
    }

    /** Пользователь вместе с хэшем: живёт только внутри этого класса. */
    private record Row(User user, String hash) {
    }

    private record DemoUserFlags(long id, Role role, boolean isVirtual, boolean isDemo) {}

    private record RoleState(Role role, boolean isDemo) {}

    private Optional<Row> findByLogin(String login) {
        return jdbc.query(
                        "SELECT id, login, password_hash, role, name, is_virtual, created_at "
                                + "FROM users WHERE login = ?",
                        (rs, i) -> new Row(
                                new User(
                                        rs.getLong("id"),
                                        rs.getString("login"),
                                        Role.valueOf(rs.getString("role")),
                                        rs.getString("name"),
                                        rs.getBoolean("is_virtual"),
                                        rs.getTimestamp("created_at").toLocalDateTime()),
                                rs.getString("password_hash")),
                        login)
                .stream()
                .findFirst();
    }

    /** Делает строку вида «соль:хэш» (обе части в Base64). */
    private String encode(String password) {
        byte[] salt = new byte[SALT_BYTES];
        random.nextBytes(salt);
        byte[] hash = pbkdf2(password, salt);
        Base64.Encoder enc = Base64.getEncoder().withoutPadding();
        return enc.encodeToString(salt) + ":" + enc.encodeToString(hash);
    }

    /** Проверяет пароль по сохранённой строке «соль:хэш». */
    private boolean verify(String password, String stored) {
        if (stored == null) {
            return false;
        }
        String[] parts = stored.split(":");
        if (parts.length != 2) {
            return false;
        }
        try {
            byte[] salt = Base64.getDecoder().decode(parts[0]);
            byte[] expected = Base64.getDecoder().decode(parts[1]);
            byte[] actual = pbkdf2(password, salt);
            // isEqual сравнивает за одинаковое время, чтобы не подсказывать по скорости ответа
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException e) {
            // в базе лежит строка не в нашем формате
            return false;
        }
    }

    private byte[] pbkdf2(String password, byte[] salt) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Не удалось посчитать хэш пароля", e);
        }
    }
}
