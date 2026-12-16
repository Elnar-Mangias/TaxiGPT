package kg.taxigpt.taxi_gpt.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** A restart never resumes DEMO processes implicitly; it safely transitions stale ON to OFF. */
@Component
public class DemoStartupRecovery implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoStartupRecovery.class);
    private final DemoService demoService;

    public DemoStartupRecovery(DemoService demoService) {
        this.demoService = demoService;
    }

    @Override
    public void run(ApplicationArguments args) {
        try {
            if (demoService.isPersistentlyEnabled()) {
                log.warn("DEMO was enabled before restart; applying fail-closed cleanup");
                demoService.disable();
            }
        } catch (RuntimeException e) {
            // Keep the application and real-trip services available while DEMO remains fenced.
            log.error("DEMO startup recovery failed; runtime remains disabled and an admin retry is required", e);
        }
    }
}
