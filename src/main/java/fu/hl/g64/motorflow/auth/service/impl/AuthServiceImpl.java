package fu.hl.g64.motorflow.auth.service.impl;

import fu.hl.g64.motorflow.account.entity.enums.Role;
import fu.hl.g64.motorflow.account.entity.UserAccount;
import fu.hl.g64.motorflow.account.repository.UserAccountRepository;
import fu.hl.g64.motorflow.auth.config.AuthProperties;
import fu.hl.g64.motorflow.auth.dto.AuthResponse;
import fu.hl.g64.motorflow.auth.dto.ChangePasswordRequest;
import fu.hl.g64.motorflow.auth.dto.CurrentUserResponse;
import fu.hl.g64.motorflow.auth.dto.LoginRequest;
import fu.hl.g64.motorflow.auth.entity.AuthSession;
import fu.hl.g64.motorflow.auth.repository.AuthSessionRepository;
import fu.hl.g64.motorflow.common.audit.AuditLog;
import fu.hl.g64.motorflow.common.audit.AuditLogRepository;
import fu.hl.g64.motorflow.common.error.BusinessException;
import fu.hl.g64.motorflow.security.AuthenticatedUser;
import fu.hl.g64.motorflow.security.JwtService;
import fu.hl.g64.motorflow.store.helper.StoreScope;
import fu.hl.g64.motorflow.auth.helper.PasswordPolicy;
import fu.hl.g64.motorflow.auth.helper.RefreshTokens;
import fu.hl.g64.motorflow.auth.service.AuthService;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AuthServiceImpl implements AuthService {

    /**
     * A parallel refresh (two tabs) or an F5 pressed again before the answer arrived may present the token just
     * replaced: it gets the same new token again. Only later is it treated as stolen.
     */
    private static final Duration REUSE_GRACE = Duration.ofSeconds(10);
    // shortcut: forgets unknown-username lockouts when it grows past this or the app restarts; fine for one instance.
    private static final int MAX_UNKNOWN_USERNAMES = 10_000;

    private final UserAccountRepository users;
    private final AuthSessionRepository sessions;
    private final AuditLogRepository auditLog;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthProperties properties;
    private final Clock clock;
    private final StoreScope storeScope;
    /** Checked against when the username does not exist, so both cases take the same time. */
    private final String dummyPasswordHash;
    /**
     * Unsaved stand-ins for usernames that do not exist. They count wrong passwords and lock like real
     * accounts, so MSG12/MSG11 do not reveal which usernames exist.
     */
    private final Map<String, UserAccount> unknownUsers = new ConcurrentHashMap<>();

    public AuthServiceImpl(UserAccountRepository users, AuthSessionRepository sessions, AuditLogRepository auditLog, PasswordEncoder passwordEncoder,
                           JwtService jwtService, AuthProperties properties, Clock clock, StoreScope storeScope) {
        this.users = users;
        this.sessions = sessions;
        this.auditLog = auditLog;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.properties = properties;
        this.clock = clock;
        this.storeScope = storeScope;
        this.dummyPasswordHash = passwordEncoder.encode(UUID.randomUUID().toString());
    }

    @Transactional(noRollbackFor = BusinessException.class)
    @Override
    public IssuedTokens login(LoginRequest request, String userAgent, String ipAddress) {
        String username = UserAccount.normalizeUsername(request.username());
        String password = request.password() == null ? "" : request.password();
        // Spaces inside a password are kept; a password of only spaces counts as blank.
        if (username.isEmpty() || password.isBlank()) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG08");
        }

        LocalDateTime now = now();
        UserAccount user = users.findByUsernameForUpdate(username).orElse(null);
        if (user == null) {
            UserAccount unknown = unknownUser(username, now);
            synchronized (unknown) {
                checkPassword(unknown, password, now, ipAddress); // always throws: the dummy hash matches nothing
            }
        }
        checkPassword(user, password, now, ipAddress);
        // Checked after the password so that a stranger cannot learn which accounts exist and are locked.
        if (user.isLockedByAdmin()) {
            throw new BusinessException(HttpStatus.LOCKED, "MSG10");
        }

        user.registerSuccessfulLogin(now);
        audit(user, "LOGIN_SUCCESS", ipAddress, now);
        String refreshToken = RefreshTokens.generate();
        AuthSession session = sessions.save(AuthSession.open(user, RefreshTokens.hash(refreshToken), now,
                now.plus(properties.refreshTokenTtl()), userAgent, ipAddress));
        return issue(user, session, refreshToken);
    }

    @Transactional(noRollbackFor = BusinessException.class)
    @Override
    public IssuedTokens refresh(String refreshToken) {
        LocalDateTime now = now();
        String hash = RefreshTokens.hash(refreshToken);
        AuthSession session = sessions.findByRefreshTokenHashForUpdate(hash).orElse(null);
        String newRefreshToken = RefreshTokens.next(refreshToken, properties.jwtSecret());
        boolean repeated = session == null;
        if (repeated) {
            session = justReplaced(hash, RefreshTokens.hash(newRefreshToken), now);
        }
        if (session == null || !session.isActive(now)) {
            throw sessionExpired();
        }
        UserAccount user = session.getUser();
        if (user.isLockedByAdmin()) {
            session.revoke(now, AuthSession.RevokeReason.ACCOUNT_LOCKED);
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "MSG10");
        }
        if (!repeated) {
            LocalDateTime expiresAt = min(now.plus(properties.refreshTokenTtl()),
                    session.getCreatedAt().plus(properties.sessionMaxLifetime()));
            session.rotate(RefreshTokens.hash(newRefreshToken), now, expiresAt);
        }
        return issue(user, session, newRefreshToken);
    }

    @Transactional
    @Override
    public void logout(String refreshToken, Long sessionId) {
        LocalDateTime now = now();
        if (refreshToken != null) {
            sessions.findByRefreshTokenHash(RefreshTokens.hash(refreshToken))
                    .ifPresent(s -> s.revoke(now, AuthSession.RevokeReason.LOGOUT));
        }
        if (sessionId != null) {
            sessions.findById(sessionId).ifPresent(s -> s.revoke(now, AuthSession.RevokeReason.LOGOUT));
        }
    }

    @Transactional(readOnly = true)
    @Override
    public AuthenticatedUser authenticate(long userId, long sessionId) {
        AuthSession session = sessions.findWithUserById(sessionId)
                .filter(s -> s.isActive(now()) && s.getUser().getId() == userId)
                .orElseThrow(AuthServiceImpl::sessionExpired);
        UserAccount user = session.getUser();
        if (user.isLockedByAdmin()) {
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "MSG10");
        }
        return toPrincipal(user, session.getId());
    }

    @Transactional
    @Override
    public void changePassword(AuthenticatedUser principal, ChangePasswordRequest request) {
        LocalDateTime now = now();
        UserAccount user = users.findById(principal.id()).orElseThrow(AuthServiceImpl::sessionExpired);
        if (!passwordMatches(request.currentPassword(), user.getPasswordHash())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG42");
        }
        if (!PasswordPolicy.isAcceptable(request.newPassword(), user.getUsername())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG43",
                    PasswordPolicy.MIN_LENGTH, PasswordPolicy.MAX_LENGTH);
        }
        if (passwordEncoder.matches(request.newPassword(), user.getPasswordHash())) {
            throw new BusinessException(HttpStatus.BAD_REQUEST, "MSG44");
        }
        user.changePassword(passwordEncoder.encode(request.newPassword()), now);
        sessions.revokeOtherSessions(user.getId(), principal.sessionId(), now, AuthSession.RevokeReason.PASSWORD_CHANGED);
    }

    /**
     * Wrong password or temporary lock: throws after counting the attempt. Unknown usernames go
     * through the same steps with an unsaved account, which is not audited (audit_log needs an id).
     */
    private void checkPassword(UserAccount account, String password, LocalDateTime now, String ipAddress) {
        // While temporarily locked the password is not even checked, so guessing cannot continue.
        if (account.isTemporarilyLocked(now)) {
            throw new BusinessException(HttpStatus.LOCKED, "MSG11", minutesUntil(now, account.getLockedUntil()));
        }
        if (passwordMatches(password, account.getPasswordHash())) {
            return;
        }
        boolean lockedNow = account.registerFailedLogin(now, properties.maxFailedAttempts(), properties.lockDuration());
        if (account.getId() != null) {
            audit(account, "LOGIN_FAILED", ipAddress, now);
            if (lockedNow) {
                audit(account, "ACCOUNT_TEMP_LOCKED", ipAddress, now);
            }
        }
        if (lockedNow) {
            throw new BusinessException(HttpStatus.LOCKED, "MSG12",
                    properties.maxFailedAttempts(), properties.lockDuration().toMinutes());
        }
        throw new BusinessException(HttpStatus.UNAUTHORIZED, "MSG09");
    }

    private UserAccount unknownUser(String username, LocalDateTime now) {
        if (unknownUsers.size() >= MAX_UNKNOWN_USERNAMES) {
            unknownUsers.clear();
        }
        return unknownUsers.computeIfAbsent(username,
                u -> UserAccount.create(u, dummyPasswordHash, u, Role.OWNER, null, null, now));
    }

    /**
     * A token that was already rotated away came back. Within the grace period its session, when the token it was
     * replaced by is still the current one; null otherwise. Past the grace period someone kept a copy: the whole
     * session is ended, so neither the thief nor the owner can keep refreshing with it.
     */
    private AuthSession justReplaced(String hash, String nextHash, LocalDateTime now) {
        AuthSession session = sessions.findByPreviousRefreshTokenHashForUpdate(hash)
                .filter(s -> s.isActive(now)).orElse(null);
        if (session == null) {
            return null;
        }
        if (now.isAfter(session.getLastRefreshedAt().plus(REUSE_GRACE))) {
            session.revoke(now, AuthSession.RevokeReason.REFRESH_TOKEN_REUSED);
            audit(session.getUser(), "REFRESH_TOKEN_REUSED", session.getIpAddress(), now);
            return null;
        }
        return session.getRefreshTokenHash().equals(nextHash) ? session : null;
    }

    private void audit(UserAccount user, String action, String ipAddress, LocalDateTime now) {
        auditLog.save(AuditLog.record("USER_ACCOUNT", user.getId(), action, user.getId(), "IP " + ipAddress, now));
    }

    private IssuedTokens issue(UserAccount user, AuthSession session, String refreshToken) {
        String accessToken = jwtService.issueAccessToken(user.getId(), session.getId());
        CurrentUserResponse me = currentUser(toPrincipal(user, session.getId()));
        AuthResponse body = AuthResponse.bearer(accessToken, properties.accessTokenTtl().toSeconds(), me);
        return new IssuedTokens(body, refreshToken);
    }

    @Override
    public CurrentUserResponse currentUser(AuthenticatedUser user) {
        boolean central = user.role() == Role.BRANCH_MANAGER && storeScope.seesEveryStore(user);
        return CurrentUserResponse.from(user, central);
    }

    private AuthenticatedUser toPrincipal(UserAccount user, long sessionId) {
        return new AuthenticatedUser(user.getId(), sessionId, user.getUsername(), user.getFullName(),
                user.getRole(), user.getStoreId(), Set.copyOf(user.permissions()), user.isMustChangePassword());
    }

    private boolean passwordMatches(String rawPassword, String passwordHash) {
        return PasswordPolicy.fitsBcrypt(rawPassword) && passwordEncoder.matches(rawPassword, passwordHash);
    }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }

    private static long minutesUntil(LocalDateTime now, LocalDateTime until) {
        long seconds = Duration.between(now, until).toSeconds();
        return Math.max(1, (seconds + 59) / 60);
    }

    private static BusinessException sessionExpired() {
        return new BusinessException(HttpStatus.UNAUTHORIZED, "MSG06");
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
