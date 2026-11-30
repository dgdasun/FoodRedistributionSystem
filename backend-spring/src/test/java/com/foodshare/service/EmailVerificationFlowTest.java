package com.foodshare.service;

import com.foodshare.config.GlobalExceptionHandler;
import com.foodshare.controller.AuthController;
import com.foodshare.dto.LoginRequestDTO;
import com.foodshare.dto.RegisterRequestDTO;
import com.foodshare.model.User;
import com.foodshare.repository.UserRepository;
import com.mongodb.client.result.UpdateResult;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockMakers;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.IndexOperations;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.util.Optional;

import static com.foodshare.service.SignupEmailVerificationService.SignupVerification;
import static org.hamcrest.Matchers.matchesPattern;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EmailVerificationFlowTest {
    private static final String EMAIL = "donor@example.com";
    private static final String CODE = "012345";
    private static final String BREVO_URL = "https://api.brevo.com/v3/smtp/email";
    private final UserRepository users = mock(UserRepository.class, withSettings().mockMaker(MockMakers.SUBCLASS));
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder(4);
    private final NotificationService notifications = mock(NotificationService.class, withSettings().mockMaker(MockMakers.SUBCLASS));
    private final MongoTemplate mongo = mock(MongoTemplate.class, withSettings().mockMaker(MockMakers.SUBCLASS));
    private final RestTemplate http = new RestTemplate();
    private final MockRestServiceServer brevoApi = MockRestServiceServer.bindTo(http).build();
    private final BrevoEmailService brevo = new BrevoEmailService(http, "test-key", "sender@example.com");

    @Test
    void defaultsToVerificationAndMissingCredentialsLeaveExistingSignInAvailable() throws Exception {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(new MockEnvironment());
            context.getBeanFactory().registerSingleton("mongoTemplate", mongo);
            context.registerBean(BrevoEmailService.class, () -> new BrevoEmailService(http, "", ""));
            context.register(EmailVerificationService.class);
            context.refresh();

            var legacy = context.getBean(EmailVerificationService.class);
            var signup = new SignupEmailVerificationService(mongo, context.getBean(BrevoEmailService.class), legacy, passwords);
            var controller = controller(legacy, signup);
            var mvc = MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new GlobalExceptionHandler()).build();
            mvc.perform(post("/api/auth/signup-email/send").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"email\":\"donor@example.com\"}")).andExpect(status().isServiceUnavailable());

            var existing = new User();
            existing.setPasswordHash(passwords.encode("test-password"));
            when(users.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(existing));
            assertEquals(HttpStatus.OK, controller.login(credentials()).getStatusCode());
            verify(users, never()).save(any(User.class));
            verifyNoInteractions(mongo, notifications);
            brevoApi.verify();
        }
    }

    @Test
    void directRegistrationRequiresProofBeforeSavingAUser() throws Exception {
        var service = legacy(true);
        var mvc = MockMvcBuilders.standaloneSetup(controller(service, signup(service)))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
                {"role":"donor","name":"Example donor","email":"donor@example.com",
                 "password":"test-password","organizationName":"Example organization"}
                """)).andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.code").value("SIGNUP_EMAIL_VERIFICATION_REQUIRED"));
        verify(users, never()).save(any(User.class));
        verifyNoInteractions(mongo, notifications);
    }

    @Test
    void sendingACodeDoesNotCreateAnAccountAndResendIsRateLimited() {
        var indexes = mock(IndexOperations.class, withSettings().mockMaker(MockMakers.SUBCLASS));
        when(mongo.indexOps(SignupVerification.class)).thenReturn(indexes);
        when(mongo.upsert(any(Query.class), any(Update.class), eq(SignupVerification.class)))
                .thenReturn(UpdateResult.acknowledged(0, 0L, null))
                .thenThrow(new DuplicateKeyException("Existing email in cooldown"));
        brevoApi.expect(requestTo(BREVO_URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("api-key", "test-key"))
                .andExpect(jsonPath("$.to[0].email").value(EMAIL))
                .andExpect(jsonPath("$.subject").value("Your Zero Waste signup code"))
                .andExpect(jsonPath("$.textContent").value(matchesPattern("(?s).*code is [0-9]{6}\\..*")))
                .andRespond(withStatus(HttpStatus.CREATED));

        var signup = signup(legacy(true));
        assertFalse(signup.sendCode(EMAIL).isBlank());
        assertThrows(SignupEmailVerificationService.ResendTooSoonException.class, () -> signup.sendCode(EMAIL));
        verifyNoInteractions(users, notifications);
        brevoApi.verify();
    }

    @Test
    void verificationConsumesTheCodeAndCapsFailedAttempts() {
        var signup = signup(legacy(true));
        var stored = new SignupVerification("email-id", passwords.encode(CODE));
        when(mongo.findAndModify(any(Query.class), any(Update.class), eq(SignupVerification.class)))
                .thenReturn(stored, stored, null);
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(SignupVerification.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));

        assertThrows(IllegalArgumentException.class, () -> signup.verifyCode(EMAIL, "challenge", "999999"));
        assertEquals(43, signup.verifyCode(EMAIL, "challenge", CODE).length());
        assertThrows(IllegalArgumentException.class, () -> signup.verifyCode(EMAIL, "challenge", CODE));
        var attempts = ArgumentCaptor.forClass(Query.class);
        verify(mongo, times(3)).findAndModify(attempts.capture(), any(Update.class), eq(SignupVerification.class));
        assertTrue(attempts.getValue().getQueryObject().get("attemptsRemaining", Document.class).containsKey("$gt"));
        verifyNoInteractions(users);
    }

    @Test
    void validProofCreatesAnAccountThatCanSignInAndCannotBeReused() {
        var service = legacy(true);
        var controller = controller(service, signup(service));
        when(users.save(any(User.class))).thenAnswer(call -> call.getArgument(0));
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(SignupVerification.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null), UpdateResult.acknowledged(0, 0L, null));

        var request = signupRequest();
        request.setEmailVerificationToken("a".repeat(43));
        var registration = controller.register(request);
        assertThrows(SignupEmailVerificationService.ProofRequiredException.class, () -> controller.register(request));
        verify(users, times(1)).save(any(User.class));
        var claim = ArgumentCaptor.forClass(Query.class);
        verify(mongo, times(2)).updateFirst(claim.capture(), any(Update.class), eq(SignupVerification.class));
        assertEquals(EmailVerificationService.hash(EMAIL), claim.getValue().getQueryObject().get("id"));

        User user = (User) registration.get("user");
        assertFalse(user.isVerified());
        assertFalse(user.isEmailVerificationRequired());
        when(users.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(user));
        assertEquals(HttpStatus.OK, controller.login(credentials()).getStatusCode());
        verify(notifications).notifyAdmins(eq("verification"), anyString());
        brevoApi.verify();
    }

    @Test
    void explicitDisablePreservesRegistrationAndPreviouslyPendingAccountsStillUseTheirLink() {
        var disabled = legacy(false);
        when(users.save(any(User.class))).thenAnswer(call -> call.getArgument(0));
        var oldController = controller(disabled, signup(disabled));
        assertTrue(oldController.register(signupRequest()).containsKey("user"));
        assertEquals(Boolean.FALSE, oldController.sendSignupCode(new AuthController.SignupCodeRequest(EMAIL)).get("required"));
        verifyNoInteractions(mongo);

        var pending = new User();
        pending.setId("a".repeat(24));
        pending.setPasswordHash(passwords.encode("test-password"));
        pending.setEmailVerificationRequired(true);
        when(users.findByEmailIgnoreCase(EMAIL)).thenReturn(Optional.of(pending));
        var legacy = legacy(true);
        var controller = controller(legacy, signup(legacy));
        assertEquals(HttpStatus.FORBIDDEN, controller.login(credentials()).getStatusCode());
        when(mongo.updateFirst(any(Query.class), any(Update.class), eq(EmailVerificationService.Verification.class)))
                .thenReturn(UpdateResult.acknowledged(1, 1L, null));
        controller.verifyEmail(new AuthController.VerifyEmailRequest("a".repeat(24) + "." + "b".repeat(43)));
        when(mongo.exists(any(Query.class), eq(EmailVerificationService.Verification.class))).thenReturn(true);
        assertEquals(HttpStatus.OK, controller.login(credentials()).getStatusCode());
    }

    private EmailVerificationService legacy(boolean enabled) {
        return new EmailVerificationService(mongo, brevo, enabled, "http://localhost:5173");
    }

    private SignupEmailVerificationService signup(EmailVerificationService legacy) {
        return new SignupEmailVerificationService(mongo, brevo, legacy, passwords);
    }

    private AuthController controller(EmailVerificationService legacy, SignupEmailVerificationService signup) {
        return new AuthController(new AuthService(users, passwords, notifications, signup), users, legacy, signup);
    }

    private RegisterRequestDTO signupRequest() {
        var request = new RegisterRequestDTO();
        request.setName("Example donor");
        request.setRole("donor");
        request.setEmail(EMAIL);
        request.setPassword("test-password");
        return request;
    }

    private LoginRequestDTO credentials() {
        var request = new LoginRequestDTO();
        request.setEmail(EMAIL);
        request.setPassword("test-password");
        return request;
    }
}
