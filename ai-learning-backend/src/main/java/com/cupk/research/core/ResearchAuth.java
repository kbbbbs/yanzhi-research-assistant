package com.cupk.research.core;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.annotation.PostConstruct;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;

import static org.springframework.http.HttpStatus.*;

@Service
public class ResearchAuth {
    private final JdbcTemplate db;
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final String secret;
    private final String bootstrapPassword;

    public ResearchAuth(JdbcTemplate db, @Value("${research.jwt-secret}") String secret,
                        @Value("${research.bootstrap-password:}") String bootstrapPassword) {
        this.db = db; this.secret = secret; this.bootstrapPassword = bootstrapPassword;
    }

    @PostConstruct public void initialize() {
        if (secret.length() < 32) throw new IllegalStateException("Research JWT secret must have at least 32 characters");
        db.execute("CREATE TABLE IF NOT EXISTS research_user(id INTEGER PRIMARY KEY, username VARCHAR(80) UNIQUE NOT NULL, password_hash VARCHAR(100) NOT NULL, role VARCHAR(20) NOT NULL, active BOOLEAN NOT NULL)");
        if (!bootstrapPassword.isBlank()) {
            seed(1, "admin", "admin"); seed(2, "teacher", "teacher");
        }
    }

    private void seed(int id, String username, String role) {
        if (db.queryForObject("SELECT COUNT(*) FROM research_user WHERE id=?", Integer.class, id) == 0)
            db.update("INSERT INTO research_user(id,username,password_hash,role,active) VALUES(?,?,?,?,TRUE)", id, username, passwords.encode(bootstrapPassword), role);
    }

    public Map<String,Object> login(String username, String password) {
        var rows = db.queryForList("SELECT * FROM research_user WHERE username=? AND active=TRUE", username);
        if (rows.isEmpty() || password == null || !passwords.matches(password, Objects.toString(rows.getFirst().get("PASSWORD_HASH"), Objects.toString(rows.getFirst().get("password_hash"), ""))))
            throw new ResponseStatusException(UNAUTHORIZED, "用户名或密码错误");
        var row = lower(rows.getFirst());
        int id = ((Number) row.get("id")).intValue();
        String token = Jwts.builder().subject(Integer.toString(id)).issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(8 * 3600))).signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8))).compact();
        return Map.of("token", token, "user", Map.of("id", id, "username", row.get("username"), "role", row.get("role")));
    }

    public int require(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) throw new ResponseStatusException(UNAUTHORIZED, "请先登录");
        try {
            String subject = Jwts.parser().verifyWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8))).build().parseSignedClaims(header.substring(7)).getPayload().getSubject();
            int id = Integer.parseInt(subject); requireActive(id); return id;
        } catch (ResponseStatusException failure) { throw failure; }
        catch (Exception failure) { throw new ResponseStatusException(UNAUTHORIZED, "登录已过期"); }
    }

    public void requireActive(int id) {
        if (db.queryForObject("SELECT COUNT(*) FROM research_user WHERE id=? AND active=TRUE AND role IN ('teacher','admin')", Integer.class, id) != 1)
            throw new ResponseStatusException(FORBIDDEN, "账号无科研工作区权限");
    }

    private Map<String,Object> lower(Map<String,Object> value) {
        var result = new HashMap<String,Object>(); value.forEach((k,v) -> result.put(k.toLowerCase(Locale.ROOT), v)); return result;
    }
}
