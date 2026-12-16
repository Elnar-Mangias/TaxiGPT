package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class CarMovementServiceTest {

    @Autowired
    private CarMovementService service;
    @Autowired
    private RoadRouteService routeService;
    @Autowired
    private SettingsService settings;

    // искусственный маршрут: A -> B (на север), B -> C (на восток), поворот в B
    private static final Point A = new Point(42.870, 74.600);
    private static final Point B = new Point(42.880, 74.600);
    private static final Point C = new Point(42.880, 74.610);
    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 1, 12, 0, 0);
    private static final double SPEED = 36.0; // 36 км/ч = ровно 10 м/с

    private static double d(Point p, Point q) {
        return RoadGraphBuilder.haversine(p.lat(), p.lon(), q.lat(), q.lon());
    }

    private final double l1 = d(A, B);
    private final double l2 = d(B, C);
    private final double total = l1 + l2;
    private final Route route = new Route(total, List.of(A, B, C));

    // момент времени, когда при 10 м/с пройдено meters метров
    private static LocalDateTime timeFor(double meters) {
        return START.plusNanos(Math.round(meters / 10.0 * 1000.0) * 1_000_000L);
    }

    // ожидаемая точка, посчитанная отдельно от сервиса
    private Point expected(double meters) {
        if (meters <= l1) {
            double t = meters / l1;
            return new Point(A.lat() + (B.lat() - A.lat()) * t, A.lon() + (B.lon() - A.lon()) * t);
        }
        double t = (meters - l1) / l2;
        return new Point(B.lat() + (C.lat() - B.lat()) * t, B.lon() + (C.lon() - B.lon()) * t);
    }

    private static void assertPoint(Point exp, Point act) {
        assertEquals(exp.lat(), act.lat(), 1e-6);
        assertEquals(exp.lon(), act.lon(), 1e-6);
    }

    @Test
    void beforeStartCarStandsAtFirstPoint() {
        CarPosition p = service.positionAt(route, START, START.minusSeconds(30), SPEED);
        assertEquals(A, p.point());
        assertFalse(p.arrived());
        assertEquals(0.0, p.traveledMeters(), 1e-9);
    }

    @Test
    void exactlyAtStartCarStandsAtFirstPoint() {
        CarPosition p = service.positionAt(route, START, START, SPEED);
        assertEquals(A, p.point());
        assertFalse(p.arrived());
        assertEquals(0.0, p.traveledMeters(), 1e-9);
    }

    @Test
    void halfWayOnFirstSegment() {
        double m = total / 2;
        CarPosition p = service.positionAt(route, START, timeFor(m), SPEED);
        assertPoint(expected(m), p.point());
        assertEquals(m, p.traveledMeters(), 0.01);
        assertFalse(p.arrived());
    }

    @Test
    void middleOfSecondSegment() {
        double m = l1 + l2 / 2;
        CarPosition p = service.positionAt(route, START, timeFor(m), SPEED);
        assertPoint(expected(m), p.point());
        assertEquals(m, p.traveledMeters(), 0.01);
        assertFalse(p.arrived());
    }

    @Test
    void atTheTurn() {
        CarPosition p = service.positionAt(route, START, timeFor(l1), SPEED);
        assertPoint(B, p.point());
        assertFalse(p.arrived());
    }

    @Test
    void exactlyAtEndCarArrived() {
        // берём момент чуть-чуть не раньше конца (округляем вверх до миллисекунды)
        long ms = (long) Math.ceil(total / 10.0 * 1000.0);
        CarPosition p = service.positionAt(route, START, START.plusNanos(ms * 1_000_000L), SPEED);
        assertEquals(C, p.point());
        assertTrue(p.arrived());
        assertEquals(total, p.traveledMeters(), 1e-6);
    }
    @Test
    void afterEndCarStaysAtLastPoint() {
        CarPosition p = service.positionAt(route, START, START.plusHours(1), SPEED);
        assertEquals(C, p.point());
        assertTrue(p.arrived());
        assertEquals(total, p.traveledMeters(), 1e-6);
    }

    @Test
    void doubleSpeedGivesDoubleDistance() {
        LocalDateTime now = START.plusSeconds(60);
        CarPosition slow = service.positionAt(route, START, now, 30.0);
        CarPosition fast = service.positionAt(route, START, now, 60.0);
        assertEquals(500.0, slow.traveledMeters(), 1e-6);
        assertEquals(2 * slow.traveledMeters(), fast.traveledMeters(), 1e-6);
        assertFalse(fast.arrived());
    }

    @Test
    void fractionsOfSecondCount() {
        // 36 км/ч = 10 м/с, 500 мс = 5 метров
        CarPosition p = service.positionAt(route, START, START.plusNanos(500_000_000L), SPEED);
        assertEquals(5.0, p.traveledMeters(), 1e-9);
    }

    @Test
    void threeArgumentVersionUsesSettingsSpeed() {
        LocalDateTime now = START.plusSeconds(45);
        CarPosition fromSettings = service.positionAt(route, START, now);
        CarPosition manual = service.positionAt(route, START, now, settings.getNumber("demo_car_speed_kmh"));
        assertEquals(manual, fromSettings);
    }

    @Test
    void singlePointRouteArrivesImmediately() {
        Route one = new Route(0.0, List.of(A));
        CarPosition p = service.positionAt(one, START, START.minusMinutes(5), SPEED);
        assertEquals(A, p.point());
        assertTrue(p.arrived());
        assertEquals(0.0, p.traveledMeters(), 1e-9);
    }

    @Test
    void zeroLengthRouteArrivesImmediately() {
        Route zero = new Route(0.0, List.of(A, A, A));
        CarPosition p = service.positionAt(zero, START, START, SPEED);
        assertEquals(A, p.point());
        assertTrue(p.arrived());
    }

    @Test
    void duplicatePointsDoNotBreakCalculation() {
        Route dup = new Route(total, List.of(A, A, B, B, B, C, C));
        double m = l1 + l2 / 3;
        CarPosition clean = service.positionAt(route, START, timeFor(m), SPEED);
        CarPosition withDup = service.positionAt(dup, START, timeFor(m), SPEED);
        assertPoint(clean.point(), withDup.point());
        assertEquals(clean.traveledMeters(), withDup.traveledMeters(), 1e-9);
        assertFalse(withDup.arrived());

        CarPosition atStart = service.positionAt(dup, START, START, SPEED);
        assertEquals(A, atStart.point());
        assertFalse(atStart.arrived());

        CarPosition atEnd = service.positionAt(dup, START, START.plusHours(1), SPEED);
        assertEquals(C, atEnd.point());
        assertTrue(atEnd.arrived());
    }

    @Test
    void nullRouteThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> service.positionAt(null, START, START, SPEED));
    }

    @Test
    void emptyPointListThrows() {
        Route empty = new Route(0.0, List.of());
        assertThrows(IllegalArgumentException.class,
                () -> service.positionAt(empty, START, START, SPEED));
    }

    @Test
    void zeroSpeedThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> service.positionAt(route, START, START.plusSeconds(10), 0));
    }

    @Test
    void negativeSpeedThrows() {
        assertThrows(IllegalArgumentException.class,
                () -> service.positionAt(route, START, START.plusSeconds(10), -5));
    }

    // ---------- реальная дорожная сеть ----------

    @Test
    void carStaysOnRoadsOnRealNetwork() {
        Random rnd = new Random(42);
        double speed = 30.0;
        int found = 0;

        for (int i = 0; i < 20; i++) {
            Point a = new Point(42.861 + rnd.nextDouble() * (42.888 - 42.861),
                    74.594 + rnd.nextDouble() * (74.631 - 74.594));
            Point b = new Point(42.861 + rnd.nextDouble() * (42.888 - 42.861),
                    74.594 + rnd.nextDouble() * (74.631 - 74.594));
            Optional<Route> opt = routeService.shortestPath(a, b);
            if (opt.isEmpty()) {
                continue; // пары без пути пропускаем
            }
            found++;
            Route r = opt.get();

            double totalSeconds = r.lengthM() / (speed / 3.6);
            double prev = -1.0;
            CarPosition last = null;

            for (int k = 0; k < 10; k++) {
                long ms = (long) Math.ceil(totalSeconds * 1000.0 * k / 9.0);
                if (k == 9) {
                    ms += 10; // небольшой запас, чтобы точно оказаться в конце
                }
                LocalDateTime now = START.plusNanos(ms * 1_000_000L);
                CarPosition p = service.positionAt(r, START, now, speed);

                double shift = routeService.snapToRoad(p.point().lat(), p.point().lon()).shiftMeters();
                assertTrue(shift < 1.0,
                        "Пара " + i + ", момент " + k + ": машина в " + shift + " м от дороги");
                assertTrue(p.traveledMeters() >= prev - 1e-9,
                        "Пара " + i + ", момент " + k + ": путь уменьшился");
                prev = p.traveledMeters();
                last = p;
            }
            assertNotNull(last);
            assertTrue(last.arrived(), "Пара " + i + ": в конце машина должна приехать");
        }

        assertTrue(found > 0, "Ни для одной из 20 пар не нашлась дорога");
    }
}