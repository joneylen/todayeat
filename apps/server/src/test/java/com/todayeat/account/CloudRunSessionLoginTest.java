package com.todayeat.account;

import com.todayeat.common.ApiError;
import com.todayeat.common.ApiException;
import com.todayeat.common.ApiResponses;
import com.todayeat.integration.WeChatClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.node.JsonNodeFactory;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CloudRunSessionLoginTest {
    private static final Instant NOW = Instant.parse("2026-12-31T00:00:00Z");
    private static final String APPID = "wx3d07daa33a436854";
    private static final UUID ACCOUNT = UUID.fromString("11111111-1111-4111-8111-111111111111");

    @Test
    void trustedCloudRunHeadersIssueNormalSessionWithoutWeChatExchange() {
        var harness = harness(true, APPID);
        var response = harness.controller().login(payload("cloudrun-preview"),
                request(APPID, "x-wx-source", "o-cloud-preview"));
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        @SuppressWarnings("unchecked")
        var body = (ApiResponses.Success<SessionService.IssuedSession>) response.getBody();
        assertThat(body.code()).isEqualTo("OK");
        assertThat(body.data().expiresAt()).isEqualTo(NOW.plusSeconds(86400));
        assertThat(body.data().token()).matches("[A-Za-z0-9_-]{43}");
        verify(harness.weChat(), never()).exchange(anyString());
        verify(harness.accounts()).resolve("o-cloud-preview");
        var hash = ArgumentCaptor.forClass(byte[].class);
        verify(harness.sessions()).insert(hash.capture(), org.mockito.ArgumentMatchers.eq(ACCOUNT),
                org.mockito.ArgumentMatchers.eq(NOW.plusSeconds(86400)));
        assertThat(hash.getValue()).hasSize(32);
    }

    @Test
    void disabledSwitchOrWrongAppidLeavesOrdinaryLoginUntouched() {
        var disabled = harness(false, APPID);
        when(disabled.weChat().exchange("cloudrun-preview")).thenReturn("wechat-openid");
        var reply = disabled.controller().login(payload("cloudrun-preview"),
                request(APPID, "x-wx-source", "o-cloud-preview"));
        assertThat(reply.getStatusCode().value()).isEqualTo(200);
        verify(disabled.weChat()).exchange("cloudrun-preview");
        verify(disabled.accounts(), never()).resolve("o-cloud-preview");

        var mismatch = harness(true, APPID);
        when(mismatch.weChat().exchange("cloudrun-preview")).thenReturn("wechat-openid");
        var rejected = mismatch.controller().login(payload("cloudrun-preview"),
                request("wx0000000000000000", "x-wx-source", "o-cloud-preview"));
        assertThat(rejected.getStatusCode().value()).isEqualTo(200);
        verify(mismatch.weChat()).exchange("cloudrun-preview");
        verify(mismatch.accounts(), never()).resolve("o-cloud-preview");
    }

    @Test
    void missingWeChatSourceOrOpenidFallsBackToCodeExchange() {
        var harness = harness(true, "");
        when(harness.weChat().exchange("cloudrun-preview")).thenReturn("wechat-openid");
        assertThat(harness.controller().login(payload("cloudrun-preview"),
                request(APPID, null, "o-cloud-preview")).getStatusCode().value()).isEqualTo(200);
        assertThat(harness.controller().login(payload("cloudrun-preview"),
                request(APPID, "x-wx-source", " ")).getStatusCode().value()).isEqualTo(200);
        verify(harness.weChat(), org.mockito.Mockito.times(2)).exchange("cloudrun-preview");
    }

    @Test
    void blankOpenidIsRejectedAndAccessCheckStillApplies() {
        var harness = harness(true, APPID);
        assertThatThrownBy(() -> harness.service().loginWithOpenid("  "))
                .isInstanceOf(ApiException.class)
                .extracting("error").isEqualTo(ApiError.LOGIN_CODE_INVALID);
        org.mockito.Mockito.doThrow(ApiError.INTERNAL_ACCESS_DENIED.exception())
                .when(harness.access()).requireApproved(ACCOUNT);
        assertThatThrownBy(() -> harness.service().loginWithOpenid("o-cloud-preview"))
                .isInstanceOf(ApiException.class)
                .extracting("error").isEqualTo(ApiError.INTERNAL_ACCESS_DENIED);
    }

    private record Harness(SessionController controller, SessionService service, WeChatClient weChat,
                           AccountService accounts, InternalAccess access, SessionRepository sessions) {}

    private Harness harness(boolean enabled, String expectedAppid) {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW);
        WeChatClient weChat = mock(WeChatClient.class);
        AccountService accounts = mock(AccountService.class);
        when(accounts.resolve(anyString())).thenReturn(ACCOUNT);
        InternalAccess access = mock(InternalAccess.class);
        SessionRepository sessions = mock(SessionRepository.class);
        SessionService service = new SessionService(weChat, accounts, access, sessions, clock);
        CloudRunProperties properties = new CloudRunProperties();
        properties.setOpenidLoginEnabled(enabled);
        properties.setExpectedAppid(expectedAppid);
        return new Harness(new SessionController(service, new SimpleMeterRegistry(), properties),
                service, weChat, accounts, access, sessions);
    }

    private static jakarta.servlet.http.HttpServletRequest request(String appid, String source, String openid) {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-WX-APPID")).thenReturn(appid);
        when(request.getHeader("X-WX-SOURCE")).thenReturn(source);
        when(request.getHeader("X-WX-OPENID")).thenReturn(openid);
        return request;
    }

    private static tools.jackson.databind.JsonNode payload(String code) {
        return JsonNodeFactory.instance.objectNode().put("code", code);
    }
}
