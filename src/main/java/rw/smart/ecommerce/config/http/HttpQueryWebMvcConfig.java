package rw.smart.ecommerce.config.http;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.servlet.mvc.condition.RequestCondition;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;

/**
 * Teaches the request mapping about {@link HttpQuery}.
 *
 * {@code WebMvcRegistrations} is the supported way to replace one of Spring
 * Boot's MVC infrastructure beans without giving up the rest of the
 * auto-configuration. Declaring a {@code RequestMappingHandlerMapping}
 * {@code @Bean} directly would work for the mapping and silently cost the
 * content negotiation, path matching and CORS setup Boot configures around it.
 */
@Configuration
public class HttpQueryWebMvcConfig implements WebMvcRegistrations {

    @Override
    public RequestMappingHandlerMapping getRequestMappingHandlerMapping() {
        return new HttpQueryAwareHandlerMapping();
    }

    /**
     * The single override. Every handler method is offered here as it is
     * discovered; returning a condition for the annotated ones is what makes
     * their mapping require the {@code QUERY} verb, and returning null for the
     * rest leaves the whole existing API mapped exactly as before.
     */
    static class HttpQueryAwareHandlerMapping extends RequestMappingHandlerMapping {

        @Override
        protected @Nullable RequestCondition<?> getCustomMethodCondition(Method method) {
            return AnnotatedElementUtils.hasAnnotation(method, HttpQuery.class)
                    ? new HttpQueryRequestCondition()
                    : null;
        }
    }
}
