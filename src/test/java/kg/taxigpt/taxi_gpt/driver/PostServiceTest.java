package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.Role;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.core.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class PostServiceTest {

    private static final AtomicLong COUNTER = new AtomicLong(System.nanoTime());

    @Autowired PostService postService;
    @Autowired NotificationService notificationService;
    @Autowired ZoneService zoneService;
    @Autowired UserService userService;
    @Autowired SettingsService settings;
    @Autowired JdbcTemplate jdbc;

    private final LocalDate today = LocalDate.now();
    private final LocalDate tomorrow = today.plusDays(1);
    private List<ZoneService.Zone> zones;

    @BeforeEach
    void setUp() {
        // Чистим чужие смены и онлайн (всё откатится после теста)
        jdbc.update("delete from shifts where shift_date >= ?", Date.valueOf(today));
        jdbc.update("update drivers set is_online = false");
        zones = zoneService.listZones();
    }

    // ---------- помощники ----------

    private long newDriver() {
        return userService.register("drv" + COUNTER.incrementAndGet(), "pass1234",
                Role.DRIVER, "Тест Водитель");
    }

    private void putOnline(long driverId, ZoneService.Zone z) {
        jdbc.update("update drivers set lat = ?, lon = ?, is_online = true, is_busy = false where user_id = ?",
                z.lat(), z.lon(), driverId);
    }

    private void insertShift(long driverId, long zoneId, LocalDate date, String status) {
        jdbc.update("insert into shifts (driver_id, zone_id, shift_date, status) values (?, ?, ?, ?)",
                driverId, zoneId, Date.valueOf(date), status);
    }

    private String shiftStatus(long driverId, LocalDate date) {
        return jdbc.queryForObject("select status from shifts where driver_id = ? and shift_date = ?",
                String.class, driverId, Date.valueOf(date));
    }

    private String style(long driverId) {
        return jdbc.queryForObject("select style from drivers where user_id = ?", String.class, driverId);
    }

    private boolean online(long driverId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select is_online from drivers where user_id = ?", Boolean.class, driverId));
    }

    private BigDecimal sum(long driverId, String kind) {
        return jdbc.queryForObject("select coalesce(sum(amount), 0) from earnings "
                + "where driver_id = ? and kind = ?", BigDecimal.class, driverId, kind);
    }

    private void assertMoney(double expected, BigDecimal actual) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo(actual), "Сумма: " + actual);
    }

    private int postFreeCount(long userId) {
        return (int) notificationService.unread(userId).stream()
                .filter(n -> n.type().equals("POST_FREE")).count();
    }

    // ---------- запись на пост ----------

    @Test
    void signUpTodayForbiddenTomorrowAllowed() {
        long d = newDriver();
        long zoneId = zones.get(0).id();
        assertThrows(IllegalArgumentException.class, () -> postService.signUpForPost(d, zoneId, today));
        long shiftId = postService.signUpForPost(d, zoneId, tomorrow);
        assertTrue(shiftId > 0);
        assertEquals("FIX", style(d));
        assertEquals("BOOKED", shiftStatus(d, tomorrow));
    }
    @Test
    void cannotSignUpForBusyPost() {
        long a = newDriver();
        long b = newDriver();
        long zoneId = zones.get(0).id();
        postService.signUpForPost(a, zoneId, tomorrow);
        assertThrows(IllegalStateException.class, () -> postService.signUpForPost(b, zoneId, tomorrow));
    }

    @Test
    void cannotTakeTwoPostsOnSameDay() {
        long d = newDriver();
        postService.signUpForPost(d, zones.get(0).id(), tomorrow);
        assertThrows(IllegalStateException.class,
                () -> postService.signUpForPost(d, zones.get(1).id(), tomorrow));
    }

    // ---------- начало и конец смены ----------

    @Test
    void startAndFinishShift() {
        long d = newDriver();
        assertThrows(IllegalStateException.class, () -> postService.startShift(d));
        insertShift(d, zones.get(0).id(), today, "BOOKED");

        postService.startShift(d);
        assertEquals("ACTIVE", shiftStatus(d, today));
        assertTrue(online(d));

        BigDecimal salary = postService.finishShift(d);
        assertMoney(settings.getNumber("fix_salary_per_day"), salary);
        assertEquals("DONE", shiftStatus(d, today));
        assertMoney(settings.getNumber("fix_salary_per_day"), sum(d, "SALARY"));
    }

    // ---------- уход с поста ----------

    @Test
    void leavePostWithoutActiveShiftFails() {
        long d = newDriver();
        assertThrows(IllegalStateException.class, () -> postService.leavePost(d));
    }

    @Test
    void leavePostPenalizesAndNotifiesNearestSuitable() {
        ZoneService.Zone z = zones.get(0);
        long leaver = newDriver();
        insertShift(leaver, z.id(), today, "ACTIVE");
        putOnline(leaver, z);

        // 4 подходящих (уведомят только 3), ближайший стоит прямо в точке поста
        long near = newDriver();  putOnline(near, z);
        long s1 = newDriver();    putOnline(s1, zones.get(1));
        long s2 = newDriver();    putOnline(s2, zones.get(2));
        long s3 = newDriver();    putOnline(s3, zones.get(3));

        // Неподходящие (стоят в точке поста, но их быть в списке не должно)
        long offline = newDriver();
        putOnline(offline, z);
        jdbc.update("update drivers set is_online = false where user_id = ?", offline);
        long noPos = newDriver();
        jdbc.update("update drivers set is_online = true, is_busy = false where user_id = ?", noPos);
        long busy = newDriver();
        putOnline(busy, z);
        jdbc.update("update drivers set is_busy = true where user_id = ?", busy);
        long active = newDriver();
        putOnline(active, z);
        insertShift(active, zones.get(1).id(), today, "ACTIVE");
        long booked = newDriver();
        putOnline(booked, z);
        insertShift(booked, zones.get(2).id(), today, "BOOKED");

        postService.leavePost(leaver);

        assertEquals("LEFT", shiftStatus(leaver, today));
        assertMoney(-settings.getNumber("post_leave_penalty"), sum(leaver, "PENALTY"));
        assertEquals("Уход с поста", jdbc.queryForObject(
                "select note from earnings where driver_id = ? and kind = 'PENALTY'", String.class, leaver));
        assertFalse(online(leaver));

        int notified = postFreeCount(near) + postFreeCount(s1) + postFreeCount(s2) + postFreeCount(s3);
        assertEquals(3, notified, "Должно уйти ровно 3 уведомления");
        assertEquals(1, postFreeCount(near), "Ближайший должен получить уведомление");
        assertTrue(notificationService.unread(near).get(0).text().contains(z.name()));

        assertEquals(0, postFreeCount(offline));
        assertEquals(0, postFreeCount(noPos));
        assertEquals(0, postFreeCount(busy));
        assertEquals(0, postFreeCount(active));
        assertEquals(0, postFreeCount(booked));
        assertEquals(0, postFreeCount(leaver));
    }

// ---------- замена ----------
@Test
void takePostOnlyAfterLeave() {
    ZoneService.Zone z = zones.get(0);
    long leaver = newDriver();
    long taker = newDriver();
    long other = newDriver();
    insertShift(leaver, z.id(), today, "ACTIVE");
    putOnline(leaver, z);

    // пока водитель на посту, пост не пустой
    assertThrows(IllegalStateException.class, () -> postService.takePost(taker, z.id()));

    postService.leavePost(leaver);
    postService.takePost(taker, z.id());

    assertEquals("ACTIVE", shiftStatus(taker, today));
    assertEquals("FIX", style(taker));
    assertTrue(online(taker));
    assertMoney(settings.getNumber("post_replacement_bonus"), sum(taker, "BONUS"));

    // теперь пост занят заменой: другой водитель взять не может
    assertThrows(IllegalStateException.class, () -> postService.takePost(other, z.id()));
}

    @Test
    void takePostThatWasNeverLeftFails() {
        long d = newDriver();
        assertThrows(IllegalStateException.class, () -> postService.takePost(d, zones.get(0).id()));
    }

    // ---------- стиль ----------

    @Test
    void setStyleRules() {
        long d = newDriver();
        assertThrows(IllegalArgumentException.class, () -> postService.setStyle(d, "XXX"));
        postService.setStyle(d, "FREE");
        assertEquals("FREE", style(d));
        assertThrows(IllegalStateException.class, () -> postService.setStyle(d, "FIX"));

        postService.signUpForPost(d, zones.get(0).id(), tomorrow);
        postService.setStyle(d, "FREE");
        assertEquals("FREE", style(d));
        postService.setStyle(d, "FIX");
        assertEquals("FIX", style(d));
    }

    @Test
    void cannotGoFreeDuringActiveShift() {
        long d = newDriver();
        insertShift(d, zones.get(0).id(), today, "ACTIVE");
        assertThrows(IllegalStateException.class, () -> postService.setStyle(d, "FREE"));
    }
}