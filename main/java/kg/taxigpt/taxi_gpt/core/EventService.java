package kg.taxigpt.taxi_gpt.core;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

// Общий журнал событий системы
@Service
public class EventService {

    private static final int MAX_TEXT = 300;        // длина колонки text
    private static final int MAX_BUCKETS = 100_000; // защита от гигантских графиков

    // Одна запись журнала
    public record EventRecord(long id, LocalDateTime createdAt, EventType type,
                              Long orderId, Long driverId, Long clientId, String text) {
    }

    // Один отрезок графика: начало и счётчики по ВСЕМ типам (нули тоже есть)
    public record ActivityBucket(LocalDateTime start, Map<EventType, Long> counts) {
    }

    private static final RowMapper<EventRecord> MAPPER = (rs, i) -> new EventRecord(
            rs.getLong("id"),
            rs.getTimestamp("created_at").toLocalDateTime(),
            EventType.valueOf(rs.getString("type")),
            rs.getObject("order_id", Long.class),
            rs.getObject("driver_id", Long.class),
            rs.getObject("client_id", Long.class),
            rs.getString("text"));

    private final JdbcTemplate jdbc;

    public EventService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Записать событие с текущим временем
    public void log(EventType type, Long orderId, Long driverId, Long clientId, String text) {
        log(type, orderId, driverId, clientId, text, LocalDateTime.now());
    }

    // Записать событие с указанным временем (для тестов и демо)
    public void log(EventType type, Long orderId, Long driverId, Long clientId,
                    String text, LocalDateTime at) {
        if (type == null) {
            throw new IllegalArgumentException("Не указан тип события");
        }
        if (text == null) {
            throw new IllegalArgumentException("Не указан текст события");
        }
        if (at == null) {
            throw new IllegalArgumentException("Не указано время события");
        }
        // Слишком длинный текст обрезаем, чтобы журнал не ломал основную работу
        String cut = text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) : text;

        // Типы параметров указаны явно, чтобы NULL в id не вызывал проблем
        jdbc.update(
                "INSERT INTO events (created_at, type, order_id, driver_id, client_id, text) "
                        + "VALUES (?, ?, ?, ?, ?, ?)",
                new Object[]{Timestamp.valueOf(at), type.name(), orderId, driverId, clientId, cut},
                new int[]{Types.TIMESTAMP, Types.VARCHAR, Types.BIGINT, Types.BIGINT,
                        Types.BIGINT, Types.VARCHAR});
    }

    // Последние события, новые первыми
    public List<EventRecord> latest(int limit) {
        if (limit < 1) {
            throw new IllegalArgumentException("limit должен быть не меньше 1");
        }
        return jdbc.query(
                "SELECT * FROM events ORDER BY created_at DESC, id DESC LIMIT ?",
                MAPPER, limit);
    }

    // События за промежуток (границы включительно), от старых к новым
    public List<EventRecord> between(LocalDateTime from, LocalDateTime to) {
        checkRange(from, to);
        return jdbc.query(
                "SELECT * FROM events WHERE created_at >= ? AND created_at <= ? "
                        + "ORDER BY created_at, id",
                MAPPER, Timestamp.valueOf(from), Timestamp.valueOf(to));
    }

// Сколько событий каждого типа за промежуток (типы без событий = 0)
public Map<EventType, Long> countByType(LocalDateTime from, LocalDateTime to) {
    checkRange(from, to);
    Map<EventType, Long> result = zeroCounts();
    jdbc.query(
            "SELECT type, count(*) AS cnt FROM events "
                    + "WHERE created_at >= ? AND created_at <= ? GROUP BY type",
            (RowCallbackHandler) rs -> {
                result.put(EventType.valueOf(rs.getString("type")), rs.getLong("cnt"));
            },
            Timestamp.valueOf(from), Timestamp.valueOf(to));
    return result;
}

    // Данные для графика: отрезки по bucketSeconds секунд, начиная с from.
    // Отрезок k = [from + k*bucketSeconds, следующий начало); последний включает границу to.
    // Отрезки без событий есть, с нулями.
    public List<ActivityBucket> activity(LocalDateTime from, LocalDateTime to, int bucketSeconds) {
        if (bucketSeconds <= 0) {
            throw new IllegalArgumentException("bucketSeconds должен быть больше 0");
        }
        checkRange(from, to);

        // Сколько отрезков нужно (минимум 1)
        Duration total = Duration.between(from, to);
        long whole = total.getSeconds() / bucketSeconds;
        boolean exact = total.getSeconds() % bucketSeconds == 0 && total.getNano() == 0;
        final long count = Math.max(1, exact ? whole : whole + 1);
        if (count > MAX_BUCKETS) {
            throw new IllegalArgumentException("Слишком много отрезков: " + count);
        }

        List<ActivityBucket> result = new ArrayList<>();
        for (long k = 0; k < count; k++) {
            result.add(new ActivityBucket(from.plusSeconds(k * bucketSeconds), zeroCounts()));
        }

        // Раскладываем события по отрезкам
        jdbc.query(
                "SELECT created_at, type FROM events WHERE created_at >= ? AND created_at <= ?",
                (RowCallbackHandler) rs -> {
                    LocalDateTime at = rs.getTimestamp("created_at").toLocalDateTime();
                    EventType type = EventType.valueOf(rs.getString("type"));
                    long offset = Duration.between(from, at).getSeconds();
                    // Событие ровно на границе to попадает в последний отрезок
                    int index = (int) Math.min(offset / bucketSeconds, count - 1);
                    result.get(index).counts().merge(type, 1L, Long::sum);
                },
                Timestamp.valueOf(from), Timestamp.valueOf(to));
        return result;
    }

    // Карта со всеми типами и нулями
    private static Map<EventType, Long> zeroCounts() {
        Map<EventType, Long> map = new EnumMap<>(EventType.class);
        for (EventType t : EventType.values()) {
            map.put(t, 0L);
        }
        return map;
    }

    // Проверка промежутка
    private static void checkRange(LocalDateTime from, LocalDateTime to) {
        if (from == null || to == null) {
            throw new IllegalArgumentException("Не указана граница времени");
        }
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from позже to");
        }
    }
}