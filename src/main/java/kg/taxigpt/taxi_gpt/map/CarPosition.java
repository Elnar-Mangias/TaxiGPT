package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;

/**
 * Положение машины на маршруте в заданный момент.
 *
 * @param point          где машина
 * @param arrived        true, если машина доехала до конца маршрута
 * @param traveledMeters сколько метров пройдено от начала маршрута
 */
public record CarPosition(Point point, boolean arrived, double traveledMeters) {
}