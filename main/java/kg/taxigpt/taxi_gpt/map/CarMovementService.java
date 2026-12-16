package kg.taxigpt.taxi_gpt.map;

import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Считает, где находится машина на маршруте в заданный момент времени.
 */
@Service
public class CarMovementService {

    private final SettingsService settings;

    public CarMovementService(SettingsService settings) {
        this.settings = settings;
    }

    /** Позиция со скоростью из настроек (demo_car_speed_kmh). */
    public CarPosition positionAt(Route route, LocalDateTime startTime, LocalDateTime now) {
        double speedKmh = settings.getNumber("demo_car_speed_kmh");
        return positionAt(route, startTime, now, speedKmh);
    }

    /** Позиция при заданной скорости (км/ч). */
    public CarPosition positionAt(Route route, LocalDateTime startTime, LocalDateTime now, double speedKmh) {
        // --- проверка входных данных ---
        if (route == null) {
            throw new IllegalArgumentException("Маршрут не задан (route = null)");
        }
        List<Point> pts = route.points();
        if (pts == null || pts.isEmpty()) {
            throw new IllegalArgumentException("В маршруте нет ни одной точки");
        }
        if (startTime == null || now == null) {
            throw new IllegalArgumentException("Время старта и текущее время должны быть заданы");
        }
        if (Double.isNaN(speedKmh) || speedKmh <= 0) {
            throw new IllegalArgumentException("Скорость должна быть больше нуля, получено: " + speedKmh);
        }

        // --- длины отрезков по гаверсинусу ---
        int n = pts.size();
        double[] seg = new double[Math.max(n - 1, 0)];
        double total = 0.0;
        for (int i = 0; i < n - 1; i++) {
            Point a = pts.get(i);
            Point b = pts.get(i + 1);
            seg[i] = RoadGraphBuilder.haversine(a.lat(), a.lon(), b.lat(), b.lon());
            total += seg[i];
        }

        Point first = pts.get(0);
        Point last = pts.get(n - 1);

        // одна точка или маршрут нулевой длины: сразу на месте
        if (n == 1 || total <= 0.0) {
            return new CarPosition(last, true, 0.0);
        }

        // до старта и ровно в момент старта: стоим в первой точке
        long elapsedMs = Duration.between(startTime, now).toMillis();
        if (elapsedMs <= 0) {
            return new CarPosition(first, false, 0.0);
        }

        // пройденный путь = скорость (м/с) * секунды (с долями)
        double traveled = (speedKmh / 3.6) * (elapsedMs / 1000.0);

        // доехали до конца или дальше
        if (traveled >= total) {
            return new CarPosition(last, true, total);
        }

        // ищем отрезок, на котором сейчас машина
        double passed = 0.0;
        for (int i = 0; i < n - 1; i++) {
            double len = seg[i];
            if (len <= 0.0) {
                continue; // дубли точек пропускаем
            }
            if (passed + len >= traveled) {
                double t = (traveled - passed) / len; // доля отрезка от 0 до 1
                Point a = pts.get(i);
                Point b = pts.get(i + 1);
                Point p = new Point(
                        a.lat() + (b.lat() - a.lat()) * t,
                        a.lon() + (b.lon() - a.lon()) * t);
                return new CarPosition(p, false, traveled);
            }
            passed += len;
        }

        // страховка от ошибок округления
        return new CarPosition(last, false, traveled);
    }
}