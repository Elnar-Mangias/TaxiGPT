package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.map.CarAutopilotService;
import kg.taxigpt.taxi_gpt.rating.DispatchService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;

/** Owns the server-side DEMO switch and its explicitly marked data lifecycle. */
@Service
public class DemoService {

    public record Status(boolean enabled, boolean runtimeEnabled, boolean recoveryRequired,
                         String error, long demoUsers, long demoOrders) {}

    private static final String SETTING_LOCK_SQL =
            "SELECT value FROM settings WHERE key='demo_enabled' FOR UPDATE";

    private final JdbcTemplate jdbc;
    private final EventService eventService;
    private final SettingsService settings;
    private final DemoRuntimeGate runtimeGate;
    private final CarAutopilotService autopilot;
    private final DispatchService dispatchService;
    private final DemoClientService demoClientService;
    private final DemoFleetService demoFleetService;
    private final DemoDriverBehaviorService demoDriverBehaviorService;
    private final DemoSelectionService demoSelectionService;
    private volatile String lastError;

    public DemoService(JdbcTemplate jdbc, EventService eventService, SettingsService settings,
                       DemoRuntimeGate runtimeGate, CarAutopilotService autopilot,
                       DispatchService dispatchService, DemoClientService demoClientService,
                       DemoFleetService demoFleetService, DemoDriverBehaviorService demoDriverBehaviorService,
                       DemoSelectionService demoSelectionService) {
        this.jdbc = jdbc;
        this.eventService = eventService;
        this.settings = settings;
        this.runtimeGate = runtimeGate;
        this.autopilot = autopilot;
        this.dispatchService = dispatchService;
        this.demoClientService = demoClientService;
        this.demoFleetService = demoFleetService;
        this.demoDriverBehaviorService = demoDriverBehaviorService;
        this.demoSelectionService = demoSelectionService;
    }

    public Status status() {
        boolean persisted = settings.isDemoEnabled();
        boolean runtime = runtimeGate.isEnabled();
        String error = lastError;
        boolean recoveryRequired = error != null || persisted != runtime;
        return new Status(persisted, runtime, recoveryRequired, error,
                count("SELECT COUNT(*) FROM users WHERE is_demo=true"),
                count("SELECT COUNT(*) FROM orders WHERE is_demo=true"));
    }

    /** Enables the runtime only after the database transaction commits. */
    @Transactional
    public synchronized void enable() {
        if (lastError != null) {
            throw new IllegalStateException("Очистка DEMO не завершена; повторное включение заблокировано");
        }
        BigDecimal value = lockPersistedState();
        if (isOn(value)) {
            if (!runtimeGate.isEnabled()) {
                throw new IllegalStateException("Требуется восстановление состояния DEMO");
            }
            return;
        }
        if (runtimeGate.isEnabled()) {
            throw new IllegalStateException("Состояние DEMO рассинхронизировано; сначала выполните DEMO OFF");
        }
        if (count("SELECT COUNT(*) FROM orders WHERE is_demo=true") != 0) {
            throw new IllegalStateException("Найдены старые DEMO-заказы; сначала выполните DEMO OFF для безопасной очистки");
        }

        demoClientService.ensureAccount();
        demoFleetService.ensureFleet();
        if (count("SELECT COUNT(*) FROM users WHERE is_demo=true") != DemoFleetService.FLEET_SIZE + 1
                || count("SELECT COUNT(*) FROM users WHERE is_demo=true AND role='CLIENT'") != 1) {
            throw new IllegalStateException("DEMO содержит лишние или неоднозначные аккаунты; включение отменено");
        }
        jdbc.update("UPDATE settings SET value=1 WHERE key='demo_enabled'");
        eventService.log(EventType.DEMO_STARTED, null, null, null, "DEMO включён администратором");
        afterCommit(() -> {
            lastError = null;
            runtimeGate.enable();
        });
    }

    /** Fences and stops DEMO work first, then cleans and persists OFF atomically. */
    @Transactional
    public synchronized void disable() {
        try (DemoRuntimeGate.Fence ignored = runtimeGate.fenceOff()) {
            try {
                // tick() and this cleanup are synchronized by the autopilot. It continues to run real rides.
                demoDriverBehaviorService.stopAll();
                autopilot.clearDemoMovements();
                dispatchService.cancelDemoTasks();
                demoSelectionService.clear();

                BigDecimal value = lockPersistedState();
                lockDemoOwnershipRoots();
                validateDemoOwnershipBoundary();
                deleteDemoOwnedRows();
                jdbc.update("UPDATE settings SET value=0 WHERE key='demo_enabled'");
                if (isOn(value)) {
                    eventService.log(EventType.DEMO_STOPPED, null, null, null, "DEMO выключён администратором");
                }
                afterCommit(() -> lastError = null);
            } catch (RuntimeException e) {
                // The DB transaction rolls back. Keep runtime DEMO fenced and require a successful retry.
                lastError = safeMessage(e);
                throw e;
            }
        }
    }

    public boolean isPersistentlyEnabled() {
        return settings.isDemoEnabled();
    }

    public boolean isRuntimeEnabled() {
        return runtimeGate.isEnabled();
    }

    private BigDecimal lockPersistedState() {
        return jdbc.query(SETTING_LOCK_SQL,
                        (rs, rowNum) -> rs.getBigDecimal(1))
                .stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Не найдена настройка demo_enabled"));
    }

    private void validateDemoOwnershipBoundary() {
        requireNoRows("DEMO-пользователь имеет связь с реальным заказом",
                "SELECT 1 FROM orders o "
                        + "JOIN users c ON c.id=o.client_id "
                        + "LEFT JOIN users d ON d.id=o.driver_id "
                        + "WHERE o.is_demo=false AND (c.is_demo=true OR d.is_demo=true) LIMIT 1");
        requireNoRows("DEMO-заказ связан с обычным пользователем или водителем",
                "SELECT 1 FROM orders o "
                        + "JOIN users c ON c.id=o.client_id "
                        + "LEFT JOIN users d ON d.id=o.driver_id "
                        + "WHERE o.is_demo=true AND (c.is_demo=false OR (o.driver_id IS NOT NULL AND d.is_demo=false)) LIMIT 1");
        requireNoRows("DEMO-пользователь имеет административную роль",
                "SELECT 1 FROM users WHERE is_demo=true AND role='ADMIN' LIMIT 1");
        requireNoRows("Предложение DEMO-водителя связано с реальным заказом или наоборот",
                "SELECT 1 FROM offers f JOIN orders o ON o.id=f.order_id "
                        + "JOIN users d ON d.id=f.driver_id "
                        + "WHERE (o.is_demo=false AND d.is_demo=true) OR (o.is_demo=true AND d.is_demo=false) LIMIT 1");
        requireNoRows("Отзыв пересекает границу DEMO и реальных данных",
                "SELECT 1 FROM reviews r JOIN orders o ON o.id=r.order_id "
                        + "JOIN users c ON c.id=r.client_id JOIN users d ON d.id=r.driver_id "
                        + "WHERE (o.is_demo=false AND (c.is_demo=true OR d.is_demo=true)) "
                        + "OR (o.is_demo=true AND (c.is_demo=false OR d.is_demo=false "
                        + "OR r.client_id<>o.client_id OR r.driver_id<>o.driver_id)) LIMIT 1");
        requireNoRows("Финансовая запись связывает DEMO-водителя с реальным заказом",
                "SELECT 1 FROM earnings e JOIN users d ON d.id=e.driver_id "
                        + "JOIN orders o ON o.id=e.order_id "
                        + "WHERE (d.is_demo=true AND o.is_demo=false) "
                        + "OR (d.is_demo=false AND o.is_demo=true) LIMIT 1");
    }

    private void lockDemoOwnershipRoots() {
        // Lock explicit owners before checking cross-boundary links. FK inserts that target these
        // rows wait until cleanup commits, so a new real order cannot slip between validation and delete.
        jdbc.query("SELECT id FROM users WHERE is_demo=true ORDER BY id FOR UPDATE",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {});
        jdbc.query("SELECT d.user_id FROM drivers d JOIN users u ON u.id=d.user_id "
                        + "WHERE u.is_demo=true ORDER BY d.user_id FOR UPDATE OF d",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {});
        jdbc.query("SELECT id FROM orders WHERE is_demo=true ORDER BY id FOR UPDATE",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {});
    }

    private void deleteDemoOwnedRows() {
        // Each child is selected through an explicitly marked owner or an explicitly marked order.
        jdbc.update("DELETE FROM offers f WHERE EXISTS (SELECT 1 FROM orders o WHERE o.id=f.order_id AND o.is_demo=true) "
                + "OR EXISTS (SELECT 1 FROM users u WHERE u.id=f.driver_id AND u.is_demo=true)");
        jdbc.update("DELETE FROM reviews r WHERE EXISTS (SELECT 1 FROM orders o WHERE o.id=r.order_id AND o.is_demo=true)");
        jdbc.update("DELETE FROM earnings e WHERE EXISTS (SELECT 1 FROM users u WHERE u.id=e.driver_id AND u.is_demo=true) "
                + "OR EXISTS (SELECT 1 FROM orders o WHERE o.id=e.order_id AND o.is_demo=true)");
        jdbc.update("DELETE FROM shifts s WHERE EXISTS (SELECT 1 FROM users u WHERE u.id=s.driver_id AND u.is_demo=true)");
        jdbc.update("DELETE FROM notifications n WHERE EXISTS (SELECT 1 FROM users u WHERE u.id=n.user_id AND u.is_demo=true)");
        jdbc.update("DELETE FROM orders WHERE is_demo=true");
        jdbc.update("DELETE FROM drivers d WHERE EXISTS (SELECT 1 FROM users u WHERE u.id=d.user_id AND u.is_demo=true)");
        jdbc.update("DELETE FROM users WHERE is_demo=true");
        // order_stops and order_status_history cascade only from the just-deleted DEMO orders.
        // events are intentionally preserved; the existing FK sets their deleted order_id to NULL.
    }

    private void requireNoRows(String message, String sql) {
        Boolean found = jdbc.query(sql, (ResultSetExtractor<Boolean>) rs -> rs.next());
        if (Boolean.TRUE.equals(found)) {
            throw new IllegalStateException(message + "; очистка отменена");
        }
    }

    private long count(String sql) {
        Long count = jdbc.queryForObject(sql, Long.class);
        return count == null ? 0 : count;
    }

    private static boolean isOn(BigDecimal value) {
        if (BigDecimal.ZERO.compareTo(value) == 0) return false;
        if (BigDecimal.ONE.compareTo(value) == 0) return true;
        throw new IllegalStateException("Настройка demo_enabled должна быть 0 или 1");
    }

    private static void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private static String safeMessage(RuntimeException error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) return "Не удалось безопасно очистить DEMO";
        return message.length() > 300 ? message.substring(0, 300) : message;
    }
}
