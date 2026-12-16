package kg.taxigpt.taxi_gpt.core;

public enum OrderStatus {
    SEARCHING,
    OFFERED,
    DRIVER_EN_ROUTE,
    IN_PROGRESS,
    WAITING_AT_STOP,
    COMPLETED,
    CANCELLED_BY_CLIENT,
    CANCELLED_BY_DRIVER,
    NO_DRIVER_FOUND
}