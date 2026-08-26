package rw.smart.ecommerce.config.http;

import org.springframework.core.annotation.AliasFor;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Maps a handler method to the HTTP {@code QUERY} method.
 *
 * <h2>Why this annotation exists at all</h2>
 *
 * {@code @GetMapping} and friends are shortcuts for
 * {@code @RequestMapping(method = RequestMethod.X)}, and that enum is closed:
 * Spring Framework 7.0 defines exactly {@code GET, HEAD, POST, PUT, PATCH,
 * DELETE, OPTIONS, TRACE}. {@code RequestMethod.QUERY} does not exist, so the
 * obvious spelling of this mapping does not compile.
 *
 * What Spring does provide is
 * {@link org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping#getCustomMethodCondition
 * getCustomMethodCondition}, an extension point for exactly this situation. This
 * annotation is the marker it looks for; {@link HttpQueryRequestCondition} is
 * the condition it attaches; {@link HttpQueryWebMvcConfig} wires the two in.
 *
 * <h2>Why the request gets that far</h2>
 *
 * Worth stating, because it is the part that would ordinarily stop this dead.
 * Jakarta's {@code HttpServlet.service} dispatches the eight methods it knows
 * and answers {@code 501 Not Implemented} to anything else — which would reject
 * a {@code QUERY} before any mapping was consulted. Spring 7's
 * {@code FrameworkServlet.service} inverts that:
 *
 * <pre>
 * if (HTTP_SERVLET_METHODS.contains(request.getMethod())) super.service(...);
 * else                                                    processRequest(...);
 * </pre>
 *
 * An unrecognised verb goes straight to the {@code DispatcherServlet}. So the
 * only missing piece really is the mapping, and that is what this supplies.
 *
 * <h2>Deliberately no {@code method} attribute</h2>
 *
 * The composed {@code @RequestMapping} declares no methods, which means it
 * matches every verb; the custom condition is what narrows it to {@code QUERY}.
 * Adding a method restriction here would be a contradiction — there is no
 * constant to name.
 *
 * @see HttpQueryRequestCondition
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@RequestMapping
public @interface HttpQuery {

    @AliasFor(annotation = RequestMapping.class, attribute = "path")
    String[] value() default {};

    @AliasFor(annotation = RequestMapping.class, attribute = "consumes")
    String[] consumes() default {};

    @AliasFor(annotation = RequestMapping.class, attribute = "produces")
    String[] produces() default {};
}
