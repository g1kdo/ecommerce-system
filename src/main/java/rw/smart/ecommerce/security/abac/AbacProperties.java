package rw.smart.ecommerce.security.abac;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

/** Binds the {@code app.security.abac.*} keys from the active profile. */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.security.abac")
public class AbacProperties {

    /**
     * The largest order a {@code STAFF} member may cancel once it has been paid
     * for.
     *
     * This is the attribute that makes the model attribute-based rather than
     * merely role-based: the same person, performing the same operation, is
     * permitted or refused according to a property of the resource. Cancelling a
     * paid order reverses a payment, and the value of that reversal is the thing
     * worth putting a ceiling under — not the job title of whoever asked.
     *
     * Configurable because the right number is a business decision, not an
     * engineering one, and it differs between a test fixture and a live shop.
     */
    private BigDecimal staffCancellationLimit = new BigDecimal("500.00");
}
