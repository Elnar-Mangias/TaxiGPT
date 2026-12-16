package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.UserService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class NotificationZoneServiceTest {

    @Autowired NotificationService notificationService;
    @Autowired ZoneService zoneService;
    @Autowired RoadRouteService roads;
    @Autowired UserService userService;

    @Test
    void notifyUnreadAndMarkRead() {
        long user = userService.register("ntf" + System.nanoTime(), "pass1234", Role.DRIVER, "Тест");
        notificationService.notify(user, "TEST", "Первое");
        notificationService.notify(user, "TEST", "Второе");

        List<NotificationService.Notification> list = notificationService.unread(user);
        assertEquals(2, list.size());
        assertEquals("Первое", list.get(0).text());
        assertEquals("TEST", list.get(0).type());
        assertFalse(list.get(0).read());
        assertNotNull(list.get(0).createdAt());

        notificationService.markRead(list.get(0).id());
        List<NotificationService.Notification> after = notificationService.unread(user);
        assertEquals(1, after.size());
        assertEquals("Второе", after.get(0).text());
    }

    @Test
    void zonesCreatedByInitializer() {
        List<ZoneService.Zone> zones = zoneService.listZones();
        assertEquals(5, zones.size());
        assertEquals("Пост 1", zones.get(0).name());
        assertEquals("Пост 5", zones.get(4).name());
    }

    @Test
    void zonePointsLieOnRoads() {
        for (ZoneService.Zone z : zoneService.listZones()) {
            var snap = roads.snapToRoad(z.lat(), z.lon());
            double shift = snap.shiftMeters();
            assertTrue(shift < 1.0, z.name() + ": сдвиг " + shift + " м");
        }
    }

    // Расстояние между точками по формуле гаверсинуса, метры
    private static double meters(double lat1, double lon1, double lat2, double lon2) {
        double r = 6371000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }
}