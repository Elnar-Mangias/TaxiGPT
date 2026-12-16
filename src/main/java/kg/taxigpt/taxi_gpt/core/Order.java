package kg.taxigpt.taxi_gpt.core;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// Заказ такси
public record Order(
        long id,
        long clientId,
        Long driverId,          // может быть null
        OrderType type,
        OrderStatus status,
        Point from,
        Point to,
        BigDecimal price,       // может быть null
        LocalDateTime createdAt
) {
    // Запись истории: когда заказ вошёл в статус
    public record StatusEntry(OrderStatus status, LocalDateTime changedAt) {
    }
}