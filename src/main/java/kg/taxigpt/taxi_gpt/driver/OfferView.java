package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;

import java.math.BigDecimal;

// Что видит водитель: маршрут, расстояния, цена и сколько секунд осталось
public record OfferView(long offerId, long orderId, OrderType type, Point from, Point to,
                        double pickupKm, double tripKm, BigDecimal price, int secondsLeft) {
}