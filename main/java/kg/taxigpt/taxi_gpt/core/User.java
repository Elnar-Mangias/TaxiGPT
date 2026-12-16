package kg.taxigpt.taxi_gpt.core;

import java.time.LocalDateTime;

/**
 * Пользователь системы. Хэш пароля сюда специально не кладём,
 * чтобы он не утёк в другие блоки и на страницы.
 */
public record User(
        long id,
        String login,
        Role role,
        String name,
        boolean isVirtual,
        LocalDateTime createdAt
) {
}