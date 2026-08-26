package rw.smart.ecommerce.security.mfa;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * The one place that knows how "this session has passed the second factor" is
 * recorded.
 *
 * <h2>Why the server session and not a cookie</h2>
 *
 * A cookie is a value the client holds and can edit. A flag saying "MFA
 * complete" stored client-side is a flag the client can set for itself, which
 * would make the entire second factor a suggestion. The session attribute lives
 * in server memory; the only thing the browser holds is an opaque session id it
 * already had.
 *
 * <h2>Why the destination is remembered</h2>
 *
 * Someone deep-linking to {@code /catalog} and being returned to
 * {@code /dashboard} after verifying has been quietly punished for using a
 * bookmark. The requested URL is captured on the way into the challenge and
 * consumed on the way out — once, so a later visit to the verification page does
 * not resurrect a stale destination.
 */
public final class MfaSessionState {

    private static final String VERIFIED = MfaSessionState.class.getName() + ".VERIFIED";
    private static final String TARGET_URL = MfaSessionState.class.getName() + ".TARGET_URL";
    private static final String PENDING_SECRET = MfaSessionState.class.getName() + ".PENDING_SECRET";

    private MfaSessionState() {
        // utility class, no instances
    }

    public static boolean isVerified(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && Boolean.TRUE.equals(session.getAttribute(VERIFIED));
    }

    public static void markVerified(HttpServletRequest request) {
        request.getSession(true).setAttribute(VERIFIED, Boolean.TRUE);
    }

    /** Records where the caller was heading, unless something is already saved. */
    public static void rememberTarget(HttpServletRequest request, String url) {
        HttpSession session = request.getSession(true);
        if (session.getAttribute(TARGET_URL) == null) {
            session.setAttribute(TARGET_URL, url);
        }
    }

    /** Returns the saved destination and clears it, so it is honoured exactly once. */
    public static String consumeTarget(HttpServletRequest request, String fallback) {
        HttpSession session = request.getSession(false);
        if (session == null) return fallback;

        Object target = session.getAttribute(TARGET_URL);
        session.removeAttribute(TARGET_URL);
        return target instanceof String url && !url.isBlank() ? url : fallback;
    }

    /**
     * The secret shown on the enrolment page, held until its first code is
     * confirmed.
     *
     * It is not written to the user row on generation. A secret saved before the
     * user has proved they can produce a code from it locks out anyone whose scan
     * failed or who closed the page — they would then need a second factor they
     * do not have in order to sign in and fix it.
     */
    public static void holdPendingSecret(HttpServletRequest request, String secret) {
        request.getSession(true).setAttribute(PENDING_SECRET, secret);
    }

    public static String pendingSecret(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session == null ? null : (String) session.getAttribute(PENDING_SECRET);
    }

    public static void clearPendingSecret(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session != null) session.removeAttribute(PENDING_SECRET);
    }
}
