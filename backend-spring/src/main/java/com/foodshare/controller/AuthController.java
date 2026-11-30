package com.foodshare.controller;

import com.foodshare.dto.LoginRequestDTO;
import com.foodshare.dto.RegisterRequestDTO;
import com.foodshare.model.User;
import com.foodshare.repository.UserRepository;
import com.foodshare.service.AuthService;
import com.foodshare.service.EmailVerificationService;
import com.foodshare.service.SignupEmailVerificationService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final UserRepository userRepository;
    private final EmailVerificationService emailVerification;
    private final SignupEmailVerificationService signupEmailVerification;

    public AuthController(AuthService authService, UserRepository userRepository,
                          EmailVerificationService emailVerification, SignupEmailVerificationService signupEmailVerification) {
        this.authService = authService;
        this.userRepository = userRepository;
        this.emailVerification = emailVerification;
        this.signupEmailVerification = signupEmailVerification;
    }

    @PostMapping("/login")
    public ResponseEntity<Map<String, Object>> login(@Valid @RequestBody LoginRequestDTO req) {
        User user = requireUnblockedUser(req);
        if (emailVerification.isPending(user)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                    "error", "Check your email and confirm your address before signing in.",
                    "code", "EMAIL_VERIFICATION_REQUIRED"));
        }
        return ResponseEntity.ok(Map.of("user", user));
    }

    private User requireUnblockedUser(LoginRequestDTO req) {
        User user = authService.login(req.getEmail(), req.getPassword())
                .orElseThrow(() -> new IllegalArgumentException("Invalid email or password"));
        // Checked only after the password matched, so it never reveals which emails exist.
        if (user.isBlocked()) {
            String reason = user.getBlockReason() == null ? "" : user.getBlockReason().trim();
            if (!reason.isEmpty() && !reason.matches(".*[.!?]$")) reason += ".";
            throw new IllegalStateException("This account has been blocked by an administrator"
                    + (reason.isEmpty() ? "." : ": " + reason)
                    + " Contact support if you think this is a mistake.");
        }
        return user;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> register(@Valid @RequestBody RegisterRequestDTO req) {
        User user = authService.register(req);
        return Map.of("user", user, "message", "Registered. Awaiting admin verification.");
    }

    @PostMapping("/signup-email/send")
    public Map<String, Object> sendSignupCode(@Valid @RequestBody SignupCodeRequest req) {
        if (!signupEmailVerification.isRequired()) {
            return Map.of("required", false);
        }
        return Map.of("required", true, "challengeId", signupEmailVerification.sendCode(req.email()));
    }

    @PostMapping("/signup-email/verify")
    public Map<String, String> verifySignupCode(@Valid @RequestBody VerifySignupCodeRequest req) {
        return Map.of("emailVerificationToken", signupEmailVerification.verifyCode(req.email(), req.challengeId(), req.code()));
    }

    @ExceptionHandler(SignupEmailVerificationService.ResendTooSoonException.class)
    @ResponseStatus(HttpStatus.TOO_MANY_REQUESTS)
    public Map<String, String> handleSignupResendTooSoon() {
        return Map.of("error", "Wait a minute before requesting another code.");
    }

    @ExceptionHandler(SignupEmailVerificationService.ProofRequiredException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> handleSignupProofRequired() {
        return Map.of("error", "Verify your email again to finish creating your account.", "code", "SIGNUP_EMAIL_VERIFICATION_REQUIRED");
    }

    @ExceptionHandler(EmailVerificationService.UnavailableException.class)
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String, String> handleEmailVerificationUnavailable() {
        return Map.of("error", "Email verification is temporarily unavailable. Please try registering later.");
    }

    @PostMapping("/verify-email")
    public Map<String, String> verifyEmail(@RequestBody VerifyEmailRequest req) {
        emailVerification.confirm(req.token());
        return Map.of("message", "Email verified. You can sign in now.");
    }

    @PostMapping("/resend-verification")
    public ResponseEntity<Map<String, String>> resendVerification(@Valid @RequestBody LoginRequestDTO req) {
        return switch (emailVerification.resend(requireUnblockedUser(req))) {
            case SENT -> ResponseEntity.ok(Map.of("message", "A new verification link is on its way."));
            case WAIT -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(Map.of("error", "Wait a minute before requesting another link, or try signing in again."));
            case NOT_PENDING -> ResponseEntity.badRequest()
                    .body(Map.of("error", "This account is ready to sign in."));
            case UNAVAILABLE -> ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "Email delivery is temporarily unavailable. Try again in a minute."));
        };
    }

    public record VerifyEmailRequest(String token) {}

    public record SignupCodeRequest(
            @NotBlank @Size(max = 254) @Pattern(regexp = RegisterRequestDTO.EMAIL_REGEX,
                    message = "Please enter a valid email address") String email) {}

    public record VerifySignupCodeRequest(
            @NotBlank @Size(max = 254) @Pattern(regexp = RegisterRequestDTO.EMAIL_REGEX,
                    message = "Please enter a valid email address") String email,
            @NotBlank @Size(max = 36) String challengeId,
            @NotBlank @Pattern(regexp = "[0-9]{6}", message = "Enter the six-digit code from your email") String code) {}

    @GetMapping("/me/{id}")
    public Map<String, Object> me(@PathVariable String id) {
        User user = userRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("User not found"));
        return Map.of("user", user);
    }
}
