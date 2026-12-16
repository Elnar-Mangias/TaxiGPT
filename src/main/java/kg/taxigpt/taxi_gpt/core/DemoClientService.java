package kg.taxigpt.taxi_gpt.core;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Creates the dedicated DEMO client from deployment configuration. */
@Service
public class DemoClientService {

    private final UserService users;
    private final String login;
    private final String password;

    public DemoClientService(UserService users,
                             @Value("${taxigpt.demo.client.login:}") String login,
                             @Value("${taxigpt.demo.client.password:}") String password) {
        this.users = users;
        this.login = login;
        this.password = password;
    }

    public void ensureAccount() {
        if (login == null || login.isBlank() || password == null || password.isBlank()) {
            throw new IllegalStateException("Для DEMO задайте TAXIGPT_DEMO_CLIENT_LOGIN и TAXIGPT_DEMO_CLIENT_PASSWORD");
        }
        users.createDemoUserIfMissing(login, password, Role.CLIENT, "DEMO-клиент", false);
    }
}
