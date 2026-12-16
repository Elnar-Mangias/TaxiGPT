package kg.taxigpt.taxi_gpt.web;

import jakarta.servlet.http.HttpSession;
import kg.taxigpt.taxi_gpt.client.ClientOrderService;
import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.OrderType;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import kg.taxigpt.taxi_gpt.map.Route;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Адреса клиента: заказ такси, активный заказ, история, отмена, оценка. */
@RestController
@RequestMapping("/api/client")
public class ClientController {

    private final ClientOrderService clientOrderService;
    private final OrderService orderService;
    private final JdbcTemplate jdbc;
    private final RoadRouteService roads;

    public ClientController(ClientOrderService clientOrderService,
                            OrderService orderService,
                            JdbcTemplate jdbc,
                            RoadRouteService roads) {
        this.clientOrderService = clientOrderService;
        this.orderService = orderService;
        this.jdbc = jdbc;
        this.roads = roads;
    }

    // ---------- Входные данные (JSON) ----------
    public record PointDto(Double lat, Double lon) {}

    public record OrderRequest(String type, PointDto from, PointDto to, List<PointDto> stops) {}

    public record ReviewRequest(Integer stars) {}

    /** Ошибка с HTTP-кодом (401, 403, 404). */
    private static class HttpError extends RuntimeException {
        final HttpStatus status;
        HttpError(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ---------- Адреса ----------

    @GetMapping("/me")
    public Map<String, Object> me(HttpSession session) {
        long clientId = currentClientId(session);
        String name;
        try {
            // Допущение: таблица users, колонки id и name
            name = jdbc.queryForObject("SELECT name FROM users WHERE id = ?", String.class, clientId);
        } catch (DataAccessException e) {
            name = "Клиент";
        }
        return Map.of("id", clientId, "name", name == null ? "Клиент" : name);
    }

    @PostMapping("/estimate")
    public Map<String, Object> estimate(@RequestBody OrderRequest req, HttpSession session) {
        currentClientId(session);
        Point a = toPoint(req.from(), "Укажите точку «Откуда»");
        Point b = toPoint(req.to(), "Укажите точку «Куда»");
        ClientOrderService.PriceEstimate est =
                clientOrderService.estimate(a, b, toPoints(req.stops()));
        return Map.of("distanceKm", est.distanceKm(), "price", est.price());
    }

    /** Путь по дорогам: A -> остановки -> B (точки для линии на карте). */
    @PostMapping("/route")
    public Map<String, Object> route(@RequestBody OrderRequest req, HttpSession session) {
        currentClientId(session);
        List<Point> pts = new ArrayList<>();
        pts.add(toPoint(req.from(), "Укажите точку «Откуда»"));
        pts.addAll(toPoints(req.stops()));
        pts.add(toPoint(req.to(), "Укажите точку «Куда»"));

        List<double[]> line = new ArrayList<>();
        line.add(new double[]{pts.get(0).lat(), pts.get(0).lon()});
        double total = 0;
        for (int i = 0; i + 1 < pts.size(); i++) {
            Route r = roads.shortestPath(pts.get(i), pts.get(i + 1))
                    .orElseThrow(() -> new IllegalArgumentException("Нет пути по дорогам между выбранными точками"));
            total += r.lengthM();
            for (Point p : r.points()) {
                line.add(new double[]{p.lat(), p.lon()});
            }
        }
        Point last = pts.get(pts.size() - 1);
        line.add(new double[]{last.lat(), last.lon()});
        return Map.of("points", line, "lengthM", total);
    }

    @PostMapping("/orders")
    public ResponseEntity<Map<String, Object>> createOrder(@RequestBody OrderRequest req,
                                                            HttpSession session) {
        long clientId = currentClientId(session);
        OrderType type = toType(req.type());
        Point a = toPoint(req.from(), "Укажите точку «Откуда»");
        Point b = toPoint(req.to(), "Укажите точку «Куда»");
        long id = clientOrderService.createClientOrder(clientId, type, a, b, toPoints(req.stops()));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("orderId", id));
    }

    @GetMapping("/orders/active")
    public Object active(HttpSession session) {
        long clientId = currentClientId(session);
        var activeId = clientOrderService.activeOrderId(clientId);
        if (activeId.isEmpty()) {
            return Map.of("active", false);
        }
        return clientOrderService.liveView(activeId.get());
    }

    @GetMapping("/orders")
    public List<ClientOrderService.ClientOrderRow> history(HttpSession session) {
        return clientOrderService.getClientOrders(currentClientId(session));
    }

    @PostMapping("/orders/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable long id, HttpSession session) {
        checkOwner(id, currentClientId(session));
        clientOrderService.cancelByClient(id);
        return Map.of("ok", true);
    }

    @PostMapping("/orders/{id}/review")
    public Map<String, Object> review(@PathVariable long id,
                                      @RequestBody ReviewRequest req,
                                      HttpSession session) {
        checkOwner(id, currentClientId(session));
        if (req == null || req.stars() == null) {
            throw new IllegalArgumentException("Укажите оценку от 1 до 5");
        }
        clientOrderService.submitReview(id, req.stars());
        return Map.of("ok", true);
    }

    // ---------- Вспомогательное ----------

    /** id клиента из сессии; если нет - 401. */
    private long currentClientId(HttpSession session) {
        Object v = session.getAttribute(AuthController.SESSION_USER_ID);
        if (v == null) {
            throw new HttpError(HttpStatus.UNAUTHORIZED, "Нужно войти");
        }
        return ((Number) v).longValue();
    }

    /** Заказ должен существовать и принадлежать этому клиенту. */
    private void checkOwner(long orderId, long clientId) {
        Order order = orderService.getOrder(orderId)
                .orElseThrow(() -> new HttpError(HttpStatus.NOT_FOUND, "Заказ не найден"));
        if (clientId != order.clientId()) {
            throw new HttpError(HttpStatus.FORBIDDEN, "Нет доступа");
        }
    }

    private Point toPoint(PointDto p, String message) {
        if (p == null || p.lat() == null || p.lon() == null) {
            throw new IllegalArgumentException(message);
        }
        return new Point(p.lat(), p.lon());
    }

    private List<Point> toPoints(List<PointDto> list) {
        List<Point> result = new ArrayList<>();
        if (list != null) {
            for (PointDto p : list) {
                result.add(toPoint(p, "Неверные координаты остановки"));
            }
        }
        return result;
    }

    private OrderType toType(String type) {
        if (type == null) {
            throw new IllegalArgumentException("Выберите тип заказа");
        }
        try {
            return OrderType.valueOf(type.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Неизвестный тип заказа: " + type);
        }
    }

    // ---------- Ошибки (только для этого контроллера) ----------

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String, String>> rulesError(RuntimeException e) {
        return ResponseEntity.badRequest().body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> badJson(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "Неверные данные запроса"));
    }

    @ExceptionHandler(HttpError.class)
    public ResponseEntity<Map<String, String>> httpError(HttpError e) {
        return ResponseEntity.status(e.status).body(Map.of("error", e.getMessage()));
    }
}
