package kg.taxigpt.taxi_gpt.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.math.BigDecimal;

@Service
public class SettingsService {

    private final JdbcTemplate jdbcTemplate;

    public SettingsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // Читает число из таблицы settings по ключу
    public double getNumber(String key) {
        List<Double> rows = jdbcTemplate.query(
                "SELECT value FROM settings WHERE key = ?",
                (rs, rowNum) -> rs.getDouble(1),
                key
        );
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("Нет настройки: " + key);
        }
        return rows.get(0);
    }

    /** Reads the persisted server-side DEMO switch. */
    public boolean isDemoEnabled() {
        List<BigDecimal> rows = jdbcTemplate.query(
                "SELECT value FROM settings WHERE key = 'demo_enabled'",
                (rs, rowNum) -> rs.getBigDecimal(1));
        if (rows.isEmpty()) {
            throw new IllegalStateException("Не найдена настройка demo_enabled");
        }
        BigDecimal value = rows.get(0);
        if (BigDecimal.ZERO.compareTo(value) == 0) {
            return false;
        }
        if (BigDecimal.ONE.compareTo(value) == 0) {
            return true;
        }
        throw new IllegalStateException("Настройка demo_enabled должна быть 0 или 1");
    }
}
