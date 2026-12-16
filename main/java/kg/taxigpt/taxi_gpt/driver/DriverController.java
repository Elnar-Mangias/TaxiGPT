package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.client.PriceService;
import kg.taxigpt.taxi_gpt.core.Order;
import kg.taxigpt.taxi_gpt.core.OrderService;
import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.rating.RatingLevelService;
import kg.taxigpt.taxi_gpt.web.AuthController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// API личного кабинета водителя.
@RestController
@RequestMapping("/api/driver")
public class DriverController {
    private final JdbcTemplate jdbc;
    private final OfferService offerService;
    private final TripService tripService;
    private final EarningsService earningsService;
    private final OrderService orderService;
    private final PriceService priceService;
    private final RatingLevelService ratingLevelService;

    public DriverController(JdbcTemplate jdbc,
                            OfferService offerService,
                            TripService tripService,
                            EarningsService earningsService,
                            OrderService orderService,
                            PriceService priceService,
                            RatingLevelService ratingLevelService) {
        this.jdbc = jdbc;
        this.offerService = offerService;
        this.tripService = tripService;
        this.earningsService = earningsService;
        this.orderService = orderService;
        this.priceService = priceService;
        this.ratingLevelService = ratingLevelService;
    }

    @GetMapping("/me")
    public ResponseEntity<?> me(HttpServletRequest request) {
        Long driverId = driverId(request);
        if (driverId == null) return unauthorized();

        List<Map<String, Object>> rows = jdbc.query(
                "SELECT u.name, d.rating, d.style, d.is_online, d.is_busy, d.lat, d.lon " +
                        "FROM drivers d JOIN users u ON u.id=d.user_id WHERE d.user_id=?",
                (rs, rowNum) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", driverId);
                    m.put("name", rs.getString("name"));
                    int rating = rs.getInt("rating");
                    m.put("rating", rating);
                    m.put("level", ratingLevelService.getLevel(rating));
                    m.put("style", rs.getString("style"));
                    m.put("online", rs.getBoolean("is_online"));
                    m.put("busy", rs.getBoolean("is_busy"));
                    m.put("lat", rs.getObject("lat"));
                    m.put("lon", rs.getObject("lon"));
                    return m;
                }, driverId);
        if (rows.isEmpty()) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error("Профиль водителя не найден"));
        return ResponseEntity.ok(rows.get(0));
    }

    @PostMapping("/position")
    public ResponseEntity<?> position(HttpServletRequest request, @RequestBody Map<String, Object> body) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        double lat = number(body.get("lat"));
        double lon = number(body.get("lon"));
        Point point = tripService.setPosition(id, lat, lon);
        return ResponseEntity.ok(Map.of("lat", point.lat(), "lon", point.lon()));
    }

    @PostMapping("/online")
    public ResponseEntity<?> online(HttpServletRequest request) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        tripService.goOnline(id);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @PostMapping("/offline")
    public ResponseEntity<?> offline(HttpServletRequest request) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        tripService.goOffline(id);
        return ResponseEntity.ok(Map.of("ok", true));
    }

    @GetMapping("/offer")
    public ResponseEntity<?> offer(HttpServletRequest request) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        return ResponseEntity.ok(offerService.currentOffer(id).<Object>map(v -> v).orElseGet(() -> Map.of("offer", false)));
    }

    @PostMapping("/offers/{offerId}/answer")
    public ResponseEntity<?> answerOffer(HttpServletRequest request,
                                         @PathVariable long offerId,
                                         @RequestBody Map<String, Object> body) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM offers WHERE id=? AND driver_id=?", Integer.class, offerId, id);
        if (count == null || count == 0) return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error("Это предложение принадлежит другому водителю"));
        boolean accepted = Boolean.parseBoolean(String.valueOf(body.get("accepted")));
        return ResponseEntity.ok(Map.of("applied", offerService.answerOffer(offerId, accepted)));
    }

    @GetMapping("/order")
    public ResponseEntity<?> order(HttpServletRequest request) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        Optional<Long> activeId = tripService.activeOrderId(id);
        if (activeId.isEmpty()) return ResponseEntity.ok(Map.of("active", false));
        Optional<Order> found = orderService.getOrder(activeId.get());
        if (found.isEmpty()) return ResponseEntity.ok(Map.of("active", false));
        Order order = found.get();
        if (order.driverId() == null || order.driverId().longValue() != id) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error("Заказ принадлежит другому водителю"));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("active", true);
        result.put("orderId", order.id());
        result.put("status", order.status().name());
        result.put("statusText", statusText(order.status().name()));
        result.put("type", order.type().name());
        result.put("from", order.from());
        result.put("to", order.to());
        result.put("stops", jdbc.query("SELECT lat, lon FROM order_stops WHERE order_id=? ORDER BY seq",
                (rs, rowNum) -> Map.of("lat", rs.getDouble("lat"), "lon", rs.getDouble("lon")), order.id()));
        result.put("price", priceService.calculatePrice(order.id()));
        result.put("clientName", jdbc.query("SELECT name FROM users WHERE id=?", rs -> rs.next() ? rs.getString(1) : "Клиент", order.clientId()));
        return ResponseEntity.ok(result);
    }

    @PostMapping("/orders/{id}/pickup")
    public ResponseEntity<?> pickup(HttpServletRequest request, @PathVariable long id) {
        if (!ownsOrder(request, id)) return ownershipFailure(request, id);
        tripService.pickUpClient(id);
        return ok();
    }

    @PostMapping("/orders/{id}/wait")
    public ResponseEntity<?> waitAtStop(HttpServletRequest request, @PathVariable long id) {
        if (!ownsOrder(request, id)) return ownershipFailure(request, id);
        tripService.startWaiting(id);
        return ok();
    }

    @PostMapping("/orders/{id}/resume")
    public ResponseEntity<?> resume(HttpServletRequest request, @PathVariable long id) {
        if (!ownsOrder(request, id)) return ownershipFailure(request, id);
        tripService.resumeTrip(id);
        return ok();
    }

    @PostMapping("/orders/{id}/finish")
    public ResponseEntity<?> finish(HttpServletRequest request, @PathVariable long id) {
        if (!ownsOrder(request, id)) return ownershipFailure(request, id);
        BigDecimal price = tripService.finishTrip(id);
        return ResponseEntity.ok(Map.of("price", price));
    }

    @PostMapping("/orders/{id}/cancel")
    public ResponseEntity<?> cancel(HttpServletRequest request, @PathVariable long id) {
        if (!ownsOrder(request, id)) return ownershipFailure(request, id);
        offerService.cancelByDriver(id);
        return ok();
    }

    @GetMapping("/earnings")
    public ResponseEntity<?> earnings(HttpServletRequest request) {
        Long id = driverId(request);
        if (id == null) return unauthorized();
        return ResponseEntity.ok(earningsService.getDriverEarnings(id));
    }

    // Проверка заказа всегда делается по ID водителя из сессии.
    private boolean ownsOrder(HttpServletRequest request, long orderId) {
        Long driverId = driverId(request);
        if (driverId == null) return false;
        Optional<Order> order = orderService.getOrder(orderId);
        if (order.isEmpty()) throw new OrderNotFoundException();
        return order.get().driverId() != null && order.get().driverId().longValue() == driverId;
    }

    private ResponseEntity<?> ownershipFailure(HttpServletRequest request, long orderId) {
        if (driverId(request) == null) return unauthorized();
        if (orderService.getOrder(orderId).isEmpty()) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("Заказ не найден"));
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(error("Заказ принадлежит другому водителю"));
    }

    private Long driverId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute(AuthController.SESSION_USER_ID);
        return value instanceof Number n ? n.longValue() : null;
    }

    private String statusText(String status) {
        return switch (status) {
            case "DRIVER_EN_ROUTE" -> "Едем к клиенту";
            case "IN_PROGRESS" -> "Везём клиента";
            case "WAITING_AT_STOP" -> "Ожидание на остановке";
            case "COMPLETED" -> "Поездка завершена";
            default -> status;
        };
    }

    private double number(Object value) {
        if (value instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(value)); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Укажите корректные координаты"); }
    }

    private ResponseEntity<?> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(error("Нужно войти"));
    }

    private ResponseEntity<?> ok() { return ResponseEntity.ok(Map.of("ok", true)); }
    private Map<String, Object> error(String message) { return Map.of("error", message); }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ResponseEntity<Map<String, Object>> handleRuleError(RuntimeException e) {
        return ResponseEntity.badRequest().body(error(e.getMessage() == null ? "Операция невозможна" : e.getMessage()));
    }

    @ExceptionHandler(OrderNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(OrderNotFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(error("Заказ не найден"));
    }

    private static class OrderNotFoundException extends RuntimeException { }
}
