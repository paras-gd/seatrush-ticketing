package com.ticketing.web;

import com.ticketing.config.security.UserPrincipal;
import com.ticketing.service.AuthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class AuthController {
    public record RegisterReq(@Email @NotBlank String email, @NotBlank @Size(min = 6, max = 100) String password,
                              @NotBlank @Size(max = 100) String name, String role) {}

    public record LoginReq(@NotBlank String email, @NotBlank String password) {}

    private final AuthService auth;
    private final com.ticketing.config.AppProps props;

    public AuthController(AuthService auth, com.ticketing.config.AppProps props) {
        this.auth = auth;
        this.props = props;
    }

    /** Lets the UI know which sign-up options to show. */
    @GetMapping("/auth/config")
    public Map<String, Object> config() {
        return Map.of("organiserSignup", props.allowOrganiserSignup(), "showDemoLogins", props.showDemoLogins());
    }

    @PostMapping("/auth/register")
    public Map<String, Object> register(@Valid @RequestBody RegisterReq r) {
        return auth.register(r.email(), r.password(), r.name(), r.role());
    }

    @PostMapping("/auth/login")
    public Map<String, Object> login(@Valid @RequestBody LoginReq r) {
        return auth.login(r.email(), r.password());
    }

    @GetMapping("/me")
    public Map<String, Object> me(@AuthenticationPrincipal UserPrincipal me) {
        return auth.me(me.id());
    }
}
