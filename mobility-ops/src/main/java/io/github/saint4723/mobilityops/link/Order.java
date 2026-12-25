package io.github.saint4723.mobilityops.link;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 차량 한 대에 보내는 주문. 같은 차량에 새 주문을 보내면 이전 주문을 대신한다.
 *
 * @param from 시작할 단계 번호. 이어서 하는 주문은 앞 단계를 건너뛴다
 * @param proofs 접점마다 차량이 사람을 확인할 때 쓸 검증 정보. 코드 자체는 보내지 않는다
 */
public record Order(String orderId, String agentId, List<Step> steps, int from, Map<String, Proof> proofs) {
    public Order(String orderId, String agentId, List<Step> steps, int from) {
        this(orderId, agentId, steps, from, Map.of());
    }

    /** method: pin이면 숫자를 누르고 qr이면 QR코드를 비춘다. hash: 누른 값에 salt를 앞에 붙여 만든 SHA-256(16진수)과 같으면 맞다 */
    public record Proof(String method, String salt, String hash) {
        public static Proof of(String method, String salt, String code) {
            return new Proof(method, salt, hash(salt, code));
        }

        public boolean matches(String code) {
            return code != null && MessageDigest.isEqual(hash.getBytes(StandardCharsets.UTF_8), hash(salt, code).getBytes(StandardCharsets.UTF_8));
        }

        private static String hash(String salt, String code) {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((salt + code).getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
