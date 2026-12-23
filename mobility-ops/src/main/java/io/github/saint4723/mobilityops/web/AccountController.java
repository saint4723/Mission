package io.github.saint4723.mobilityops.web;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import io.github.saint4723.mobilityops.account.Accounts;
import io.github.saint4723.mobilityops.account.Accounts.Role;

/** 첫 관리자 만들기, 내 비밀번호 바꾸기, 계정 관리(관리자만). 권한은 SecurityConfig가 정한다. */
@RestController
@RequestMapping("/api")
public class AccountController {
    private final Accounts accounts;

    public AccountController(Accounts accounts) {
        this.accounts = accounts;
    }

    public record Setup(String code, String username, String password) {}

    public record NewAccount(String username, String password, Role role) {}

    public record Change(String password, Role role) {}

    public record MyPassword(String current, String next) {}

    public record View(String username, Role role) {}

    /** setup: 아직 계정이 없어 첫 관리자를 만들어야 하는지. 로그인하지 않았으면 username이 없다 */
    @GetMapping("/session")
    public Map<String, Object> session(Principal who) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("setup", accounts.needsSetup());
        Accounts.Account a = who == null ? null : accounts.find(who.getName());
        if (a != null) {
            out.put("username", a.username());
            out.put("role", a.role());
        }
        return out;
    }

    @PostMapping(path = "/setup", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void setup(@RequestBody Setup s) {
        accounts.setup(s.code(), s.username(), s.password());
    }

    @PostMapping(path = "/password", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void password(@RequestBody MyPassword p, Principal who) {
        if (accounts.check(who.getName(), p.current()) == null) throw new IllegalArgumentException("지금 비밀번호가 맞지 않습니다");
        accounts.password(who.getName(), p.next());
    }

    @GetMapping("/accounts")
    public List<View> list() {
        return accounts.list().stream().map(a -> new View(a.username(), a.role())).toList();
    }

    @PostMapping(path = "/accounts", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void create(@RequestBody NewAccount a) {
        accounts.create(a.username(), a.password(), a.role());
    }

    /** 비밀번호나 권한을 바꾼다. 비운 것은 그대로 둔다 */
    @PostMapping(path = "/accounts/{username}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void change(@PathVariable String username, @RequestBody Change c) {
        if (c.password() != null) accounts.password(username, c.password());
        if (c.role() != null) accounts.role(username, c.role());
    }

    @PostMapping(path = "/accounts/{username}/delete", consumes = MediaType.APPLICATION_JSON_VALUE)
    public void delete(@PathVariable String username) {
        accounts.delete(username);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> bad(IllegalArgumentException e) {
        return Map.of("error", String.valueOf(e.getMessage()));
    }
}
