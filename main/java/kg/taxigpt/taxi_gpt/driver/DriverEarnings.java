package kg.taxigpt.taxi_gpt.driver;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

// Итоги заработка водителя
public record DriverEarnings(
        BigDecimal rides,
        BigDecimal commission,
        BigDecimal salary,
        BigDecimal bonus,
        BigDecimal penalty,
        BigDecimal net,
        int ridesCount,
        List<EarningRow> latest) {

    // Одна строка из таблицы earnings
    public record EarningRow(
            long id,
            String kind,
            BigDecimal amount,
            Long orderId,
            String note,
            LocalDateTime createdAt) {
    }
}