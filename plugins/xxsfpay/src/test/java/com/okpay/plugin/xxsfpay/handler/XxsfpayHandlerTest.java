package com.okpay.plugin.xxsfpay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.model.BizRequest;
import com.okpay.plugin.model.BizResult;
import com.okpay.plugin.model.ChannelSnapshot;
import com.okpay.plugin.model.CompleteBizRequest;
import com.okpay.plugin.model.ConfigSnapshot;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.model.LockExtResult;
import com.okpay.plugin.model.NotifyResponse;
import com.okpay.plugin.model.OrderSnapshot;
import com.okpay.plugin.model.PageOutcome;
import com.okpay.plugin.model.RequestSnapshot;
import com.okpay.plugin.sdk.HttpHelper;
import com.okpay.plugin.sdk.PaymentUtils;
import com.okpay.plugin.sdk.ResultUnknownException;
import com.okpay.plugin.xxsfpay.util.XxsfpaySign;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("XxsfpayHandler 下单/查单/通知")
class XxsfpayHandlerTest {

    private static final String KEY = "xxkey";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 下单
    // =========================================================================

    @Test
    @DisplayName("下单成功 → Redirect；无应用ID时不传 appId，签名有效")
    void createSuccessWithoutAppId() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[2];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                return response(200, "{\"retCode\":\"0\",\"payUrl\":\"https://pay.xx/1\"}");
            });

            var outcome = new XxsfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.xx/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/api/pay/create_order");
        var params = PaymentUtils.parseForm(captured[1]);
        assertThat(params).doesNotContainKey("appId")
                .containsEntry("mchId", "M1")
                .containsEntry("productId", "P1")
                .containsEntry("mchOrderNo", TRADE_NO)
                .containsEntry("amount", "100");
        assertThat(XxsfpaySign.verify(params, KEY)).isTrue();
    }

    @Test
    @DisplayName("配置了应用ID → 下单追加 appId")
    void createIncludesOptionalAppId() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), "APP1");
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[1];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(2);
                return response(200, "{\"retCode\":\"0\",\"payUrl\":\"https://pay.xx/1\"}");
            });
            new XxsfpayHandler().alipay(ctx);
        }
        assertThat(PaymentUtils.parseForm(captured[0])).containsEntry("appId", "APP1");
    }

    @Test
    @DisplayName("渠道业务拒绝 → 失败页并透出渠道文案")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"retCode\":\"-1\",\"retMsg\":\"渠道维护\"}"));

            var outcome = new XxsfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("[-1]渠道维护");
        }
    }

    @Test
    @DisplayName("HTTP 200 但 HTML/空响应 → 结果未知")
    void createUnparseableThrowsResultUnknown() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "<html>blocked</html>"));

            assertThatThrownBy(() -> new XxsfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessageContaining("HTTP Status Code:200");
        }
    }

    @Test
    @DisplayName("传输层失败 → 结果未知")
    void createTransportFailureThrowsResultUnknown() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));

            assertThatThrownBy(() -> new XxsfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("接口通道服务异常，未返回预期响应！");
        }
    }

    @Test
    @DisplayName("业务成功但无支付地址 → 结果未知，不判创建失败")
    void createSuccessWithoutPayUrlIsWait() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"retCode\":\"0\"}"));

            assertThatThrownBy(() -> new XxsfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("status=2/3 + 单号/金额匹配 → S_OK，apiNo=payOrderId")
    void queryPaidIsOk() throws Exception {
        var result = queryWith("""
                {"retCode":"0","status":"2","mchOrderNo":"T1","amount":"100",
                 "payOrderId":"X1","channelUser":"B1"}
                """);

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("X1");
        assertThat(result.getBuyer()).isEqualTo("B1");
    }

    @Test
    @DisplayName("查单 status=0 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        var result = queryWith("""
                {"retCode":"0","status":"0","mchOrderNo":"T1","amount":"100","payOrderId":"X1"}
                """);
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        var result = queryWith("""
                {"retCode":"0","status":"2","mchOrderNo":"T1","amount":"99","payOrderId":"X1"}
                """);
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单业务码非 0 → S_WAIT（支付查单不使用 S_FAIL）")
    void queryBizErrorIsWait() throws Exception {
        var result = queryWith("{\"retCode\":\"-1\",\"retMsg\":\"订单不存在\"}");
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            var result = new XxsfpayHandler().query(ctx, req());
            assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知验签通过 + 二次查单已支付 → 完成订单并应答 success")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("2", "100", TRADE_NO);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, paidQuery()));
            var resp = new XxsfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("X1");
        assertThat(captor.getValue().getBuyer()).isEqualTo("B1");
    }

    @Test
    @DisplayName("通知验签失败 → sign_error，不推进")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("2", "100", TRADE_NO);
        params.put("sign", "bad");
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new XxsfpayHandler().notify(ctx);

        assertThat(resp).isInstanceOf(NotifyResponse.Fail.class);
        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知状态非 2/3 → 拒绝")
    void notifyNonSuccessStatusFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("0", "100", TRADE_NO)));

        var resp = new XxsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("2", "99", TRADE_NO)));

        var resp = new XxsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("2", "100", TRADE_NO);
        params.remove("income");
        params.put("sign", XxsfpaySign.signUpper(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new XxsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知 income 与 amount 不一致 → amount_invalid")
    void notifyAmountConflictFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("2", "100", TRADE_NO);
        params.put("amount", "99");
        params.put("sign", XxsfpaySign.signUpper(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new XxsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知订单号不符 → order_mismatch")
    void notifyOrderMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("2", "100", "OTHER")));

        var resp = new XxsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("order_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed，不推进")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("2", "100", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, """
                            {"retCode":"0","status":"0","mchOrderNo":"T1","amount":"100","payOrderId":"X1"}
                            """));
            var resp = new XxsfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单异常 → query_failed")
    void notifyQueryExceptionFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("2", "100", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            var resp = new XxsfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error 交还渠道重试")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("2", "100", TRADE_NO)));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, paidQuery()));
            var resp = new XxsfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("complete_error");
        }
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private BizResult queryWith(String body) throws Exception {
        var ctx = ctx("alipay", mock(HostCallback.class), null);
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, body));
            return new XxsfpayHandler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static String paidQuery() {
        return """
                {"retCode":"0","status":"2","mchOrderNo":"T1","amount":"100",
                 "payOrderId":"X1","channelUser":"B1"}
                """;
    }

    private static Map<String, String> notifyParams(String status, String amount, String orderNo) {
        var params = new LinkedHashMap<String, String>();
        params.put("mchId", "M1");
        params.put("mchOrderNo", orderNo);
        params.put("status", status);
        params.put("payOrderId", "N1");
        params.put("income", amount);
        params.put("channelUser", "B1");
        params.put("sign", XxsfpaySign.signUpper(params, KEY));
        return params;
    }

    private static HttpHelper.HttpResponse response(int status, String body) {
        return new HttpHelper.HttpResponse(status, Map.of(), body.getBytes(StandardCharsets.UTF_8),
                "req", 10, 1);
    }

    private static InvokeContext notifyCtx(HostCallback cb, String body) {
        var ctx = ctx("alipay", cb, null);
        ctx.setRequest(RequestSnapshot.builder().method("POST")
                .body(body.getBytes(StandardCharsets.UTF_8)).build());
        return ctx;
    }

    private static InvokeContext ctx(String type, HostCallback cb, String appId) {
        var order = OrderSnapshot.builder()
                .tradeNo(TRADE_NO).type(type).real(REAL).ip("1.2.3.4").build();
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw(appId)).build())
                .order(order)
                .callback(cb)
                .config(ConfigSnapshot.builder()
                        .siteDomain("https://pay.example.com")
                        .notifyDomain("https://notify.example.com")
                        .goodsName("测试商品").build())
                .build();
    }

    private static byte[] cfgRaw(String appId) {
        try {
            var cfg = new LinkedHashMap<String, Object>();
            cfg.put("apiUrl", "https://gw.test/");
            cfg.put("mchId", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("productId", "P1");
            if (appId != null) cfg.put("appId", appId);
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
