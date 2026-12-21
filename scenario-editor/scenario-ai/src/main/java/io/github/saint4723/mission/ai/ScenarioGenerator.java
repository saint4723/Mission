package io.github.saint4723.mission.ai;

import java.util.List;
import java.util.Map;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.CredentialResolutionException;
import com.anthropic.errors.NoCredentialsException;
import com.anthropic.errors.OverloadedException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.models.beta.AnthropicBeta;
import com.anthropic.models.beta.messages.MessageCreateParams;
import com.anthropic.models.beta.messages.StructuredMessageCreateParams;

/**
 * 서술(자연어)로 PBV 운행·배송로봇 배송 시나리오 초안을 만든다. Claude API의 구조화 출력으로
 * {@link ScenarioDraft}를 받는다. 결과는 초안이며, 사람이 지도와 폼에서 확인·수정하는 것을 전제로 한다.
 */
public final class ScenarioGenerator implements AutoCloseable {
    public static final String MODEL = "claude-opus-5-5";

    private final String apiKey;
    private AnthropicClient client;

    /** apiKey가 비어 있으면 ANTHROPIC_API_KEY 환경 변수나 `ant auth login` 로그인 정보를 쓴다. */
    public ScenarioGenerator(String apiKey) {
        this.apiKey = apiKey;
    }

    private AnthropicClient client() {
        if (client == null) {
            client = apiKey == null || apiKey.isBlank()
                    ? AnthropicOkHttpClient.fromEnv()
                    : AnthropicOkHttpClient.builder().apiKey(apiKey.strip()).build();
        }
        return client;
    }

    /** 생성 요청의 입력. */
    public record Request(
            String description,
            String today,
            String mapId,
            double originLat,
            double originLon,
            Map<String, Object> pbvInputs,
            Map<String, Object> robotInputs,
            List<String> existingRoutes,
            String currentYaml) {}

    public static final class GenerationException extends Exception {
        public GenerationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public ScenarioDraft generate(Request req) throws GenerationException {
        StructuredMessageCreateParams<ScenarioDraft> params = params(req);
        try {
            var msg = client().beta().messages().create(params);
            if (msg.stopReason().isPresent() && "refusal".equals(msg.stopReason().get().toString())) {
                throw new GenerationException("Claude가 이 요청을 처리하지 않았습니다. 서술을 바꿔 다시 시도해 주세요.", null);
            }
            if (msg.stopReason().isPresent() && "max_tokens".equals(msg.stopReason().get().toString())) {
                throw new GenerationException("응답이 길어 중간에 끊겼습니다. 서술을 나눠 다시 시도해 주세요.", null);
            }
            return msg.content().stream()
                    .flatMap(b -> b.text().stream())
                    .map(t -> t.text())
                    .findFirst()
                    .orElseThrow(() -> new GenerationException("응답에 시나리오가 없습니다.", null));
        } catch (NoCredentialsException | CredentialResolutionException e) {
            throw new GenerationException("Claude API 인증 정보가 없습니다. 터미널에서 `ant auth login`으로 로그인하거나, ANTHROPIC_API_KEY 환경 변수를 설정한 뒤 서버를 다시 실행해 주세요.", e);
        } catch (UnauthorizedException | PermissionDeniedException e) {
            throw new GenerationException("Claude API 인증에 실패했습니다. ANTHROPIC_API_KEY 환경 변수(또는 editor.anthropic-api-key 설정)나 `ant auth login` 로그인을 확인해 주세요.", e);
        } catch (RateLimitException | OverloadedException e) {
            throw new GenerationException("요청이 몰려 처리하지 못했습니다. 잠시 뒤 다시 시도해 주세요.", e);
        } catch (AnthropicServiceException e) {
            throw new GenerationException("Claude API 오류 (" + e.statusCode() + "): " + e.getMessage(), e);
        } catch (GenerationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new GenerationException("Claude API를 호출하지 못했습니다: " + e.getMessage(), e);
        }
    }

    /**
     * 요청 본문. effort는 지정하지 않아 이 모델의 기본값(medium)으로 돈다. 구조화 출력 스키마는 build() 때
     * SDK가 로컬에서 먼저 검사한다.
     */
    static StructuredMessageCreateParams<ScenarioDraft> params(Request req) {
        return MessageCreateParams.builder()
                .model(MODEL)
                .maxTokens(16000L)
                .system(Prompts.SYSTEM)
                .outputConfig(ScenarioDraft.class)
                // 안전 분류기가 거절하면 서버가 다른 모델로 다시 시도한다
                .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                .fallbacksDefault()
                .addUserMessage(Prompts.user(req))
                .build();
    }

    @Override
    public void close() {
        if (client != null) client.close();
    }
}
