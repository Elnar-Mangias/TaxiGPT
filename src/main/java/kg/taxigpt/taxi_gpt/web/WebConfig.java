package kg.taxigpt.taxi_gpt.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

// Подключаем проверку доступа ко всем путям /api/**
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AccessService accessService;

    public WebConfig(AccessService accessService) {
        this.accessService = accessService;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AccessInterceptor(accessService)).addPathPatterns("/api/**");
    }
}

// Перехватчик запросов (лежит в этом же файле, чтобы файлов было не больше 6)
class AccessInterceptor implements HandlerInterceptor {

    private final AccessService accessService;

    AccessInterceptor(AccessService accessService) {
        this.accessService = accessService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        String path = request.getRequestURI();
        String context = request.getContextPath();
        if (context != null && !context.isEmpty() && path.startsWith(context)) {
            path = path.substring(context.length());
        }

        // /api/auth/ и /api/map/ открыты всем
        if (AccessService.isPublic(path)) {
            return true;
        }

        // Берём userId из сессии
        HttpSession session = request.getSession(false);
        Object id = session == null ? null : session.getAttribute(AuthController.SESSION_USER_ID);
        if (!(id instanceof Number number)) {
            writeError(response, 401, "Нужно войти");
            return false;
        }

        // Проверяем права
        if (!accessService.checkAccess(number.longValue(), path)) {
            writeError(response, 403, "Нет доступа");
            return false;
        }
        return true;
    }

    private void writeError(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getOutputStream().write(("{\"error\": \"" + message + "\"}").getBytes(StandardCharsets.UTF_8));
    }
}