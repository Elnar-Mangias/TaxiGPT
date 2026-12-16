package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.SettingsService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Изменение рейтинга водителя (звёзды, отказ, отмена). */
@Service
public class DriverRatingService {

    private final JdbcTemplate jdbc;
    private final SettingsService settings;

    public DriverRatingService(JdbcTemplate jdbc, SettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    /** Оценка пассажира 1-5 звёзд. Возвращает новый рейтинг. */
    @Transactional
    public int applyStars(long driverId, int stars) {
        if (stars < 1 || stars > 5) {
            throw new IllegalArgumentException("Звёзд должно быть от 1 до 5: " + stars);
        }
        return change(driverId, readInt("rating_stars_" + stars));
    }

    /** Водитель отказался от заказа. Возвращает новый рейтинг. */
    @Transactional
    public int applyReject(long driverId) {
        return change(driverId, readInt("rating_reject_penalty"));
    }

    /** Водитель отменил принятый заказ. Возвращает новый рейтинг. */
    @Transactional
    public int applyCancel(long driverId) {
        return change(driverId, readInt("rating_cancel_penalty"));
    }

    // Число из settings, округлённое до целого
    private int readInt(String key) {
        return (int) Math.round(settings.getNumber(key));
    }

    // Один UPDATE: прибавили, обрезали по min и max, вернули новое значение
    private int change(long driverId, int delta) {
        int min = readInt("rating_min");
        int max = readInt("rating_max");
        List<Integer> result = jdbc.query(
                "UPDATE drivers SET rating = LEAST(GREATEST(rating + ?, ?), ?) "
                        + "WHERE user_id = ? RETURNING rating",
                (rs, i) -> rs.getInt(1),
                delta, min, max, driverId);
        if (result.isEmpty()) {
            throw new IllegalArgumentException("Нет водителя: " + driverId);
        }
        return result.get(0);
    }
}