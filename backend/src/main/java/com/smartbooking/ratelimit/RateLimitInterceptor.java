package com.smartbooking.ratelimit;

import com.smartbooking.config.ApiProcess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.security.Principal;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Enforces {@link RateLimited} rules after authentication (so the user is known) and before the
 * controller runs. A limited request ends with 429 Problem Details and {@code Retry-After}
 * (through {@link RateLimitedException} and the API exception handler).
 */
@Component
@ApiProcess
public class RateLimitInterceptor implements HandlerInterceptor, WebMvcConfigurer {

    private final RateLimiter limiter;
    private final ClientAddressResolver addresses;

    public RateLimitInterceptor(RateLimiter limiter, ClientAddressResolver addresses) {
        this.limiter = limiter;
        this.addresses = addresses;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        for (RateLimited rule : AnnotatedElementUtils.findMergedRepeatableAnnotations(method.getMethod(),
                RateLimited.class)) {
            String identity = identity(rule.by(), request);
            RateLimiter.Decision decision = limiter.check(rule.value(), identity);
            if (!decision.allowed()) {
                throw new RateLimitedException(decision.retryAfter());
            }
        }
        return true;
    }

    private String identity(RateLimited.By by, HttpServletRequest request) {
        Principal user = request.getUserPrincipal();
        if (by == RateLimited.By.USER && user != null) {
            return "user:" + user.getName();
        }
        return "ip:" + addresses.resolve(request);
    }
}
