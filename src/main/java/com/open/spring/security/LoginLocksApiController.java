package com.open.spring.security;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * Accounts the wrong-password cap has locked, for teachers and admins (SecurityConfig): a student
 * locked out in class can be let back in without waiting out the window.
 */
@RestController
@RequestMapping("/api/login-locks")
@RequiredArgsConstructor
public class LoginLocksApiController {

    private final LoginFailureLimiter limiter;

    /** GET /api/login-locks: [{"uid", "retryAfterSeconds"}], longest lock first. */
    @GetMapping
    public List<Map<String, Object>> locks() {
        return limiter.locks().entrySet().stream()
                .map(lock -> Map.<String, Object>of(
                        "uid", lock.getKey(),
                        "retryAfterSeconds", (lock.getValue().toMillis() + 999) / 1000))
                .toList();
    }

    /** DELETE /api/login-locks/{uid}: ends the account's locks; 404 when it had none. */
    @DeleteMapping("/{uid}")
    public ResponseEntity<Void> unlock(@PathVariable String uid) {
        return limiter.unlock(uid) ? ResponseEntity.noContent().build() : new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }
}
