package kg.taxigpt.taxi_gpt.driver;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class NotificationService {

    // Уведомление пользователю
    public record Notification(long id, long userId, String type, String text,
                               boolean read, LocalDateTime createdAt) {
    }

    private final JdbcTemplate jdbc;

    public NotificationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Создать уведомление
    public void notify(long userId, String type, String text) {
        jdbc.update("insert into notifications (user_id, type, text) values (?, ?, ?)",
                userId, type, text);
    }

    // Непрочитанные уведомления пользователя (старые первыми)
    public List<Notification> unread(long userId) {
        return jdbc.query(
                "select id, user_id, type, text, is_read, created_at from notifications "
                        + "where user_id = ? and is_read = false order by id",
                (rs, i) -> new Notification(
                        rs.getLong("id"),
                        rs.getLong("user_id"),
                        rs.getString("type"),
                        rs.getString("text"),
                        rs.getBoolean("is_read"),
                        rs.getTimestamp("created_at").toLocalDateTime()),
                userId);
    }

    // Отметить прочитанным
    public void markRead(long notificationId) {
        int n = jdbc.update("update notifications set is_read = true where id = ?", notificationId);
        if (n == 0) {
            throw new IllegalArgumentException("Уведомление не найдено");
        }
    }
}