package com.smartbooking.security;

import com.smartbooking.config.ApiProcess;
import com.smartbooking.web.ProblemType;
import com.smartbooking.web.Problems;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes 401 and 403 responses from the security filter chain as Problem Details, so
 * clients see one error format whether a request fails in a filter or in a controller.
 * The reason a token was rejected (expired, bad signature, wrong audience) is not
 * disclosed beyond the standard {@code invalid_token} error code.
 */
@ApiProcess
@Component
public class ProblemSecurityHandlers {

    private final JsonMapper jsonMapper;

    public ProblemSecurityHandlers(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, exception) -> {
            // A presented-but-rejected token surfaces as OAuth2AuthenticationException
            // (InvalidBearerTokenException); a missing token as InsufficientAuthenticationException.
            boolean invalidToken = exception instanceof OAuth2AuthenticationException;
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE,
                    invalidToken ? "Bearer error=\"invalid_token\"" : "Bearer");
            String detail = invalidToken
                    ? "The access token is invalid or has expired."
                    : "Sign in to access this resource.";
            write(response, Problems.of(ProblemType.AUTHENTICATION_REQUIRED, detail, request.getRequestURI()));
        };
    }

    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, exception) -> write(response,
                Problems.of(ProblemType.ACCESS_DENIED, "You do not have permission to perform this action.",
                        request.getRequestURI()));
    }

    private void write(HttpServletResponse response, ProblemDetail problem) throws IOException {
        response.setStatus(problem.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        jsonMapper.writeValue(response.getOutputStream(), problem);
    }
}
