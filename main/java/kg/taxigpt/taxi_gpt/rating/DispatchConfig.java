package kg.taxigpt.taxi_gpt.rating;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

// Планировщик для таймеров диспетчера (ждём ответ водителя)
@Configuration
public class DispatchConfig {

    @Bean
    public ThreadPoolTaskScheduler dispatchScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);                      // два потока
        scheduler.setThreadNamePrefix("dispatch-");    // имена потоков dispatch-1, dispatch-2
        scheduler.setRemoveOnCancelPolicy(true);       // отменённые задачи сразу убираются из очереди
        scheduler.setDaemon(true);                     // потоки не мешают закрыть приложение
        return scheduler;
    }
}