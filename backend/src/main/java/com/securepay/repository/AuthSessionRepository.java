package com.securepay.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import com.securepay.enums.Role;

@Repository
public class AuthSessionRepository {

    public record Session(UUID id, UUID userId, Role role, Instant expiresAt, boolean active) {}
    public record Refresh(UUID sessionId, boolean consumed) {}

    private final JdbcTemplate jdbc;

    public AuthSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Session create(UUID user, Role role, long absoluteSeconds, long idleSeconds) {
        UUID id = UUID.randomUUID();
        // One database instant also supports equal idle/absolute lifetimes without timestamp drift.
        jdbc.update("""
            INSERT INTO auth_sessions(id,user_id,role,created_at,absolute_expires_at,idle_expires_at)
            SELECT ?,?,?,at,at+make_interval(secs=>?),at+make_interval(secs=>?) FROM (SELECT clock_timestamp() at) t
            """, id, user, role.name(), absoluteSeconds, idleSeconds);
        return lock(id).orElseThrow();
    }

    public Optional<Session> lock(UUID id) {
        return jdbc.query("""
            SELECT id,user_id,role,least(absolute_expires_at,idle_expires_at) expires_at,
              revoked_at IS NULL AND absolute_expires_at>clock_timestamp() AND idle_expires_at>clock_timestamp() active
            FROM auth_sessions WHERE id=? FOR UPDATE
            """, (rs, n) -> new Session(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class),
                Role.valueOf(rs.getString("role")), rs.getTimestamp("expires_at").toInstant(), rs.getBoolean("active")),
                id).stream().findFirst();
    }

    public Optional<Refresh> refresh(byte[] hash) {
        return jdbc.query("SELECT session_id,consumed_at IS NOT NULL consumed FROM auth_refresh_tokens WHERE token_hash=?",
                (rs, n) -> new Refresh(rs.getObject("session_id", UUID.class), rs.getBoolean("consumed")),
                hash).stream().findFirst();
    }

    public void addRefresh(UUID session, byte[] hash) {
        jdbc.update("INSERT INTO auth_refresh_tokens(token_hash,session_id) VALUES (?,?)", hash, session);
    }

    public boolean consume(byte[] hash) {
        return jdbc.update("UPDATE auth_refresh_tokens SET consumed_at=clock_timestamp() WHERE token_hash=? AND consumed_at IS NULL",
                hash) == 1;
    }

    public void renew(UUID session, long idleSeconds) {
        jdbc.update("UPDATE auth_sessions SET idle_expires_at=least(absolute_expires_at,clock_timestamp()+make_interval(secs=>?)) WHERE id=?",
                idleSeconds, session);
    }

    public void revoke(UUID session) {
        jdbc.update("UPDATE auth_sessions SET revoked_at=coalesce(revoked_at,clock_timestamp()) WHERE id=?", session);
    }

    public boolean active(UUID session, UUID user, String role) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM auth_sessions WHERE id=? AND user_id=? AND role=? AND revoked_at IS NULL
                AND absolute_expires_at>clock_timestamp() AND idle_expires_at>clock_timestamp())
            """, Boolean.class, session, user, role));
    }
}
