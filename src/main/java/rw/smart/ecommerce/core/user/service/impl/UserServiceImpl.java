package rw.smart.ecommerce.core.user.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Example;
import org.springframework.data.domain.ExampleMatcher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import rw.smart.ecommerce.config.CacheConfig;
import rw.smart.ecommerce.utils.pagination.PaginationSupport;
import rw.smart.ecommerce.core.user.model.User;
import rw.smart.ecommerce.utils.response.PageResponse;
import rw.smart.ecommerce.core.user.dto.ProfileUpdateRequest;
import rw.smart.ecommerce.core.user.dto.UserPatchRequest;
import rw.smart.ecommerce.core.user.dto.UserRequest;
import rw.smart.ecommerce.core.user.dto.UserResponse;
import rw.smart.ecommerce.core.order.dao.OrderRepository;
import rw.smart.ecommerce.core.user.dao.UserRepository;
import rw.smart.ecommerce.core.user.service.UserService;
import rw.smart.ecommerce.utils.exceptions.DuplicateResourceException;
import rw.smart.ecommerce.utils.exceptions.InvalidInputException;
import rw.smart.ecommerce.utils.exceptions.ResourceNotFoundException;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final OrderRepository orderRepository;
    private final PaginationSupport pagination;
    private final PasswordEncoder passwordEncoder;

    @Override
    @Transactional
    public UserResponse create(UserRequest request) {
        if (userRepository.existsByEmailIgnoreCase(request.email()))
            throw new DuplicateResourceException("Email already registered: " + request.email());

        if (userRepository.existsByUsernameIgnoreCase(request.username()))
            throw new DuplicateResourceException("Username already taken: " + request.username());

        User user = new User();
        user.setUsername(request.username());
        user.setEmail(request.email());
        user.setPasswordHash(hash(request.password()));
        user.setFullName(request.fullName());
        user.setPhone(request.phone());
        user.setRole(request.role());

        User saved = userRepository.save(user);
        return UserResponse.from(saved);
    }

    @Override
    // The updated profile is exactly what findById would return next, so the
    // entry is replaced rather than dropped. A rollback cannot leave a rejected
    // value cached: the cache manager defers the put until commit.
    @CachePut(value = CacheConfig.PROFILES, key = "#id")
    @Transactional
    public UserResponse update(Long id, UserRequest request) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> ResourceNotFoundException.of("User", id));

        // Uniqueness is only re-checked when the value actually changed, so
        // saving an unmodified profile does not collide with the user's own row.
        if (!user.getEmail().equalsIgnoreCase(request.email())
                && userRepository.existsByEmailIgnoreCase(request.email()))
            throw new DuplicateResourceException("Email already registered: " + request.email());

        if (!user.getUsername().equalsIgnoreCase(request.username())
                && userRepository.existsByUsernameIgnoreCase(request.username()))
            throw new DuplicateResourceException("Username already taken: " + request.username());

        user.setUsername(request.username());
        user.setEmail(request.email());
        user.setFullName(request.fullName());
        user.setPhone(request.phone());
        user.setRole(request.role());
        user.setPasswordHash(hash(request.password()));

        return UserResponse.from(userRepository.save(user));
    }

    @Override
    // A profile is read on every administrative screen that shows a name
    // against an order, and it changes when the account holder edits it -
    // which is rare and always goes through update() above.
    @Cacheable(value = CacheConfig.PROFILES, key = "#id")
    @Transactional(readOnly = true)
    public UserResponse findById(Long id) {
        return userRepository.findById(id)
                .map(UserResponse::from)
                .orElseThrow(() -> ResourceNotFoundException.of("User", id));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserResponse> findAll() {
        return userRepository.findAll().stream().map(UserResponse::from).toList();
    }

    /**
     * Administrator user search, built as a Query by Example probe.
     *
     * <h4>Why Query by Example here</h4>
     *
     * The predicate is three optional string containments OR'd together, over a
     * single entity, with no ranges and no joins. That is the exact shape Query
     * by Example expresses well: fill in a probe, let null fields mean "don't
     * care", and let a matcher say how the non-null ones are compared.
     *
     * The derived method it replaces was
     * {@code findByFullNameContainingIgnoreCaseOrEmailContainingIgnoreCase}, which
     * took the same value twice and did not search usernames — so an
     * administrator looking up "kmugisha" got nothing back, while the same person
     * was findable by their full name. Adding username to a derived method means
     * a 130-character name; here it is one more line on the probe.
     *
     * <h4>Where Query by Example was rejected</h4>
     *
     * It is not used anywhere else in this codebase, and the reason is the same
     * every time: a probe can only express equality and string matching against
     * one entity's own columns.
     *
     * <ul>
     *   <li><b>Products</b> — the catalogue filters on a price <em>range</em>. A
     *       probe has one slot per field, so it cannot say "between". These stay
     *       on {@code ProductSpecifications}.</li>
     *   <li><b>Orders</b> — same problem with the order-date window.</li>
     *   <li><b>Categories</b> — one searchable column. A probe, a matcher and an
     *       {@code Example.of} to replace {@code findByNameContainingIgnoreCase}
     *       would be more code saying less.</li>
     *   <li><b>Reports</b> — aggregates. Query by Example returns entities.</li>
     * </ul>
     *
     * <h4>What this costs</h4>
     *
     * Three leading-wildcard LIKEs, which no B-tree can serve — the same limit
     * §4.1 of the performance report measured on the catalogue. It is acceptable
     * here and not there: this is an administrator's occasional lookup over the
     * smallest of the large tables, not the storefront's primary search box.
     */
    @Override
    @Transactional(readOnly = true)
    public PageResponse<UserResponse> search(String keyword, Integer page, Integer size,
                                             String sortBy, String direction) {

        Pageable pageable = pagination.forUsers(page, size, sortBy, direction);

        Page<User> results = keyword == null || keyword.isBlank()
                ? userRepository.findAll(pageable)
                : userRepository.findAll(matching(keyword.trim()), pageable);

        return PageResponse.from(results, UserResponse::from);
    }

    /** The only properties the administrator search is allowed to match a keyword against. */
    private static final Set<String> SEARCHED = Set.of("username", "email", "fullName");

    /**
     * Every other field of {@link User}, which the probe must ignore.
     *
     * Derived from the entity rather than written out by hand, because a hand
     * written list is fail-open. {@link ExampleMatcher} ignores fields that are
     * null, so listing "everything else" appears to work right up until someone
     * adds a field that is never null — a primitive, or one with an initialiser.
     *
     * That is exactly what {@code boolean enabled = true} did when it arrived
     * with the account-disabling work. Being a primitive it was never null, so it
     * joined the probe unasked, and under {@code matchingAny} the resulting
     * {@code enabled = true OR username LIKE ... OR ...} matched every enabled
     * row: the administrator search quietly returned the whole table for any
     * keyword at all.
     *
     * Deriving the list inverts that default. A field added to {@link User}
     * tomorrow takes no part in the search until it is named in {@link #SEARCHED},
     * which also keeps the older promise that a probe populated from a real user
     * can never turn this into a query over stored password hashes.
     */
    private static final String[] IGNORED = Arrays.stream(User.class.getDeclaredFields())
            .filter(field -> !field.isSynthetic())
            .filter(field -> !Modifier.isStatic(field.getModifiers()))
            .map(Field::getName)
            .filter(name -> !SEARCHED.contains(name))
            .toArray(String[]::new);

    /**
     * A probe carrying the keyword in every field worth searching.
     *
     * {@code matchingAny} is the whole point — the default is AND, which would
     * only match a user whose username, e-mail <em>and</em> full name all
     * contained the keyword.
     */
    private Example<User> matching(String keyword) {
        User probe = new User();
        probe.setUsername(keyword);
        probe.setEmail(keyword);
        probe.setFullName(keyword);

        ExampleMatcher matcher = ExampleMatcher.matchingAny()
                .withStringMatcher(ExampleMatcher.StringMatcher.CONTAINING)
                .withIgnoreCase()
                .withIgnorePaths(IGNORED);

        return Example.of(probe, matcher);
    }

    /**
     * Partial update. Only the fields the caller sent are touched; the rest keep
     * whatever they had.
     */
    @Override
    @CachePut(value = CacheConfig.PROFILES, key = "#id")
    @Transactional
    public UserResponse patch(Long id, UserPatchRequest request) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> ResourceNotFoundException.of("User", id));

        return applyPatch(user, request);
    }

    /**
     * Not cached, deliberately, even though {@link #findById(Long)} is.
     *
     * A second cache entry keyed by login would hold the same account under a
     * different key, and every eviction in this class is by id — so deleting or
     * patching a user would leave the login-keyed copy behind, and the caller
     * whose account had just been deleted would keep seeing it until the TTL
     * expired. One entity cached under one key, or the invalidation rules stop
     * being checkable.
     */
    @Override
    @Transactional(readOnly = true)
    public UserResponse findByLogin(String login) {
        return UserResponse.from(requireByLogin(login));
    }

    /**
     * Self-service update.
     *
     * The key is taken from the result rather than an argument, because the
     * caller is identified by a login and the cache is keyed by id — the id is
     * not known until the account has been loaded.
     *
     * This does not delegate to {@link #patch(Long, UserPatchRequest)}. Calling
     * it would be a self-invocation: the call would go straight to the method
     * rather than through the proxy, and the {@code @CachePut} on it would
     * silently not run, leaving a stale profile cached under the user's id. Both
     * public methods carry their own annotation and share the private helper
     * below instead.
     */
    @Override
    @CachePut(value = CacheConfig.PROFILES, key = "#result.id()")
    @Transactional
    public UserResponse updateOwnProfile(String login, ProfileUpdateRequest request) {
        return applyPatch(requireByLogin(login), request.asPatch());
    }

    /**
     * The 404 names the order, not the user. The caller asked about an order id;
     * telling them "user not found" would send them looking in the wrong place,
     * and every order in this schema has a user because the column is NOT NULL.
     */
    @Override
    @Transactional(readOnly = true)
    public UserResponse findByOrderId(Long orderId) {
        return userRepository.findByOrderId(orderId)
                .map(UserResponse::from)
                .orElseThrow(() -> ResourceNotFoundException.of("Order", orderId));
    }

    /**
     * Applies the non-null fields of a patch to a loaded account.
     *
     * Uniqueness is re-checked only when a value actually changed, so resending
     * the e-mail the account already has is not a conflict with itself — the same
     * rule {@code update} follows.
     */
    private UserResponse applyPatch(User user, UserPatchRequest request) {
        if (request.isEmpty())
            throw new InvalidInputException(
                    "No fields to update. Send at least one of: username, email, password, fullName, phone, role.");

        if (request.username() != null && !request.username().equalsIgnoreCase(user.getUsername())) {
            if (userRepository.existsByUsernameIgnoreCase(request.username()))
                throw new DuplicateResourceException("Username already taken: " + request.username());
            user.setUsername(request.username());
        }

        if (request.email() != null && !request.email().equalsIgnoreCase(user.getEmail())) {
            if (userRepository.existsByEmailIgnoreCase(request.email()))
                throw new DuplicateResourceException("Email already registered: " + request.email());
            user.setEmail(request.email());
        }

        if (request.fullName() != null) user.setFullName(request.fullName());
        if (request.role() != null) user.setRole(request.role());
        if (request.password() != null) user.setPasswordHash(hash(request.password()));

        // The one nullable column, and therefore the one field with something to
        // clear to. An empty string is how a caller says "remove it", since an
        // omitted field already means "leave it alone".
        if (request.phone() != null) user.setPhone(request.phone().isBlank() ? null : request.phone());

        return UserResponse.from(userRepository.save(user));
    }

    /** Accepts an e-mail or a username, matching how sign-in resolves a caller. */
    private User requireByLogin(String login) {
        return userRepository.findByEmailIgnoreCase(login)
                .or(() -> userRepository.findByUsernameIgnoreCase(login))
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No account matches the signed-in principal: " + login));
    }

    @Override
    @CacheEvict(value = CacheConfig.PROFILES, key = "#id")
    @Transactional
    public void delete(Long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> ResourceNotFoundException.of("User", id));

        // Orders reference users with ON DELETE RESTRICT; reporting the conflict
        // here gives a readable 409 instead of a constraint violation from the
        // driver. An EXISTS, not a load: the previous check read the user's whole
        // order history — every line, every product — to ask whether there was
        // one.
        if (orderRepository.existsByUserId(id))
            throw new DuplicateResourceException(
                    "Cannot delete user " + id + " because they have existing orders.");

        userRepository.delete(user);
    }

    /**
     * BCrypt via the configured {@code PasswordEncoder}.
     *
     * The Phase 1 SHA-256 hash is gone: it was unsalted, so identical passwords
     * produced identical hashes, and fast, which is the opposite of what a
     * password hash should be. BCrypt is salted per row and deliberately slow.
     * The encoder is injected rather than instantiated so the algorithm is a
     * configuration decision, not one baked into this class.
     */
    private String hash(String plainText) {
        return passwordEncoder.encode(plainText);
    }
}
