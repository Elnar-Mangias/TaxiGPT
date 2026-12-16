package kg.taxigpt.taxi_gpt.rating;

import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import org.springframework.stereotype.Service;

/** Уровни водителя (1-6) по рейтингу, радиусы поиска и допуск к типам заказов. */
@Service
public class RatingLevelService {

    private final SettingsService settings;

    public RatingLevelService(SettingsService settings) {
        this.settings = settings;
    }

    /** Уровень 1-6 по рейтингу. Рейтинг вне 0-120 даёт IllegalArgumentException. */
    public int getLevel(int rating) {
        if (rating < 0 || rating > 120) {
            throw new IllegalArgumentException("Рейтинг вне диапазона 0-120: " + rating);
        }
        if (rating < 20) return 1;
        if (rating < 40) return 2;
        if (rating < 60) return 3;
        if (rating < 80) return 4;
        if (rating < 100) return 5;
        return 6;
    }

    /** Радиус поиска заказов в км для данного рейтинга (из таблицы settings). */
    public double getRadiusKm(int rating) {
        return settings.getNumber("radius_km_level_" + getLevel(rating));
    }

    /** Ниже 20 (уровень 1) только посылки, от 20 и выше всё. */
    public boolean canTakeOrderType(int rating, OrderType type) {
        return getLevel(rating) >= 2 || type == OrderType.PARCEL;
    }
}