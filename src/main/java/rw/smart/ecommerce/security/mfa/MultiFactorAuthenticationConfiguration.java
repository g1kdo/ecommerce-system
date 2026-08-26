package rw.smart.ecommerce.security.mfa;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotationAttributes;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.context.annotation.ImportAware;
import rw.smart.ecommerce.core.user.enums.UserRole;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What {@link EnableMultiFactorAuthentication} imports.
 *
 * {@link ImportAware} is the mechanism Spring's own {@code @Enable…}
 * annotations use to read their own attributes: the container hands this class
 * the metadata of whatever imported it, so the policy declared on the
 * annotation becomes a bean without anyone passing it along by hand.
 *
 * The filter is created here but deliberately <em>not</em> registered as a
 * servlet filter bean. Boot would then add it to every request in the
 * application, including the stateless API, where a redirect to an HTML
 * challenge page is a meaningless answer. It belongs to exactly one security
 * chain, and {@code WebUiSecurityConfig} is what places it there.
 */
@Configuration
@EnableConfigurationProperties(MfaProperties.class)
public class MultiFactorAuthenticationConfiguration implements ImportAware {

    private MfaPolicy policy;

    @Override
    public void setImportMetadata(AnnotationMetadata importMetadata) {
        AnnotationAttributes attributes = AnnotationAttributes.fromMap(
                importMetadata.getAnnotationAttributes(EnableMultiFactorAuthentication.class.getName()));

        if (attributes == null) {
            throw new IllegalStateException(
                    "@EnableMultiFactorAuthentication is the only thing that may import "
                            + MultiFactorAuthenticationConfiguration.class.getSimpleName()
                            + "; importing it directly leaves the policy undefined.");
        }

        this.policy = new MfaPolicy(
                List.of(attributes.getStringArray("protectedPaths")),
                rolesFrom(attributes),
                attributes.getString("setupUrl"),
                attributes.getString("verificationUrl"));
    }

    @Bean
    public MfaPolicy mfaPolicy() {
        return policy;
    }

    @Bean
    public MfaAuthenticationFilter mfaAuthenticationFilter(MfaService mfaService) {
        return new MfaAuthenticationFilter(policy, mfaService);
    }

    /**
     * A {@code LinkedHashSet} rather than {@code Set.of}, because a policy that
     * names the same role twice is careless rather than wrong — and failing
     * startup over a duplicate would be an unhelpful way to say so.
     */
    private Set<UserRole> rolesFrom(AnnotationAttributes attributes) {
        UserRole[] roles = (UserRole[]) attributes.get("mandatoryForRoles");
        return new LinkedHashSet<>(Arrays.asList(roles));
    }
}
