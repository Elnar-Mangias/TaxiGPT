package kg.taxigpt.taxi_gpt.core;

import kg.taxigpt.taxi_gpt.map.CarAutopilotService;
import kg.taxigpt.taxi_gpt.web.MapController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "taxigpt.demo.client.login=stage3-demo-client",
        "taxigpt.demo.client.password=stage3-test-password",
        "taxigpt.autopilot.enabled=false"
})
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class DemoFleetServiceTest {

    @Autowired DemoFleetService fleet;
    @Autowired DemoClientService demoClient;
    @Autowired UserService users;
    @Autowired JdbcTemplate jdbc;
    @Autowired DemoRuntimeGate runtimeGate;
    @Autowired CarAutopilotService autopilot;
    @Autowired MapController mapController;

    @Test
    void provisionsExactlyTwentyExplicitVirtualDriversAndConfiguredClientIdempotently() {
        long realDriver = users.register("stage3-real-map-" + System.nanoTime(), "test-password",
                Role.DRIVER, "Real map driver");
        jdbc.update("UPDATE drivers SET is_online=true, lat=42.875, lon=74.612 WHERE user_id=?", realDriver);
        demoClient.ensureAccount();
        fleet.ensureFleet();

        assertEquals(1, count("SELECT COUNT(*) FROM users WHERE login='stage3-demo-client' "
                + "AND role='CLIENT' AND is_demo=true AND is_virtual=false"));
        assertTrue(users.login("stage3-demo-client", "stage3-test-password").isPresent());
        assertEquals(20, count("SELECT COUNT(*) FROM users WHERE role='DRIVER' AND is_demo=true AND is_virtual=true"));
        assertEquals(20, count("SELECT COUNT(*) FROM drivers d JOIN users u ON u.id=d.user_id "
                + "WHERE u.role='DRIVER' AND u.is_demo=true AND u.is_virtual=true "
                + "AND d.is_online=true AND d.is_busy=false AND d.lat IS NOT NULL AND d.lon IS NOT NULL"));

        List<String> before = jdbc.query("SELECT d.user_id || ':' || d.lat || ':' || d.lon "
                        + "FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.is_demo=true ORDER BY d.user_id",
                (rs, row) -> rs.getString(1));
        fleet.ensureFleet();
        assertEquals(20, count("SELECT COUNT(*) FROM users WHERE role='DRIVER' AND is_demo=true"));
        assertEquals(before, jdbc.query("SELECT d.user_id || ':' || d.lat || ':' || d.lon "
                        + "FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.is_demo=true ORDER BY d.user_id",
                (rs, row) -> rs.getString(1)));

        runtimeGate.enable();
        try {
            List<Map<String, Object>> allVisible = mapController.cars();
            List<Map<String, Object>> visible = allVisible.stream()
                    .filter(car -> Boolean.TRUE.equals(car.get("isDemo"))).toList();
            assertEquals(20, visible.size());
            assertTrue(visible.stream().allMatch(car -> car.get("vehicle") instanceof String));
            assertTrue(allVisible.stream().anyMatch(car -> ((Number) car.get("id")).longValue() == realDriver
                    && Boolean.FALSE.equals(car.get("isDemo"))), "Online real drivers must remain visible with DEMO enabled");

            autopilot.tick();
            assertEquals(before, jdbc.query("SELECT d.user_id || ':' || d.lat || ':' || d.lon "
                            + "FROM drivers d JOIN users u ON u.id=d.user_id WHERE u.is_demo=true ORDER BY d.user_id",
                    (rs, row) -> rs.getString(1)), "Free demo vehicles must keep their fixed coordinates");
        } finally {
            runtimeGate.disable();
        }
    }

    @Test
    void roleChangesCannotTurnOffDemoOwnership() {
        long id = users.createDemoUserIfMissing("stage3-demo-role", "test-password", Role.CLIENT, "Demo", false);
        assertThrows(IllegalStateException.class, () -> users.changeRole(id, Role.DRIVER));
        assertEquals("CLIENT", jdbc.queryForObject("SELECT role FROM users WHERE id=?", String.class, id));
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }
}
