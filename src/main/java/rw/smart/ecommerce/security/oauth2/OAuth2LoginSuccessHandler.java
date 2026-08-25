package rw.smart.ecommerce.security.oauth2;

import tools.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;
import rw.smart.ecommerce.core.auth.dto.TokenResponse;
import rw.smart.ecommerce.core.auth.service.AuthService;
import rw.smart.ecommerce.utils.response.StandardResponse;

import java.io.IOException;

/**
 * What happens once Google has confirmed who the caller is.
 *
 * The handshake ends here holding an authenticated session on the OAuth2 chain.
 * That session is of no use to the rest of the application, which is stateless
 * and token-authenticated, so this exchanges it for the same token pair a
 * password login produces — through {@link AuthService}, not by assembling one
 * here, so there is only ever one definition of what a token contains.
 *
 * <h2>Why the tokens are written into the body and not into a redirect</h2>
 *
 * The convenient thing to do is redirect to the front end with the token in the
 * URL. It is also how tokens end up in browser history, in the {@code Referer}
 * header sent to the next site visited, in reverse-proxy access logs and in
 * anything that samples URLs for analytics — all of them places a credential
 * cannot be recalled from. A redirect target is therefore deliberately not
 * offered as an option, rather than offered with a warning attached.
 *
 * The session created for the handshake is invalidated on the way out: it has
 * served its only purpose, and leaving it alive would mean a Google sign-in
 * quietly produced a second, cookie-shaped credential nobody asked for.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OAuth2LoginSuccessHandler implements AuthenticationSuccessHandler {

    private final AuthService authService;
    private final ObjectMapper objectMapper;

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request,
                                        HttpServletResponse response,
                                        Authentication authentication) throws IOException {

        if (!(authentication.getPrincipal() instanceof OAuth2UserPrincipal principal)) {
            // Only reachable if the user service were replaced by one that
            // returns a different principal type. Failing loudly beats issuing a
            // token for something this code has not actually identified.
            log.error("OAuth2 login produced an unexpected principal type: {}",
                    authentication.getPrincipal().getClass().getName());
            response.sendError(HttpStatus.INTERNAL_SERVER_ERROR.value());
            return;
        }

        TokenResponse tokens = authService.issueForFederatedLogin(principal.delegate(), request);

        invalidateHandshakeSession(request);

        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        // The same envelope every other endpoint returns, so a client does not
        // need a special case for the one response that arrives after a redirect.
        objectMapper.writeValue(response.getWriter(),
                StandardResponse.ok("Signed in with Google successfully", tokens));
    }

    private void invalidateHandshakeSession(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session != null) session.invalidate();
    }
}
