package kg.taxigpt.taxi_gpt.driver;

import kg.taxigpt.taxi_gpt.core.Point;
import kg.taxigpt.taxi_gpt.core.SettingsService;
import kg.taxigpt.taxi_gpt.map.RoadRouteService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

@Service
public class PostService {

    private final JdbcTemplate jdbc;
    private final SettingsService settings;
    private final NotificationService notifications;
    private final RoadRouteService roads;

    public PostService(JdbcTemplate jdbc, SettingsService settings,
                       NotificationService notifications, RoadRouteService roads) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.notifications = notifications;
        this.roads = roads;
    }

    // ---------- Стиль работы ----------

    @Transactional
    public void setStyle(long driverId, String style) {
        if (!"FIX".equals(style) && !"FREE".equals(style)) {
            throw new IllegalArgumentException("Стиль должен быть FIX или FREE");
        }
        checkDriver(driverId);
        LocalDate today = LocalDate.now();
        if ("FIX".equals(style)) {
            int n = count("select count(*) from shifts where driver_id = ? and shift_date >= ? "
                    + "and status in ('BOOKED','ACTIVE')", driverId, sql(today));
            if (n == 0) {
                throw new IllegalStateException("Чтобы стать «фиксом», сначала запишитесь на пост");
            }
        } else {
            int n = count("select count(*) from shifts where driver_id = ? and shift_date = ? "
                    + "and status = 'ACTIVE'", driverId, sql(today));
            if (n > 0) {
                throw new IllegalStateException("Нельзя перейти на свободный режим во время смены на посту");
            }
        }
        jdbc.update("update drivers set style = ? where user_id = ?", style, driverId);
    }

    // ---------- Запись на пост за день вперёд ----------

    @Transactional
    public long signUpForPost(long driverId, long zoneId, LocalDate date) {
        if (date == null || !date.isAfter(LocalDate.now())) {
            throw new IllegalArgumentException("Запись возможна минимум за день");
        }
        checkDriver(driverId);
        if (count("select count(*) from zones where id = ?", zoneId) == 0) {
            throw new IllegalArgumentException("Пост не найден");
        }
        if (count("select count(*) from shifts where zone_id = ? and shift_date = ? "
                + "and status in ('BOOKED','ACTIVE')", zoneId, sql(date)) > 0) {
            throw new IllegalStateException("Пост уже занят");
        }
        if (count("select count(*) from shifts where driver_id = ? and shift_date = ?",
                driverId, sql(date)) > 0) {
            throw new IllegalStateException("У водителя уже есть смена на эту дату");
        }
        Long id = jdbc.queryForObject(
                "insert into shifts (driver_id, zone_id, shift_date) values (?, ?, ?) returning id",
                Long.class, driverId, zoneId, sql(date));
        jdbc.update("update drivers set style = 'FIX' where user_id = ?", driverId);
        return id;
    }

    // ---------- Начало смены ----------

    @Transactional
    public void startShift(long driverId) {
        int n = jdbc.update("update shifts set status = 'ACTIVE' "
                        + "where driver_id = ? and shift_date = ? and status = 'BOOKED'",
                driverId, sql(LocalDate.now()));
        if (n == 0) {
            throw new IllegalStateException("На сегодня нет запланированной смены");
        }
        jdbc.update("update drivers set is_online = true where user_id = ?", driverId);
    }

// ---------- Конец смены, оклад ----------
@Transactional
public BigDecimal finishShift(long driverId) {
    int n = jdbc.update("update shifts set status = 'DONE' "
                    + "where driver_id = ? and shift_date = ? and status = 'ACTIVE'",
            driverId, sql(LocalDate.now()));
    if (n == 0) {
        throw new IllegalStateException("Нет активной смены для завершения");
    }
    BigDecimal salary = money(settings.getNumber("fix_salary_per_day"));
    jdbc.update("insert into earnings (driver_id, kind, amount, note) values (?, 'SALARY', ?, ?)",
            driverId, salary, "Оклад за пост");
    return salary;
}

    // ---------- Уход с поста ----------

    @Transactional
    public void leavePost(long driverId) {
        LocalDate today = LocalDate.now();
        List<Long> zoneIds = jdbc.queryForList(
                "select zone_id from shifts where driver_id = ? and shift_date = ? and status = 'ACTIVE'",
                Long.class, driverId, sql(today));
        if (zoneIds.isEmpty()) {
            throw new IllegalStateException("Нет активной смены, с поста уходить не откуда");
        }
        long zoneId = zoneIds.get(0);

        jdbc.update("update shifts set status = 'LEFT' "
                + "where driver_id = ? and shift_date = ? and status = 'ACTIVE'", driverId, sql(today));
        BigDecimal penalty = money(settings.getNumber("post_leave_penalty")).negate();
        jdbc.update("insert into earnings (driver_id, kind, amount, note) values (?, 'PENALTY', ?, ?)",
                driverId, penalty, "Уход с поста");
        jdbc.update("update drivers set is_online = false where user_id = ?", driverId);

        notifyReplacements(driverId, zoneId, today);
    }

    // Уведомляем до 3 ближайших возможных замен
    private void notifyReplacements(long leaverId, long zoneId, LocalDate today) {
        var zone = jdbc.queryForMap("select name, lat, lon from zones where id = ?", zoneId);
        String zoneName = (String) zone.get("name");
        Point zonePoint = new Point(((Number) zone.get("lat")).doubleValue(),
                ((Number) zone.get("lon")).doubleValue());

        List<Candidate> candidates = new ArrayList<>();
        jdbc.query("select d.user_id, d.lat, d.lon from drivers d "
                        + "where d.is_online = true and d.is_busy = false "
                        + "and d.lat is not null and d.lon is not null and d.user_id <> ? "
                        + "and not exists (select 1 from shifts s where s.driver_id = d.user_id "
                        + "and s.shift_date = ? and s.status in ('ACTIVE','BOOKED'))",
                rs -> {
                    double dist = roads.roadDistanceMeters(
                            new Point(rs.getDouble("lat"), rs.getDouble("lon")), zonePoint);
                    if (!Double.isNaN(dist)) {
                        candidates.add(new Candidate(rs.getLong("user_id"), dist));
                    }
                }, leaverId, sql(today));

        candidates.sort(Comparator.comparingDouble(Candidate::distance).thenComparingLong(Candidate::id));

        String bonus = BigDecimal.valueOf(settings.getNumber("post_replacement_bonus"))
                .stripTrailingZeros().toPlainString();
        String text = "Освободился пост «" + zoneName + "»: оклад и бонус " + bonus + " сом. Займите пост";
        for (int i = 0; i < Math.min(3, candidates.size()); i++) {
            notifications.notify(candidates.get(i).id(), "POST_FREE", text);
        }
    }

    // ---------- Замена на пустом посту ----------

    @Transactional
    public void takePost(long driverId, long zoneId) {
        LocalDate today = LocalDate.now();
        checkDriver(driverId);
        if (count("select count(*) from zones where id = ?", zoneId) == 0) {
            throw new IllegalArgumentException("Пост не найден");
        }
        int left = count("select count(*) from shifts where zone_id = ? and shift_date = ? and status = 'LEFT'",
                zoneId, sql(today));
        int taken = count("select count(*) from shifts where zone_id = ? and shift_date = ? "
                + "and status in ('BOOKED','ACTIVE')", zoneId, sql(today));
        if (left == 0 || taken > 0) {
            throw new IllegalStateException("Пост не свободен");
        }
        if (count("select count(*) from shifts where driver_id = ? and shift_date = ?",
                driverId, sql(today)) > 0) {
            throw new IllegalStateException("У водителя уже есть смена на сегодня");
        }
        jdbc.update("insert into shifts (driver_id, zone_id, shift_date, status) values (?, ?, ?, 'ACTIVE')",
                driverId, zoneId, sql(today));
        jdbc.update("update drivers set style = 'FIX', is_online = true where user_id = ?", driverId);
        BigDecimal bonus = money(settings.getNumber("post_replacement_bonus"));
        jdbc.update("insert into earnings (driver_id, kind, amount, note) values (?, 'BONUS', ?, ?)",
                driverId, bonus, "Замена на посту");
    }

    // ---------- Вспомогательное ----------

    private record Candidate(long id, double distance) {
    }

    private void checkDriver(long driverId) {
        if (count("select count(*) from drivers where user_id = ?", driverId) == 0) {
            throw new IllegalArgumentException("Водитель не найден");
        }
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static java.sql.Date sql(LocalDate date) {
        return java.sql.Date.valueOf(date);
    }
}