package kg.taxigpt.taxi_gpt.core;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * При каждом старте приложения проверяет, что админ существует.
 * Если нет, создаёт. Логин, пароль и имя берутся из настроек
 * app.admin.* (если их нет, подставляются значения по умолчанию).
 */
@Component
public class AdminInitializer implements ApplicationRunner {

    private final UserService userService;
    private final String login;
    private final String password;
    private final String name;

    public AdminInitializer(UserService userService,
                            @Value("${app.admin.login:admin}") String login,
                            @Value("${app.admin.password:admin1234}") String password,
                            @Value("${app.admin.name:Администратор}") String name) {
        this.userService = userService;
        this.login = login;
        this.password = password;
        this.name = name;
    }

    @Override
    public void run(ApplicationArguments args) {
        // Повторный запуск безопасен: если админ уже есть, ничего не меняется
        userService.createAdminIfMissing(login, password, name);
    }
}