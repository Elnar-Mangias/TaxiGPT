package kg.taxigpt.taxi_gpt.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** Read-only queries used by the administrative console. */
@Service
public class AdminService {

    public record Page<T>(List<T> items, long total, int page, int size) {}

    public record UserRow(long id, String login, Role role, String name,
                          boolean isVirtual, boolean isDemo, LocalDateTime createdAt) {}

    public record DriverRow(long id, String login, String name, int rating, String style,
                            boolean online, boolean busy, Double lat, Double lon,
                            boolean isVirtual, boolean isDemo, String vehicle) {}

    public record OrderRow(long id, String clientLogin, String clientName,
                           String driverLogin, String driverName, OrderType type,
                           OrderStatus status, BigDecimal price, LocalDateTime createdAt, boolean isDemo,
                           boolean driverIsDemo, String driverVehicle, String driverSelectionReason) {}

    public record Overview(long users, long clients, long drivers, long admins,
                           long onlineDrivers, long busyDrivers, long orders,
                           long activeOrders, long completedOrders, long cancelledOrders,
                           BigDecimal totalEarnings) {}

    private final JdbcTemplate jdbc;
    private final DemoSelectionService demoSelectionService;

    public AdminService(JdbcTemplate jdbc, DemoSelectionService demoSelectionService) {
        this.jdbc = jdbc;
        this.demoSelectionService = demoSelectionService;
    }

    public Overview overview() {
        List<Overview> rows = jdbc.query(
                "SELECT (SELECT COUNT(*) FROM users WHERE is_demo=false) AS users, "
                        + "(SELECT COUNT(*) FROM users WHERE role='CLIENT' AND is_demo=false) AS clients, "
                        + "(SELECT COUNT(*) FROM users WHERE role='DRIVER' AND is_demo=false) AS drivers, "
                        + "(SELECT COUNT(*) FROM users WHERE role='ADMIN' AND is_demo=false) AS admins, "
                        + "(SELECT COUNT(*) FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.role='DRIVER' AND u.is_demo=false AND d.is_online) AS online_drivers, "
                        + "(SELECT COUNT(*) FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.role='DRIVER' AND u.is_demo=false AND d.is_busy) AS busy_drivers, "
                        + "(SELECT COUNT(*) FROM orders WHERE is_demo=false) AS orders, "
                        + "(SELECT COUNT(*) FROM orders WHERE is_demo=false AND status IN ('SEARCHING','OFFERED','DRIVER_EN_ROUTE','IN_PROGRESS','WAITING_AT_STOP')) AS active_orders, "
                        + "(SELECT COUNT(*) FROM orders WHERE is_demo=false AND status='COMPLETED') AS completed_orders, "
                        + "(SELECT COUNT(*) FROM orders WHERE is_demo=false AND status IN ('CANCELLED_BY_CLIENT','CANCELLED_BY_DRIVER','NO_DRIVER_FOUND')) AS cancelled_orders, "
                        + "(SELECT COALESCE(SUM(e.amount),0) FROM earnings e JOIN users d ON d.id=e.driver_id "
                        + "LEFT JOIN orders o ON o.id=e.order_id WHERE d.is_demo=false AND (o.id IS NULL OR o.is_demo=false)) AS total_earnings",
                (rs, row) -> new Overview(rs.getLong("users"), rs.getLong("clients"),
                        rs.getLong("drivers"), rs.getLong("admins"), rs.getLong("online_drivers"),
                        rs.getLong("busy_drivers"), rs.getLong("orders"), rs.getLong("active_orders"),
                        rs.getLong("completed_orders"), rs.getLong("cancelled_orders"),
                        rs.getBigDecimal("total_earnings")));
        return rows.get(0);
    }

    public Page<UserRow> users(String search, Role role, int page, int size) {
        String term = likeTerm(search);
        String roleName = role == null ? null : role.name();
        long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM users WHERE (CAST(? AS varchar) IS NULL OR role = ?) "
                        + "AND (CAST(? AS varchar) IS NULL OR login ILIKE ? OR name ILIKE ?)",
                Long.class, roleName, roleName, term, term, term);
        List<UserRow> items = jdbc.query(
                "SELECT id, login, role, name, is_virtual, is_demo, created_at FROM users "
                + "WHERE (CAST(? AS varchar) IS NULL OR role = ?) "
                + "AND (CAST(? AS varchar) IS NULL OR login ILIKE ? OR name ILIKE ?) "
                        + "ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new UserRow(rs.getLong("id"), rs.getString("login"),
                        Role.valueOf(rs.getString("role")), rs.getString("name"),
                        rs.getBoolean("is_virtual"), rs.getBoolean("is_demo"), rs.getTimestamp("created_at").toLocalDateTime()),
                roleName, roleName, term, term, term, size, (long) page * size);
        return new Page<>(items, total, page, size);
    }

    public Page<DriverRow> drivers(String search, int page, int size) {
        String term = likeTerm(search);
        long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM drivers d JOIN users u ON u.id=d.user_id "
                        + "WHERE u.role='DRIVER' AND (CAST(? AS varchar) IS NULL OR u.login ILIKE ? OR u.name ILIKE ?)",
                Long.class, term, term, term);
        List<DriverRow> items = jdbc.query(
                "SELECT u.id,u.login,u.name,u.is_virtual,u.is_demo,d.rating,d.style,d.is_online,d.is_busy,d.lat,d.lon "
                        + "FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.role='DRIVER' "
                        + "AND (CAST(? AS varchar) IS NULL OR u.login ILIKE ? OR u.name ILIKE ?) "
                        + "ORDER BY u.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> new DriverRow(rs.getLong("id"), rs.getString("login"), rs.getString("name"),
                        rs.getInt("rating"), rs.getString("style"), rs.getBoolean("is_online"),
                        rs.getBoolean("is_busy"), (Double) rs.getObject("lat"), (Double) rs.getObject("lon"),
                        rs.getBoolean("is_virtual"), rs.getBoolean("is_demo"),
                        rs.getBoolean("is_demo") ? DemoFleetService.vehicleForLogin(rs.getString("login")) : null),
                term, term, term, size, (long) page * size);
        return new Page<>(items, total, page, size);
    }

    public Page<OrderRow> orders(OrderStatus status, OrderType type, String search, int page, int size) {
        String term = likeTerm(search);
        String statusName = status == null ? null : status.name();
        String typeName = type == null ? null : type.name();
        String where = " FROM orders o JOIN users c ON c.id=o.client_id "
                + "LEFT JOIN users d ON d.id=o.driver_id "
                + "WHERE (CAST(? AS varchar) IS NULL OR o.status=?) "
                + "AND (CAST(? AS varchar) IS NULL OR o.type=?) "
                + "AND (CAST(? AS varchar) IS NULL OR CAST(o.id AS text) ILIKE ? OR c.login ILIKE ? OR c.name ILIKE ? "
                + "OR d.login ILIKE ? OR d.name ILIKE ?)";
        long total = jdbc.queryForObject("SELECT COUNT(*)" + where, Long.class,
                statusName, statusName, typeName, typeName, term, term, term, term, term, term);
        List<OrderRow> items = jdbc.query(
                "SELECT o.id,c.login AS client_login,c.name AS client_name,d.id AS driver_id,d.login AS driver_login,d.name AS driver_name,d.is_demo AS driver_is_demo,"
                        + "o.type,o.status,o.price,o.created_at,o.is_demo" + where
                        + " ORDER BY o.created_at DESC,o.id DESC LIMIT ? OFFSET ?",
                (rs, row) -> {
                    long id = rs.getLong("id");
                    long rawDriverId = rs.getLong("driver_id");
                    Long driverId = rs.wasNull() ? null : rawDriverId;
                    boolean isDemo = rs.getBoolean("is_demo");
                    String driverLogin = rs.getString("driver_login");
                    boolean driverIsDemo = rs.getBoolean("driver_is_demo");
                    String vehicle = driverIsDemo ? DemoFleetService.vehicleForLogin(driverLogin) : null;
                    String reason = isDemo && driverId != null
                            ? demoSelectionService.selection(id, driverId)
                                .map(DemoSelectionService.Selection::reason).orElse(null)
                            : null;
                    return new OrderRow(id, rs.getString("client_login"), rs.getString("client_name"),
                            driverLogin, rs.getString("driver_name"), OrderType.valueOf(rs.getString("type")),
                            OrderStatus.valueOf(rs.getString("status")), rs.getBigDecimal("price"),
                            rs.getTimestamp("created_at").toLocalDateTime(), isDemo, driverIsDemo, vehicle, reason);
                },
                statusName, statusName, typeName, typeName, term, term, term, term, term, term,
                size, (long) page * size);
        return new Page<>(items, total, page, size);
    }

    private static String likeTerm(String search) {
        return search == null || search.isBlank() ? null : "%" + search.trim() + "%";
    }
}
