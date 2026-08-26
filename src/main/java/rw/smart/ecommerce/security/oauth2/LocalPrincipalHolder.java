package rw.smart.ecommerce.security.oauth2;

import rw.smart.ecommerce.security.AppUserPrincipal;

/**
 * A provider principal that carries this application's own principal inside it.
 *
 * Spring Security hands the login filter an {@code OAuth2User} for a plain OAuth2
 * flow and an {@code OidcUser} for OpenID Connect — two unrelated types, neither
 * of which the rest of this application understands. Both wrappers implement
 * this, so the success handler has exactly one thing to check and cannot silently
 * stop recognising one of them.
 *
 * That mattered in practice: the handler originally tested only for the OAuth2
 * wrapper, and Google's OIDC flow produced the other one — so a completed login
 * was rejected as "an unexpected principal type" after the authentication had
 * already been stored in the session.
 */
public interface LocalPrincipalHolder {

    /** The account this provider identity resolved to. */
    AppUserPrincipal delegate();
}
