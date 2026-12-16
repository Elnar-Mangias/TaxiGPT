package kg.taxigpt.taxi_gpt.core;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Transactional
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DemoServiceTest {

    @Autowired DemoService demoService;
    @Autowired DemoRuntimeGate runtimeGate;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbc;

    @Test
    @Order(1)
    void cleanupDeletesOnlyExplicitDemoRowsAndKeepsVirtualRealDataAndHistory() {
        String suffix = Long.toUnsignedString(System.nanoTime());
        long realVirtualClient = createUser("real_virtual_" + suffix, Role.CLIENT, true, false);
        long realDriver = createUser("real_driver_" + suffix, Role.DRIVER, false, false);
        long demoClient = createUser("demo_client_" + suffix, Role.CLIENT, false, true);
        long demoDriver = createUser("demo_driver_" + suffix, Role.DRIVER, false, true);

        long realOrder = createOrder(realVirtualClient, realDriver, false);
        long demoOrder = createOrder(demoClient, demoDriver, true);
        jdbc.update("INSERT INTO order_stops (order_id,seq,lat,lon) VALUES (?,1,42.1,74.1)", demoOrder);
        jdbc.update("INSERT INTO order_status_history (order_id,status) VALUES (?,'COMPLETED')", demoOrder);
        jdbc.update("INSERT INTO order_status_history (order_id,status) VALUES (?,'COMPLETED')", realOrder);
        jdbc.update("INSERT INTO offers (order_id,driver_id) VALUES (?,?)", demoOrder, demoDriver);
        jdbc.update("INSERT INTO reviews (order_id,driver_id,client_id,stars) VALUES (?,?,?,5)",
                demoOrder, demoDriver, demoClient);
        jdbc.update("INSERT INTO reviews (order_id,driver_id,client_id,stars) VALUES (?,?,?,4)",
                realOrder, realDriver, realVirtualClient);
        jdbc.update("INSERT INTO earnings (driver_id,order_id,kind,amount) VALUES (?,?,'RIDE',100)",
                demoDriver, demoOrder);
        jdbc.update("INSERT INTO earnings (driver_id,order_id,kind,amount) VALUES (?,?,'RIDE',200)",
                realDriver, realOrder);
        jdbc.update("INSERT INTO notifications (user_id,type,text) VALUES (?,'DEMO_TEST','demo')", demoClient);
        jdbc.update("INSERT INTO notifications (user_id,type,text) VALUES (?,'REAL_TEST','real')", realVirtualClient);
        jdbc.update("INSERT INTO events (type,order_id,text) VALUES ('ORDER_CREATED',?,'demo event')", demoOrder);
        jdbc.update("INSERT INTO events (type,order_id,text) VALUES ('ORDER_CREATED',?,'real event')", realOrder);

        demoService.disable();

        assertEquals(0, count("SELECT COUNT(*) FROM users WHERE id IN (?,?)", demoClient, demoDriver));
        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE id=?", demoOrder));
        assertEquals(0, count("SELECT COUNT(*) FROM offers WHERE order_id=?", demoOrder));
        assertEquals(0, count("SELECT COUNT(*) FROM reviews WHERE order_id=?", demoOrder));
        assertEquals(0, count("SELECT COUNT(*) FROM earnings WHERE driver_id=?", demoDriver));
        assertEquals(0, count("SELECT COUNT(*) FROM notifications WHERE user_id=?", demoClient));
        assertEquals(0, count("SELECT COUNT(*) FROM order_status_history WHERE order_id=?", demoOrder));
        assertEquals(0, count("SELECT COUNT(*) FROM order_stops WHERE order_id=?", demoOrder));

        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND is_virtual=true AND is_demo=false", realVirtualClient));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE id=? AND is_demo=false", realOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM reviews WHERE order_id=?", realOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM earnings WHERE order_id=?", realOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM order_status_history WHERE order_id=?", realOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM notifications WHERE user_id=?", realVirtualClient));
        assertEquals(1, count("SELECT COUNT(*) FROM events WHERE text='demo event' AND order_id IS NULL"));
        assertEquals(1, count("SELECT COUNT(*) FROM events WHERE text='real event' AND order_id=?", realOrder));
        assertFalse(demoService.status().enabled());
    }

    @Test
    @Order(2)
    void enableRejectsStaleDemoOrdersInsteadOfReusingOldProcesses() {
        String suffix = Long.toUnsignedString(System.nanoTime());
        long demoClient = createUser("stale_demo_client_" + suffix, Role.CLIENT, false, true);
        long staleOrder = createOrder(demoClient, null, true);

        assertThrows(IllegalStateException.class, () -> demoService.enable());

        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE id=? AND is_demo=true", staleOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE id=? AND is_demo=true", demoClient));
        assertFalse(runtimeGate.isEnabled());
        assertFalse(demoService.status().enabled());
    }

    @Test
    @Order(3)
    void realOrderUsingDemoDriverAbortsCleanupAndBlocksReenable() {
        String suffix = Long.toUnsignedString(System.nanoTime());
        long realClient = createUser("boundary_client_" + suffix, Role.CLIENT, false, false);
        long demoClient = createUser("boundary_demo_client_" + suffix, Role.CLIENT, false, true);
        long demoDriver = createUser("boundary_demo_driver_" + suffix, Role.DRIVER, true, true);
        long realOrder = createOrder(realClient, demoDriver, false);
        long demoOrder = createOrder(demoClient, null, true);
        jdbc.update("INSERT INTO order_stops (order_id,seq,lat,lon) VALUES (?,1,42.1,74.1)", demoOrder);
        jdbc.update("UPDATE settings SET value=1 WHERE key='demo_enabled'");
        runtimeGate.enable();
        long stopEventsBefore = count("SELECT COUNT(*) FROM events WHERE type='DEMO_STOPPED'");

        assertThrows(IllegalStateException.class, () -> demoService.disable());

        assertEquals(2, count("SELECT COUNT(*) FROM users WHERE id IN (?,?) AND is_demo=true", demoClient, demoDriver));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE id=? AND is_demo=true", demoOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM order_stops WHERE order_id=?", demoOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE id=? AND is_demo=false", realOrder));
        assertEquals(1, count("SELECT COUNT(*) FROM settings WHERE key='demo_enabled' AND value=1"));
        assertEquals(stopEventsBefore, count("SELECT COUNT(*) FROM events WHERE type='DEMO_STOPPED'"));
        assertFalse(runtimeGate.isEnabled());
        assertTrue(demoService.status().recoveryRequired());
        assertThrows(IllegalStateException.class, () -> demoService.enable());
    }

    private long createUser(String login, Role role, boolean isVirtual, boolean isDemo) {
        long id = userService.register(login, "test-password", role, login, isVirtual);
        jdbc.update("UPDATE users SET is_demo=? WHERE id=?", isDemo, id);
        return id;
    }

    private long createOrder(long clientId, Long driverId, boolean isDemo) {
        return jdbc.queryForObject(
                "INSERT INTO orders (client_id,driver_id,type,status,from_lat,from_lon,to_lat,to_lon,is_demo) "
                        + "VALUES (?,?,'PASSENGER','COMPLETED',42.0,74.0,42.1,74.1,?) RETURNING id",
                Long.class, clientId, driverId, isDemo);
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }
}
