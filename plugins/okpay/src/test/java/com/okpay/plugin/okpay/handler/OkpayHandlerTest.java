package com.okpay.plugin.okpay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.model.BizRequest;
import com.okpay.plugin.model.ChannelSnapshot;
import com.okpay.plugin.model.CompleteBizRequest;
import com.okpay.plugin.model.ConfigSnapshot;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.model.LockExtResult;
import com.okpay.plugin.model.NotifyResponse;
import com.okpay.plugin.model.OrderSnapshot;
import com.okpay.plugin.model.PageOutcome;
import com.okpay.plugin.model.RequestSnapshot;
import com.okpay.plugin.okpay.util.OkpaySign;
import com.okpay.plugin.sdk.HttpHelper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("OkpayHandler 支付")
class OkpayHandlerTest {

    private static final String KEY = "okkey";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 支付下单
    // =========================================================================

    @Test
    @DisplayName("下单成功 → Redirect，签名与参数正确")
    void createSuccess() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[2];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                var data = new LinkedHashMap<String, Object>();
                data.put("tradeNo", "O1");
                data.put("outTradeNo", TRADE_NO);
                data.put("amount", 100);
                data.put("payUrl", "https://pay.ok/1");
                return response(200, signedResponse(data, null, true));
            });

            var outcome = new OkpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.ok/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/api/pay/unifiedorder");
        @SuppressWarnings("unchecked")
        var sent = (Map<String, Object>) HttpHelper.MAPPER.readValue(captured[1], Map.class);
        assertThat(sent).containsEntry("merchantId", "M1")
                .containsEntry("productId", "1")
                .containsEntry("outTradeNo", TRADE_NO)
                .containsEntry("amount", 100);
        assertThat(OkpaySign.verify(OkpaySign.textMap(sent), KEY)).isTrue();
    }

    @Test
    @DisplayName("业务拒绝 → 失败页透出 message")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":9999,\"message\":\"商户停用\"}"));

            var outcome = new OkpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("商户停用");
        }
    }

    @Test
    @DisplayName("响应不可解析 → 创建失败")
    void createUnparseableFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "<html>blocked</html>"));

            var outcome = new OkpayHandler().alipay(ctx);
            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
        }
    }

    @Test
    @DisplayName("传输失败 → 创建失败")
    void createTransportFailureFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));

            var outcome = new OkpayHandler().alipay(ctx);
            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
        }
    }

    @Test
    @DisplayName("成功但无 payUrl → 创建失败")
    void createSuccessWithoutUrlIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(new LinkedHashMap<>(), null, true)));

            var outcome = new OkpayHandler().alipay(ctx);
            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 支付查单
    // =========================================================================

    @Test
    @DisplayName("status=1 + 单号/金额匹配 → S_OK，apiNo=tradeNo")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(signedResponse(paidData(), null, true));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("O1");
        assertThat(result.getBuyer()).isEqualTo("B1");
    }

    @Test
    @DisplayName("未支付 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        var data = paidData();
        data.put("status", 0);
        assertThat(queryWith(signedResponse(data, null, true)).getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        var data = paidData();
        data.put("amount", 99);
        assertThat(queryWith(signedResponse(data, null, true)).getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单 data.sign 无效 → S_WAIT")
    void queryBadSignIsWait() throws Exception {
        assertThat(queryWith(signedResponse(paidData(), "bad", true)).getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new OkpayHandler().query(ctx, req(BizType.T_PAY)).getState())
                    .isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 支付通知
    // =========================================================================

    @Test
    @DisplayName("支付通知成功 + 二次查单 → 完成订单并应答 success")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, payNotifyJson(1, 100, "O1", null));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(paidData(), null, true)));
            var resp = new OkpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizType()).isEqualTo(BizType.T_PAY);
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("O1");
        assertThat(captor.getValue().getBuyer()).isEqualTo("B1");
    }

    @Test
    @DisplayName("支付通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, payNotifyJson(1, 100, "O1", "bad"));

        var resp = new OkpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, payNotifyJson(1, 99, "O1", null));

        var resp = new OkpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, payNotifyJsonNoAmount());

        var resp = new OkpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, payNotifyJson(1, 100, "O1", null));
        var data = paidData();
        data.put("status", 0);

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(data, null, true)));
            var resp = new OkpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知完成抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, payNotifyJson(1, 100, "O1", null));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(paidData(), null, true)));
            var resp = new OkpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("complete_error");
        }
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private com.okpay.plugin.model.BizResult queryWith(String body) throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, body));
            return new OkpayHandler().query(ctx, req(BizType.T_PAY));
        }
    }

    private static BizRequest req(BizType type) {
        return BizRequest.builder().bizType(type).build();
    }

    private static Map<String, Object> paidData() {
        var data = new LinkedHashMap<String, Object>();
        data.put("status", 1);
        data.put("outTradeNo", TRADE_NO);
        data.put("tradeNo", "O1");
        data.put("amount", 100);
        data.put("buyer", "B1");
        return data;
    }

    private static String signedResponse(Map<String, Object> data, String signOverride,
                                         boolean includeSign) {
        try {
            if (includeSign) {
                data.put("sign", signOverride != null ? signOverride
                        : OkpaySign.sign(OkpaySign.textMap(data), KEY));
            }
            var root = new LinkedHashMap<String, Object>();
            root.put("code", 0);
            root.put("message", "成功");
            root.put("data", data);
            return HttpHelper.MAPPER.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("响应序列化失败", e);
        }
    }

    private static String payNotifyJsonNoAmount() {
        try {
            var params = new LinkedHashMap<String, Object>();
            params.put("merchantId", "M1");
            params.put("tradeNo", "O1");
            params.put("outTradeNo", TRADE_NO);
            params.put("apiTradeNo", "");
            params.put("status", 1);
            params.put("buyer", "B1");
            params.put("sign", OkpaySign.sign(OkpaySign.textMap(params), KEY));
            return HttpHelper.MAPPER.writeValueAsString(params);
        } catch (Exception e) {
            throw new IllegalStateException("通知序列化失败", e);
        }
    }

    private static String payNotifyJson(int status, long amount, String tradeNo, String signOverride) {
        try {
            var params = new LinkedHashMap<String, Object>();
            params.put("merchantId", "M1");
            params.put("tradeNo", tradeNo);
            params.put("outTradeNo", TRADE_NO);
            params.put("apiTradeNo", "");
            params.put("amount", amount);
            params.put("status", status);
            params.put("buyer", "B1");
            params.put("sign", signOverride != null ? signOverride
                    : OkpaySign.sign(OkpaySign.textMap(params), KEY));
            return HttpHelper.MAPPER.writeValueAsString(params);
        } catch (Exception e) {
            throw new IllegalStateException("通知序列化失败", e);
        }
    }

    private static HttpHelper.HttpResponse response(int status, String body) {
        return new HttpHelper.HttpResponse(status, Map.of(), body.getBytes(StandardCharsets.UTF_8),
                "req", 10, 1);
    }

    private static InvokeContext notifyCtx(HostCallback cb, String body) {
        var ctx = ctx(cb);
        ctx.setRequest(RequestSnapshot.builder().method("POST")
                .body(body.getBytes(StandardCharsets.UTF_8)).build());
        return ctx;
    }

    private static InvokeContext ctx(HostCallback cb) {
        var order = OrderSnapshot.builder()
                .tradeNo(TRADE_NO).type("alipay").real(REAL).ip("1.2.3.4").build();
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw()).build())
                .order(order)
                .callback(cb)
                .config(ConfigSnapshot.builder()
                        .siteDomain("https://pay.example.com")
                        .notifyDomain("https://notify.example.com")
                        .goodsName("测试商品").build())
                .build();
    }

    private static byte[] cfgRaw() {
        try {
            var cfg = new LinkedHashMap<String, Object>();
            cfg.put("apiUrl", "https://gw.test/");
            cfg.put("merchantId", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("productId", "1");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
