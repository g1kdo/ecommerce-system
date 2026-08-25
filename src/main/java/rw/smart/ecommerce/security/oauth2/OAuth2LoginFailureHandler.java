package rw.smart.ecommerce.security.oauth2;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;
import rw.smart.ecommerce.security.audit.SecurityEventPublisher;
import rw.smart.ecommerce.security.audit.SecurityEventType;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.io.IOException;

/**
 * A failed Google handshake, answered in the same shape as every other error.
 *
 * The default behaviour is a redirect to {@code /login?error}, which is a page
 * this application does not have. That would leave the caller with a 404 whose
 * real cause — a rejected consent, a mismatched redirect URI, an unverified
 * address — is nowhere in the response.
 *
 * The client is told the category of failure and nothing more. The provider's
 * own error description can name internal configuration, and repeating it
 * verbatim would hand a caller details about a system they have not
 * authenticated to; the full text goes to the audit trail instead, where an
 * administrator can read it.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2LoginFailureHandler implements AuthenticationFailureHandler {

    private final SecurityEventPublisher securityEvents;
    private final ObjectMapper objectMapper;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request,
                                        HttpServletResponse response,
                                        AuthenticationException exception) throws IOException {

        String errorCode = exception instanceof OAuth2AuthenticationException oauthFailure
                ? oauthFailure.getError().getErrorCode()
                : exception.getClass().getSimpleName();

        securityEvents.record(SecurityEventType.OAUTH2_LOGIN_FAILURE, null, request,
                "%s: %s".formatted(errorCode, exception.getMessage()));

        log.warn("Google sign-in failed ({}): {}", errorCode, exception.getMessage());

        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), StandardResponse.error(
                HttpStatus.UNAUTHORIZED,
                "Google sign-in did not complete (" + errorCode + ")."));
    }
}
