package io.github.saint4723.mobilityops.account;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.github.saint4723.mobilityops.account.Accounts.Account;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** 누가 무엇을 할 수 있는지. 고객이 쓰는 화면과 로그인 화면만 로그인 없이 열린다. */
@Configuration
class SecurityConfig {
    /** 로그인한 사람. password는 바꾼 뒤에 이전 로그인을 끊으려고 견주는 값(bcrypt)이다 */
    record Person(String username, String password) implements java.security.Principal {
        @Override
        public String getName() {
            return username;
        }

        @Override
        public String toString() {
            return username;
        }
    }

    @Bean
    static PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /** 이것을 두지 않으면 Spring Boot가 user라는 계정을 스스로 만든다 */
    @Bean
    AuthenticationManager manager(Accounts accounts, LoginGuard guard) {
        return new ProviderManager(new Login(accounts, guard));
    }

    @Bean
    SecurityFilterChain chain(HttpSecurity http, AuthenticationManager manager, Accounts accounts, PlatformProperties props) throws Exception {
        return http
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/login.html", "/login.js", "/track.html", "/track.js", "/guardian.html", "/guardian.js", "/staff.html", "/staff.js", "/store.html", "/store.js", "/request.html", "/request.js", "/points.js", "/seats.html", "/seats.js", "/display.html", "/display.js", "/zones.js", "/style.css", "/webjars/**", "/favicon.ico", "/error", "/actuator/health").permitAll()
                        .requestMatchers("/api/track/*", "/api/track/*/cancel", "/api/track/*/unshare", "/api/guardian/*", "/api/track/*/declare", "/api/track/*/coming", "/api/track/*/choose", "/api/track/*/change", "/api/track/*/points", "/api/track/*/open", "/api/field/*", "/api/field/*/*", "/api/store/*", "/api/store/*/*", "/api/track/*/orders", "/api/track/*/orders/*", "/api/seats/*", "/api/seats/*/*", "/api/session", "/api/setup").permitAll()
                        .requestMatchers("/api/request", "/api/request/*", "/api/seats").access(props.request().open() ? (who, q) -> new AuthorizationDecision(true) : AuthorityAuthorizationManager.hasAnyRole("OPERATOR", "ADMIN"))
                        .requestMatchers("/api/accounts", "/api/accounts/**", "/api/clock", "/api/sim/**", "/api/config/**", "/api/trial/config/**", "/api/services/*/start", "/api/services/*/restart").hasRole("ADMIN")
                        .requestMatchers("/api/password").authenticated()
                        .requestMatchers(HttpMethod.GET, "/", "/*.html", "/*.js", "/api/**").authenticated()
                        .requestMatchers("/api/**").hasAnyRole("OPERATOR", "ADMIN")
                        .anyRequest().denyAll())
                .authenticationManager(manager)
                .formLogin(f -> f.loginPage("/login.html").loginProcessingUrl("/api/login")
                        .successHandler((q, r, who) -> r.setStatus(204))
                        .failureHandler((q, r, e) -> error(r, 401, e.getMessage())))
                .logout(l -> l.logoutUrl("/api/logout").logoutSuccessHandler((q, r, who) -> r.setStatus(204)))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((q, r, x) -> {
                            if (q.getRequestURI().startsWith("/api/")) error(r, 401, "로그인이 필요합니다");
                            else r.sendRedirect("/login.html");
                        })
                        .accessDeniedHandler((q, r, x) -> error(r, 403, x instanceof org.springframework.security.web.csrf.CsrfException ? "화면을 새로 고친 뒤 다시 해 주세요" : "이 일을 할 권한이 없습니다")))
                .csrf(c -> c.spa())
                .headers(h -> h
                        .contentSecurityPolicy(c -> c.policyDirectives("default-src 'self'; img-src 'self' data: https://tile.openstreetmap.org; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'")))
                .requestCache(c -> c.disable())
                .addFilterBefore(new HttpsOnly(props.security().allowHttp()), HeaderWriterFilter.class)
                .addFilterBefore(new StillValid(accounts), AuthorizationFilter.class)
                .build();
    }

    static void error(HttpServletResponse r, int status, String message) throws IOException {
        r.setStatus(status);
        r.setContentType("application/json;charset=UTF-8");
        r.getOutputStream().write(("{\"error\":\"" + message.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    private record Login(Accounts accounts, LoginGuard guard) implements AuthenticationProvider {
        @Override
        public Authentication authenticate(Authentication a) {
            String name = a.getName(), from = a.getDetails() instanceof WebAuthenticationDetails d ? d.getRemoteAddress() : "";
            if (guard.resting(name, from, System.nanoTime())) throw new LockedException("여러 번 틀려 잠시 받지 않습니다. 1분 뒤에 다시 해 주세요");
            Account found = accounts.check(name, String.valueOf(a.getCredentials()));
            if (found == null) {
                guard.failed(name, from, System.nanoTime());
                throw new BadCredentialsException("아이디나 비밀번호가 맞지 않습니다");
            }
            guard.passed(name, from);
            return token(found);
        }

        @Override
        public boolean supports(Class<?> type) {
            return UsernamePasswordAuthenticationToken.class.isAssignableFrom(type);
        }
    }

    private static Authentication token(Account a) {
        return UsernamePasswordAuthenticationToken.authenticated(new Person(a.username(), a.password()), null, List.of(new SimpleGrantedAuthority("ROLE_" + a.role())));
    }

    /** 비밀번호를 바꾸거나 계정을 지우면 이전 로그인을 바로 끊고, 권한을 바꾸면 바로 따른다. */
    private static final class StillValid extends OncePerRequestFilter {
        private final Accounts accounts;

        StillValid(Accounts accounts) {
            this.accounts = accounts;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest q, HttpServletResponse r, FilterChain next) throws ServletException, IOException {
            Authentication who = SecurityContextHolder.getContext().getAuthentication();
            if (who != null && who.getPrincipal() instanceof Person p) {
                Account a = accounts.find(p.username());
                var context = SecurityContextHolder.createEmptyContext();
                if (a != null && a.password().equals(p.password())) context.setAuthentication(token(a));
                SecurityContextHolder.setContext(context);
            }
            next.doFilter(q, r);
        }
    }

    /** 다른 컴퓨터에서 암호화하지 않은 주소(http)로 들어오면 비밀번호가 그대로 보이므로 막는다. */
    private static final class HttpsOnly extends OncePerRequestFilter {
        private final boolean allowHttp;

        HttpsOnly(boolean allowHttp) {
            this.allowHttp = allowHttp;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest q, HttpServletResponse r, FilterChain next) throws ServletException, IOException {
            if (allowHttp || q.isSecure() || InetAddress.ofLiteral(q.getRemoteAddr()).isLoopbackAddress()) {
                next.doFilter(q, r);
                return;
            }
            r.setStatus(403);
            r.setContentType("text/plain;charset=UTF-8");
            r.getOutputStream().write("다른 컴퓨터에서는 https 주소로만 열 수 있습니다. 여는 방법은 mobility-ops/README.md의 '다른 컴퓨터에서 열기'에 있습니다.".getBytes(StandardCharsets.UTF_8));
        }
    }
}
