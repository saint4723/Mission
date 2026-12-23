package io.github.saint4723.mobilityops.account;

import java.security.SecureRandom;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;

/** 로그인 계정. 수가 적으므로 모두 메모리에 두고, 바꿀 때 DB에 함께 쓴다. */
@Component
public class Accounts {
    /** VIEWER는 보기만, OPERATOR는 요청과 임무 조작, ADMIN은 시계와 설정, 계정까지 */
    public enum Role { VIEWER, OPERATOR, ADMIN }

    public record Account(String username, String password, Role role) {}

    private static final Logger log = LoggerFactory.getLogger(Accounts.class);
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9가-힣._-]{2,30}");
    private static final int MIN = 10, MAX = 64; // bcrypt는 72바이트까지만 본다
    private static final int CODE_TRIES = 10;

    private final JdbcTemplate db;
    private final PasswordEncoder encoder;
    private final Map<String, Account> all = new TreeMap<>();
    private final String nobody; // 없는 계정도 같은 시간이 걸리게 견줄 값
    private String setupCode;
    private int codeFails;

    public Accounts(JdbcTemplate db, PasswordEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
        this.nobody = encoder.encode("없는 계정");
    }

    @PostConstruct
    synchronized void open() {
        all.clear();
        db.query("select username, password, role from account", (r, i) -> new Account(r.getString(1), r.getString(2), Role.valueOf(r.getString(3)))).forEach(a -> all.put(a.username(), a));
        setupCode = null;
        if (all.isEmpty()) newCode();
    }

    /** 첫 관리자 계정은 서버를 띄운 사람만 만들 수 있도록, 서버 기록에만 나오는 코드를 받는다. */
    private void newCode() {
        String letters = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
        SecureRandom r = new SecureRandom();
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 10; i++) s.append(letters.charAt(r.nextInt(letters.length())));
        setupCode = s.toString();
        codeFails = 0;
        // 한국어 Windows의 Eclipse Console은 설정에 따라 한글이 깨지므로, 코드를 찾을 수 있게 영문도 함께 적는다
        log.warn("SETUP CODE: {} (아직 계정이 없습니다. 관제 화면을 열고 이 설치 코드로 관리자 계정을 만드세요)", setupCode);
    }

    public synchronized boolean needsSetup() {
        return all.isEmpty();
    }

    synchronized String setupCode() {
        return setupCode;
    }

    public synchronized void setup(String code, String username, String password) {
        require(all.isEmpty(), "이미 계정이 있습니다. 로그인해 주세요");
        if (code == null || !setupCode.equals(code.strip().toUpperCase())) {
            if (++codeFails >= CODE_TRIES) newCode();
            throw new IllegalArgumentException("코드가 맞지 않습니다. 서버를 실행한 창(Eclipse의 Console)에서 SETUP CODE 뒤에 나온 코드를 넣어 주세요");
        }
        create(username, password, Role.ADMIN);
        setupCode = null;
    }

    public synchronized List<Account> list() {
        return List.copyOf(all.values());
    }

    public synchronized Account find(String username) {
        return username == null ? null : all.get(username);
    }

    /** 비밀번호가 맞으면 계정, 아니면 null */
    public Account check(String username, String password) {
        Account a = find(username);
        boolean ok = encoder.matches(password == null || password.length() > MAX ? "" : password, a == null ? nobody : a.password());
        return ok && a != null ? a : null;
    }

    public synchronized void create(String username, String password, Role role) {
        require(username != null && NAME.matcher(username).matches(), "아이디는 한글, 영문, 숫자와 . _ - 로 2~30자여야 합니다");
        require(all.keySet().stream().noneMatch(username::equalsIgnoreCase), "이미 있는 아이디입니다");
        require(role != null, "권한을 골라 주세요");
        Account a = new Account(username, encode(username, password), role);
        db.update("insert into account (username, password, role) values (?, ?, ?)", a.username(), a.password(), a.role().name());
        all.put(username, a);
    }

    public synchronized void password(String username, String password) {
        Account a = existing(username);
        save(new Account(username, encode(username, password), a.role()));
    }

    public synchronized void role(String username, Role role) {
        Account a = existing(username);
        require(role != null, "권한을 골라 주세요");
        require(role == Role.ADMIN || !lastAdmin(a), "관리자가 한 명은 있어야 합니다");
        save(new Account(username, a.password(), role));
    }

    public synchronized void delete(String username) {
        require(!lastAdmin(existing(username)), "관리자가 한 명은 있어야 합니다");
        db.update("delete from account where username = ?", username);
        all.remove(username);
    }

    private boolean lastAdmin(Account a) {
        return a.role() == Role.ADMIN && all.values().stream().filter(o -> o.role() == Role.ADMIN).count() == 1;
    }

    private void save(Account a) {
        db.update("update account set password = ?, role = ? where username = ?", a.password(), a.role().name(), a.username());
        all.put(a.username(), a);
    }

    private Account existing(String username) {
        Account a = find(username);
        require(a != null, "없는 계정입니다: " + username);
        return a;
    }

    private String encode(String username, String password) {
        require(password != null && password.length() >= MIN && password.length() <= MAX && password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72, "비밀번호는 " + MIN + "자 이상이어야 하고 너무 길면 안 됩니다");
        require(!password.toLowerCase().contains(username.toLowerCase()), "비밀번호에 아이디를 넣을 수 없습니다");
        require(password.chars().distinct().count() >= 5, "비밀번호가 너무 단순합니다");
        return encoder.encode(password);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
