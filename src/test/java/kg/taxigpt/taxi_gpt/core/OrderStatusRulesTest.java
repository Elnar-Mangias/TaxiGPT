package kg.taxigpt.taxi_gpt.core;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderStatusRulesTest {

    // Разрешённые переходы
    @ParameterizedTest
    @CsvSource({
            "SEARCHING, OFFERED",
            "SEARCHING, NO_DRIVER_FOUND",
            "SEARCHING, CANCELLED_BY_CLIENT",
            "OFFERED, SEARCHING",
            "OFFERED, DRIVER_EN_ROUTE",
            "OFFERED, NO_DRIVER_FOUND",
            "OFFERED, CANCELLED_BY_CLIENT",
            "DRIVER_EN_ROUTE, IN_PROGRESS",
            "DRIVER_EN_ROUTE, CANCELLED_BY_CLIENT",
            "DRIVER_EN_ROUTE, CANCELLED_BY_DRIVER",
            "IN_PROGRESS, WAITING_AT_STOP",
            "IN_PROGRESS, COMPLETED",
            "IN_PROGRESS, CANCELLED_BY_CLIENT",
            "IN_PROGRESS, CANCELLED_BY_DRIVER",
            "WAITING_AT_STOP, IN_PROGRESS",
            "WAITING_AT_STOP, CANCELLED_BY_CLIENT",
            "WAITING_AT_STOP, CANCELLED_BY_DRIVER"
    })
    void allowedMoves(OrderStatus from, OrderStatus to) {
        assertTrue(OrderStatusRules.canMove(from, to));
    }

    // Запрещённые переходы
    @ParameterizedTest
    @CsvSource({
            "COMPLETED, IN_PROGRESS",
            "DRIVER_EN_ROUTE, COMPLETED",
            "SEARCHING, COMPLETED",
            "CANCELLED_BY_DRIVER, SEARCHING",
            "IN_PROGRESS, SEARCHING",
            "CANCELLED_BY_CLIENT, SEARCHING",
            "NO_DRIVER_FOUND, OFFERED",
            "COMPLETED, CANCELLED_BY_CLIENT",
            "SEARCHING, SEARCHING",
            "IN_PROGRESS, IN_PROGRESS",
            "OFFERED, IN_PROGRESS",
            "WAITING_AT_STOP, COMPLETED"
    })
    void forbiddenMoves(OrderStatus from, OrderStatus to) {
        assertFalse(OrderStatusRules.canMove(from, to));
    }
}