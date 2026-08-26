package rw.smart.ecommerce.security.mfa;

import dev.samstevens.totp.code.CodeVerifier;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.DefaultCodeVerifier;
import dev.samstevens.totp.code.HashingAlgorithm;
import dev.samstevens.totp.exceptions.QrGenerationException;
import dev.samstevens.totp.qr.QrData;
import dev.samstevens.totp.qr.QrGenerator;
import dev.samstevens.totp.qr.ZxingPngQrGenerator;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import dev.samstevens.totp.secret.SecretGenerator;
import dev.samstevens.totp.time.SystemTimeProvider;
import dev.samstevens.totp.util.Utils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.security.audit.SecurityEventPublisher;
import rw.smart.ecommerce.security.audit.SecurityEventType;

/**
 * RFC 6238 time-based one-time passwords.
 *
 * <h2>Why this factor and not a code sent somewhere</h2>
 *
 * An e-mailed or texted code is a credential in transit: it can be read at a
 * mail provider, on a compromised mailbox, or by whoever completes a SIM swap —
 * and the shared secret behind SMS delivery is the carrier's, not this
 * application's. A TOTP secret is exchanged exactly once, at enrolment, and
 * every code after that is computed on the device. Nothing leaves the phone, so
 * there is nothing in transit to intercept.
 *
 * <h2>What is deliberately not built here</h2>
 *
 * No replay cache. A code stays valid for its period and this implementation
 * will accept the same one twice inside that window. Closing it needs a
 * per-user record of the last consumed time step, which is state this
 * application does not otherwise keep, and the exposure is bounded by the same
 * thirty seconds an attacker would have had to shoulder-surf the code anyway.
 * It is a real gap and it is written down rather than left to be discovered.
 */
@Slf4j
@Service
public class MfaServiceImpl implements MfaService {

    private final UserRepository userRepository;
    private final SecurityEventPublisher securityEvents;
    private final MfaProperties properties;

    private final SecretGenerator secretGenerator = new DefaultSecretGenerator();
    private final QrGenerator qrGenerator = new ZxingPngQrGenerator();
    private final CodeVerifier codeVerifier;

    public MfaServiceImpl(UserRepository userRepository,
                          SecurityEventPublisher securityEvents,
                          MfaProperties properties) {

        this.userRepository = userRepository;
        this.securityEvents = securityEvents;
        this.properties = properties;

        DefaultCodeVerifier verifier =
                new DefaultCodeVerifier(new DefaultCodeGenerator(), new SystemTimeProvider());
        verifier.setTimePeriod(properties.getPeriod());
        verifier.setAllowedTimePeriodDiscrepancy(properties.getAllowedDriftPeriods());
        this.codeVerifier = verifier;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isEnrolled(Long userId) {
        return userId != null && userRepository.findById(userId)
                .map(User::isMfaEnabled)
                .orElse(false);
    }

    @Override
    public String generateSecret() {
        return secretGenerator.generate();
    }

    @Override
    public String qrCodeDataUri(String secret, String accountEmail) {
        QrData data = new QrData.Builder()
                .label(accountEmail)
                .secret(secret)
                .issuer(properties.getIssuer())
                // SHA1 is what RFC 6238 specifies and what every authenticator
                // app implements. It is not a hashing choice about password
                // storage - the security here rests on the shared secret and the
                // thirty-second window, not on collision resistance.
                .algorithm(HashingAlgorithm.SHA1)
                .digits(properties.getDigits())
                .period(properties.getPeriod())
                .build();

        try {
            return Utils.getDataUriForImage(qrGenerator.generate(data), qrGenerator.getImageMimeType());
        } catch (QrGenerationException e) {
            // The page stays usable: the secret is also shown in typeable form,
            // and entering it by hand enrols the same account. Failing the whole
            // request over a missing picture would be the worse outcome.
            log.warn("Could not render the enrolment QR code: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Groups the secret into blocks of four.
     *
     * Purely for the human who is typing it because their camera would not focus.
     * Authenticator apps ignore the spaces.
     */
    @Override
    public String formatForManualEntry(String secret) {
        if (secret == null) return "";
        return secret.replaceAll("(.{4})(?=.)", "$1 ");
    }

    @Override
    public boolean verifyCode(String secret, String code) {
        if (secret == null || code == null) return false;

        // Authenticator apps display the code in groups; people paste what they
        // see. Stripping whitespace here is not laxness, it is accepting the
        // value the user was actually shown.
        String normalised = code.replaceAll("\\s", "");
        return codeVerifier.isValidCode(secret, normalised);
    }

    @Override
    @Transactional
    public boolean confirmEnrolment(Long userId, String pendingSecret, String code) {
        if (pendingSecret == null || !verifyCode(pendingSecret, code)) {
            securityEvents.recordFromContext(SecurityEventType.MFA_ENROLMENT_FAILED, principalOf(userId), null,
                    "Enrolment code did not match the offered secret");
            return false;
        }

        return userRepository.findById(userId).map(user -> {
            // Written only now. Saving the secret when it was generated would
            // lock out anyone whose scan failed or who closed the page: they
            // would need a second factor they cannot produce in order to sign in
            // and correct it.
            user.setMfaSecret(pendingSecret);
            user.setMfaEnabled(true);
            userRepository.save(user);

            securityEvents.recordFromContext(SecurityEventType.MFA_ENROLLED, user.getEmail(),
                    user.getRole().name(), "Confirmed a time-based second factor");
            log.info("Account {} enrolled a second factor", user.getEmail());
            return true;
        }).orElse(false);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean verifyEnrolledCode(Long userId, String code) {
        return userRepository.findById(userId).map(user -> {
            boolean valid = user.isMfaEnabled() && verifyCode(user.getMfaSecret(), code);

            securityEvents.recordFromContext(
                    valid ? SecurityEventType.MFA_VERIFIED : SecurityEventType.MFA_FAILED,
                    user.getEmail(), user.getRole().name(),
                    valid ? "Second factor accepted" : "Second factor rejected");

            return valid;
        }).orElse(false);
    }

    /** Best-effort principal name for an audit line; never fails the operation. */
    private String principalOf(Long userId) {
        return userId == null ? null : userRepository.findById(userId).map(User::getEmail).orElse(null);
    }
}
