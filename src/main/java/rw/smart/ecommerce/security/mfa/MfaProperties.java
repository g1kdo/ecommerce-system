package rw.smart.ecommerce.security.mfa;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Binds the {@code app.mfa.*} keys from the active profile. */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.mfa")
public class MfaProperties {

    /**
     * The name the authenticator app shows beside the account.
     *
     * It ends up inside the {@code otpauth://} URI and therefore inside the QR
     * code, so changing it after people have enrolled does not invalidate their
     * secret — it only relabels new enrolments.
     */
    private String issuer = "Smart E-Commerce";

    /** Seconds each code is valid for. Thirty is the RFC 6238 default and what every authenticator assumes. */
    private int period = 30;

    private int digits = 6;

    /**
     * How many periods either side of now are accepted.
     *
     * One, not zero: phone and server clocks drift, and a user who types a
     * correct code as it rolls over would otherwise be told it is wrong. Each
     * step widens the window a stolen code stays usable in, so this stays small
     * rather than generous.
     */
    private int allowedDriftPeriods = 1;
}
