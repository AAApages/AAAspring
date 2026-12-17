package com.open.spring.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.open.spring.mvc.loginactivity.LoginActivityService;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * What /authenticate tells the login page about the lock: the wrong passwords left before it, how
 * long it lasts, and, from the wrong password that sets it, the seconds left to count down.
 */
class JwtApiControllerLockoutTest {

    private AuthenticationManager authenticationManager;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        authenticationManager = mock(AuthenticationManager.class);
        when(authenticationManager.authenticate(any())).thenThrow(new BadCredentialsException("Bad credentials"));
        JwtApiController controller = new JwtApiController();
        ReflectionTestUtils.setField(controller, "authenticationManager", authenticationManager);
        ReflectionTestUtils.setField(controller, "personJpaRepository", mock(PersonJpaRepository.class));
        ReflectionTestUtils.setField(controller, "loginActivityService", mock(LoginActivityService.class));
        ReflectionTestUtils.setField(controller, "loginFailureLimiter", new LoginFailureLimiter(3, 5));
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private ResultActions login(String body) throws Exception {
        return mvc.perform(post("/authenticate").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void aWrongPasswordSaysHowManyTriesAreLeft() throws Exception {
        login("{\"uid\":\"toby\",\"password\":\"nope\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Authentication failed: INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.triesLeft").value(2))
                .andExpect(jsonPath("$.lockMinutes").value(5));
    }

    @Test
    void theWrongPasswordThatLocksStartsTheCountdown() throws Exception {
        login("{\"uid\":\"toby\",\"password\":\"nope\"}");
        login("{\"uid\":\"toby\",\"password\":\"nope\"}").andExpect(jsonPath("$.triesLeft").value(1));
        login("{\"uid\":\"toby\",\"password\":\"nope\"}")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "300"))
                .andExpect(jsonPath("$.retryAfterSeconds").value(300));
    }

    @Test
    void whileLockedThePasswordIsNotChecked() throws Exception {
        for (int i = 0; i < 3; i++) login("{\"uid\":\"toby\",\"password\":\"nope\"}");
        login("{\"uid\":\"toby\",\"password\":\"right\"}").andExpect(status().isTooManyRequests());
        verify(authenticationManager, times(3)).authenticate(any());
    }

    @Test
    void anUnknownEmailIsAnsweredLikeAWrongPassword() throws Exception {
        login("{\"uid\":\"nobody@example.com\",\"password\":\"nope\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Authentication failed: INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.triesLeft").value(2))
                .andExpect(jsonPath("$.lockMinutes").value(5));
    }
}
