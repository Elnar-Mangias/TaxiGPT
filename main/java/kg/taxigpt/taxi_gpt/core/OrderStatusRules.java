package kg.taxigpt.taxi_gpt.core;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static kg.taxigpt.taxi_gpt.core.OrderStatus.*;

public class OrderStatusRules {

    // Таблица разрешённых переходов: откуда -> куда
    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED = new EnumMap<>(OrderStatus.class);

    static {
        ALLOWED.put(SEARCHING, EnumSet.of(OFFERED, NO_DRIVER_FOUND, CANCELLED_BY_CLIENT));
        ALLOWED.put(OFFERED, EnumSet.of(SEARCHING, DRIVER_EN_ROUTE, NO_DRIVER_FOUND, CANCELLED_BY_CLIENT));
        ALLOWED.put(DRIVER_EN_ROUTE, EnumSet.of(IN_PROGRESS, CANCELLED_BY_CLIENT, CANCELLED_BY_DRIVER));
        ALLOWED.put(IN_PROGRESS, EnumSet.of(WAITING_AT_STOP, COMPLETED, CANCELLED_BY_CLIENT, CANCELLED_BY_DRIVER));
        ALLOWED.put(WAITING_AT_STOP, EnumSet.of(IN_PROGRESS, CANCELLED_BY_CLIENT, CANCELLED_BY_DRIVER));
        // Конечные статусы: никуда
        ALLOWED.put(COMPLETED, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(CANCELLED_BY_CLIENT, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(CANCELLED_BY_DRIVER, EnumSet.noneOf(OrderStatus.class));
        ALLOWED.put(NO_DRIVER_FOUND, EnumSet.noneOf(OrderStatus.class));
    }

    private OrderStatusRules() {
    }

    // true, если из статуса from можно перейти в статус to
    public static boolean canMove(OrderStatus from, OrderStatus to) {
        if (from == null || to == null) {
            return false;
        }
        return ALLOWED.get(from).contains(to);
    }
}