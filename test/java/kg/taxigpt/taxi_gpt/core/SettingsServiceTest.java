package kg.taxigpt.taxi_gpt.core;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
class SettingsServiceTest {

    // Сколько ключей в data.sql
    private static final int EXPECTED_ROWS = 30;

    @Autowired
    private SettingsService settingsService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DataSource dataSource;

    @Test
    void priceAndRadiusAreRead() {
        assertEquals(25.0, settingsService.getNumber("price_per_km"), 0.0001);
        assertEquals(1.5, settingsService.getNumber("radius_km_level_3"), 0.0001);
    }

    @Test
    void unknownKeyThrows() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> settingsService.getNumber("no_such_key"));
        assertEquals("Нет настройки: no_such_key", e.getMessage());
    }

    @Test
    void demoSwitchIsPersistedAsABinarySetting() {
        assertEquals(false, settingsService.isDemoEnabled());
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT value FROM settings WHERE key='demo_enabled'", Integer.class));
    }

    @Test
    void repeatedRunDoesNotDuplicateOrOverwrite() {
        try {
            // Меняем значение вручную
            jdbcTemplate.update("UPDATE settings SET value = 99 WHERE key = 'price_per_km'");
            // Запускаем data.sql ещё раз, как при повторном старте
            new ResourceDatabasePopulator(new ClassPathResource("data.sql")).execute(dataSource);

            Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM settings", Integer.class);
            assertEquals(EXPECTED_ROWS, count);
            // Ручное значение не затёрто
            assertEquals(99.0, settingsService.getNumber("price_per_km"), 0.0001);
        } finally {
            // Возвращаем как было
            jdbcTemplate.update("UPDATE settings SET value = 25 WHERE key = 'price_per_km'");
        }
    }
}
