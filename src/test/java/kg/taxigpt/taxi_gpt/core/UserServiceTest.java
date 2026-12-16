package kg.taxigpt.taxi_gpt.core;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Тесты регистрации и входа.
 * @Transactional: после каждого теста изменения откатываются,
 * реальная база не засоряется.
 */
@SpringBootTest
@Transactional
class UserServiceTest {

    @Autowired
    private UserService userService;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void registerAndLoginWork() {
        long id = userService.register("test_a2_client", "secret123", Role.CLIENT, "Тест Клиент");

        Optional<User> user = userService.login("test_a2_client", "secret123");

        assertTrue(user.isPresent());
        assertEquals(id, user.get().id());
        assertEquals("test_a2_client", user.get().login());
        assertEquals(Role.CLIENT, user.get().role());
        assertEquals("Тест Клиент", user.get().name());
        assertFalse(user.get().isVirtual());
        assertNotNull(user.get().createdAt());
    }

    @Test
    void clientAndDriverCanRegisterButAdminCannot() {
        userService.register("test_a2_c", "pass", Role.CLIENT, "К");
        userService.register("test_a2_d", "pass", Role.DRIVER, "В");

        assertEquals(Role.CLIENT, userService.login("test_a2_c", "pass").orElseThrow().role());
        assertEquals(Role.DRIVER, userService.login("test_a2_d", "pass").orElseThrow().role());

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> userService.register("test_a2_a", "pass", Role.ADMIN, "А"));
        assertEquals("Администратора регистрировать нельзя", e.getMessage());
        assertTrue(userService.login("test_a2_a", "pass").isEmpty());
    }

    @Test
    void driverGetsRowInDrivers() {
        long id = userService.register("test_a2_drv", "pass", Role.DRIVER, "Водитель");

        Integer rating = jdbc.queryForObject(
                "SELECT rating FROM drivers WHERE user_id = ?", Integer.class, id);
        String style = jdbc.queryForObject(
                "SELECT style FROM drivers WHERE user_id = ?", String.class, id);
        Boolean busy = jdbc.queryForObject(
                "SELECT is_busy FROM drivers WHERE user_id = ?", Boolean.class, id);
        Boolean online = jdbc.queryForObject(
                "SELECT is_online FROM drivers WHERE user_id = ?", Boolean.class, id);

        assertEquals(50, rating);
        assertEquals("FREE", style);
        assertFalse(busy);
        assertFalse(online);
    }

    @Test
    void clientHasNoRowInDrivers() {
        long id = userService.register("test_a2_nodrv", "pass", Role.CLIENT, "Клиент");

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM drivers WHERE user_id = ?", Integer.class, id);

        assertEquals(0, count);
    }

    @Test
    void defaultAdminCanLogin() {
        // админ создаётся при старте приложения (AdminInitializer)
        User admin = userService.login("admin", "admin1234").orElseThrow();

        assertEquals(Role.ADMIN, admin.role());
    }

    @Test
    void createAdminIfMissingTwiceDoesNotDuplicate() {
        long first = userService.createAdminIfMissing("admin", "admin1234", "Администратор");
        long second = userService.createAdminIfMissing("admin", "admin1234", "Администратор");

        assertEquals(first, second);
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE login = ?", Integer.class, "admin");
        assertEquals(1, count);
    }

    @Test
    void virtualFlagIsSaved() {
        long id = userService.register("test_a2_virt", "pass", Role.CLIENT, "Виртуал", true);

        User user = userService.login("test_a2_virt", "pass").orElseThrow();

        assertEquals(id, user.id());
        assertTrue(user.isVirtual());
    }
    @Test
    void virtualDriverAlsoGetsRowInDrivers() {
        long id = userService.register("test_a2_virtdrv", "pass", Role.DRIVER, "Виртуальный водитель", true);

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM drivers WHERE user_id = ?", Integer.class, id);

        assertEquals(1, count);
    }

    @Test
    void createAdminIfMissingThrowsWhenLoginTakenByClient() {
        userService.register("test_a2_taken", "pass", Role.CLIENT, "Клиент");

        assertThrows(IllegalStateException.class,
                () -> userService.createAdminIfMissing("test_a2_taken", "adminpass", "Админ"));
    }

    @Test
    void wrongPasswordIsRejected() {
        userService.register("test_a2_wrong", "right", Role.CLIENT, "Тест");

        assertTrue(userService.login("test_a2_wrong", "wrong").isEmpty());
    }

    @Test
    void unknownLoginIsRejected() {
        assertTrue(userService.login("test_a2_nobody", "whatever").isEmpty());
    }

    @Test
    void duplicateLoginThrows() {
        userService.register("test_a2_dup", "pass1", Role.CLIENT, "Первый");

        assertThrows(IllegalArgumentException.class,
                () -> userService.register("test_a2_dup", "pass2", Role.DRIVER, "Второй"));
    }

    @Test
    void emptyFieldsThrow() {
        assertThrows(IllegalArgumentException.class,
                () -> userService.register("  ", "pass", Role.CLIENT, "Имя"));
        assertThrows(IllegalArgumentException.class,
                () -> userService.register("test_a2_e1", "", Role.CLIENT, "Имя"));
        assertThrows(IllegalArgumentException.class,
                () -> userService.register("test_a2_e2", "pass", null, "Имя"));
        assertThrows(IllegalArgumentException.class,
                () -> userService.register("test_a2_e3", "pass", Role.CLIENT, " "));
    }

    @Test
    void passwordIsNotStoredAsPlainText() {
        userService.register("test_a2_hash", "mypassword", Role.CLIENT, "Тест");

        String stored = jdbc.queryForObject(
                "SELECT password_hash FROM users WHERE login = ?", String.class, "test_a2_hash");

        assertNotNull(stored);
        assertNotEquals("mypassword", stored);
        assertFalse(stored.contains("mypassword"));
    }

    @Test
    void samePasswordGivesDifferentHashes() {
        userService.register("test_a2_s1", "same", Role.CLIENT, "Один");
        userService.register("test_a2_s2", "same", Role.CLIENT, "Два");

        String h1 = jdbc.queryForObject(
                "SELECT password_hash FROM users WHERE login = ?", String.class, "test_a2_s1");
        String h2 = jdbc.queryForObject(
                "SELECT password_hash FROM users WHERE login = ?", String.class, "test_a2_s2");

        assertNotEquals(h1, h2);
    }
}