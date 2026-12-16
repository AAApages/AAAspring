package com.open.spring.security;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.loginactivity.LoginActivityService;
import com.open.spring.mvc.loginactivity.LoginEventEntity;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonDetailsService;
import com.open.spring.mvc.person.PersonJpaRepository;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@RestController
public class JwtApiController {

	@Autowired
	private AuthenticationManager authenticationManager;

	@Autowired
	private JwtTokenUtil jwtTokenUtil;

	@Autowired
	private PersonDetailsService personDetailsService;

	@Autowired
	private PersonJpaRepository personJpaRepository;

	@Autowired
	private CookieFactory cookieFactory;

	@Autowired
	private LoginFailureLimiter loginFailureLimiter;

	@Autowired
	private LoginActivityService loginActivityService;

	// Cookie attributes live in CookieFactory.

	@PostMapping("/authenticate")
	public ResponseEntity<?> createAuthenticationToken(@RequestBody Person authenticationRequest, HttpServletRequest request) throws Exception {
		String typed = typedLogin(authenticationRequest);
		if (typed == null) {
			return refused("INVALID_CREDENTIALS", null);
		}
		String resolvedUid = resolveUid(authenticationRequest);
		// An email no account has is counted under the email itself, so it is refused, warned and
		// locked exactly like a wrong password and does not show which emails have accounts.
		String limitKey = resolvedUid != null ? resolvedUid : typed;
		String ip = request.getRemoteAddr();
		Duration locked = loginFailureLimiter.lockRemaining(limitKey, ip);
		if (!locked.isZero()) {
			// Refused before the password is checked, so further guesses learn nothing.
			recordAttempt(resolvedUid, LoginEventEntity.LOCKED, request);
			return lockedOut(locked);
		}
		try {
			if (resolvedUid == null) {
				throw new Exception("INVALID_CREDENTIALS");
			}
			authenticate(resolvedUid, authenticationRequest.getPassword());
		} catch (Exception e) {
			int triesLeft = loginFailureLimiter.recordFailure(limitKey, ip);
			recordAttempt(resolvedUid, LoginEventEntity.FAILURE, request);
			// The wrong password that locks the account already gets the lock and its countdown.
			if (triesLeft == 0) {
				return lockedOut(loginFailureLimiter.lockRemaining(limitKey, ip));
			}
			return refused(e.getMessage(), triesLeft);
		}
		loginFailureLimiter.recordSuccess(resolvedUid, ip);
		
		final UserDetails userDetails = personDetailsService
				.loadUserByUsername(resolvedUid);
		loginActivityService.record(userDetails.getUsername(), LoginEventEntity.SUCCESS, request.getHeader(HttpHeaders.USER_AGENT));

		// Get the roles of the user
		List<String> roles = userDetails.getAuthorities().stream()
			.map(GrantedAuthority::getAuthority)
			.collect(Collectors.toList());

		// Generate the token with the roles
		final String token = jwtTokenUtil.generateToken(userDetails, roles);

		if (token == null) {
			return new ResponseEntity<>("Token generation failed", HttpStatus.INTERNAL_SERVER_ERROR);
		}

		// Built by CookieFactory so that login and logout always agree on name,
		// domain and path -- a delete cookie that differs in any of the three is a
		// different cookie, and the original survives logout.
		ResponseCookie tokenCookie = cookieFactory.jwtCookie(token);

		return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, tokenCookie.toString()).body(resolvedUid + " was authenticated successfully");
	}

	// 401 with the wrong passwords left before the lock and how long the lock lasts, so the login
	// page can warn a student before it happens.
	private ResponseEntity<Map<String, Object>> refused(String reason, Integer triesLeft) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("message", "Authentication failed: " + reason);
		if (triesLeft != null) {
			body.put("triesLeft", triesLeft);
			body.put("lockMinutes", loginFailureLimiter.window().toMinutes());
		}
		return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(body);
	}

	// 429 with the seconds left on the lock. They also go in the body, since a page on another
	// origin cannot read Retry-After.
	private ResponseEntity<Map<String, Object>> lockedOut(Duration locked) {
		long seconds = Math.max(1, (locked.toMillis() + 999) / 1000);
		return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
				.header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds))
				.body(Map.of(
						"message", "Too many failed logins for this account. Try again later or reset your password.",
						"retryAfterSeconds", seconds));
	}

	// What was typed to sign in, uid first, then email; null when both are blank.
	private static String typedLogin(Person authenticationRequest) {
		if (authenticationRequest == null) {
			return null;
		}
		String uid = authenticationRequest.getUid();
		if (uid != null && !uid.isBlank()) {
			return uid;
		}
		String email = authenticationRequest.getEmail();
		return email != null && !email.isBlank() ? email : null;
	}

	// Only an account that exists gets an event: a guessed uid has no owner to show it to.
	private void recordAttempt(String uid, String outcome, HttpServletRequest request) {
		if (uid == null) {
			return;
		}
		Person person = personJpaRepository.findByUid(uid);
		if (person != null) {
			loginActivityService.record(person.getUid(), outcome, request.getHeader(HttpHeaders.USER_AGENT));
		}
	}

	private String resolveUid(Person authenticationRequest) {
		if (authenticationRequest == null) {
			return null;
		}
		String uid = authenticationRequest.getUid();
		if (uid != null && !uid.isBlank()) {
			if (uid.contains("@")) {
				Person person = personJpaRepository.findByEmail(uid);
				return person != null ? person.getUid() : null;
			}
			return uid;
		}
		String email = authenticationRequest.getEmail();
		if (email != null && !email.isBlank()) {
			Person person = personJpaRepository.findByEmail(email);
			return person != null ? person.getUid() : null;
		}
		return null;
	}

	private void authenticate(String username, String password) throws Exception {
		try {
			authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(username, password));
		} catch (DisabledException e) {
			throw new Exception("USER_DISABLED", e);
		} catch (BadCredentialsException e) {
			throw new Exception("INVALID_CREDENTIALS", e);
		} catch (Exception e) {
			throw new Exception(e);
		}
	}
	@RestController
	public class CustomLogoutController {

    private final SecurityContextLogoutHandler logoutHandler = new SecurityContextLogoutHandler();
	
		@PostMapping("/api/logout")
		public String performLogout(Authentication authentication, HttpServletRequest request, HttpServletResponse response) {
			// Perform logout using SecurityContextLogoutHandler
			logoutHandler.logout(request, response, authentication);

			// Mirrors the cookies issued at login, domain included.
			ResponseCookie jwtCookie = cookieFactory.expiredJwtCookie();
			ResponseCookie sessionCookie = cookieFactory.expiredSessionCookie();

			// Set the cookies in the response to effectively "remove" them
			response.addHeader(HttpHeaders.SET_COOKIE, jwtCookie.toString());
			response.addHeader(HttpHeaders.SET_COOKIE, sessionCookie.toString());
			// Also clears any pre-CookieFactory JWT cookie shape a browser might still be
			// holding (host-only, or Domain=localhost from local dev).
			response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.expiredJwtHostOnlyCookie().toString());
			response.addHeader(HttpHeaders.SET_COOKIE, cookieFactory.expiredJwtLegacyLocalhostCookie().toString());
	
			// Optional: You can also clear the "Authorization" header if needed
			response.setHeader("Authorization", null);
	
			// Redirect user to home page after logout
			return "redirect:/home";
		}
	}

}




	

