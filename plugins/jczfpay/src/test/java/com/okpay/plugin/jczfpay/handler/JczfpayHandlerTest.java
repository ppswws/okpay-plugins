package com.okpay.plugin.jczfpay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.jczfpay.util.JczfpaySign;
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

@DisplayName("JczfpayHandler 下单/查单/通知")
class JczfpayHandlerTest {

    private static final String KEY = "jckey";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 下单
    // =========================================================================

    @Test
    @DisplayName("版本2：GET payzf_not_gin，成功跳转，签名有效")
    void createV2Success() throws Exception {
        var ctx = ctx("v2", "https://gw.test/", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[1];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                return response(200, "{\"code\":1,\"msg\":\"请求成功\",\"data\":{\"payurl\":\"https://pay.jc/1\"}}");
            });

            var outcome = new JczfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.jc/1");
        }
        assertThat(captured[0]).startsWith("https://gw.test/api/pay/payzf_not_gin?");
        var params = PaymentUtils.parseForm(captured[0].substring(captured[0].indexOf('?') + 1));
        assertThat(params).containsEntry("mno", "M1")
                .containsEntry("orderno", TRADE_NO)
                .containsEntry("amount", "1.00")
                .containsEntry("code", "2000");
        assertThat(JczfpaySign.verify(params, KEY)).isTrue();
    }

    @Test
    @DisplayName("版本1：GET pay_not_sign")
    void createV1UsesOldPath() throws Exception {
        var ctx = ctx("v1", "https://gw.test", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[1];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                return response(200, "{\"code\":1,\"data\":{\"payurl\":\"https://pay.jc/1\"}}");
            });
            new JczfpayHandler().alipay(ctx);
        }
        assertThat(captured[0]).startsWith("https://gw.test/api/pay/pay_not_sign?");
    }

    @Test
    @DisplayName("custom：接口地址已含完整路径时原样使用")
    void createCustomPath() throws Exception {
        var ctx = ctx("custom", "https://gw.test/pay/custom", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[1];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                return response(200, "{\"code\":1,\"data\":{\"payurl\":\"https://pay.jc/1\"}}");
            });
            new JczfpayHandler().alipay(ctx);
        }
        assertThat(captured[0]).startsWith("https://gw.test/pay/custom?");
    }

    @Test
    @DisplayName("业务拒绝 → 失败页透出 msg")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx("v2", "https://gw.test", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, "{\"code\":\"error\",\"msg\":\"通道维护\"}"));

            var outcome = new JczfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("通道维护");
        }
    }

    @Test
    @DisplayName("响应不可解析 → 结果未知")
    void createUnparseableThrowsResultUnknown() throws Exception {
        var ctx = ctx("v2", "https://gw.test", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, "<html>blocked</html>"));

            assertThatThrownBy(() -> new JczfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessageContaining("HTTP Status Code:200");
        }
    }

    @Test
    @DisplayName("传输失败 → 结果未知")
    void createTransportFailureThrowsResultUnknown() throws Exception {
        var ctx = ctx("v2", "https://gw.test", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenThrow(new IOException("timeout"));

            assertThatThrownBy(() -> new JczfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("接口通道服务异常，未返回预期响应！");
        }
    }

    @Test
    @DisplayName("成功但无 payurl → 结果未知")
    void createSuccessWithoutUrlIsWait() throws Exception {
        var ctx = ctx("v2", "https://gw.test", mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, "{\"code\":1,\"data\":{}}"));

            assertThatThrownBy(() -> new JczfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("status=1 + 单号/金额匹配 → S_OK，apiNo=c_order_sn")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(queryJson(1, "1.00", "C1"));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("C1");
    }

    @Test
    @DisplayName("status=0 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        var result = queryWith(queryJson(0, "1.00", "C1"));
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        var result = queryWith(queryJson(1, "0.99", "C1"));
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单业务码非 1 → S_WAIT")
    void queryBizErrorIsWait() throws Exception {
        var result = queryWith("{\"code\":\"error\",\"msg\":\"订单不存在\"}");
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx("v2", "https://gw.test", mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new JczfpayHandler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单，apiNo 优先取 c_order_sn")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "C1")));
            var resp = new JczfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("C1");
    }

    @Test
    @DisplayName("查单缺 c_order_sn → 回退通知 c_orderno")
    void notifyFallsBackToCorderno() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "")));
            new JczfpayHandler().notify(ctx);
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getApiNo()).isEqualTo("N1");
    }

    @Test
    @DisplayName("JSON 数字金额 1.0 按 PHP 的 1 参与验签")
    void notifyNumericAmountVerifiesLikePhp() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("1.0", "1", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "C1")));
            var resp = new JczfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
        }
        verify(cb).completeBiz(any());
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1).replace("\"sign\":\"", "\"sign\":\"bad"));

        var resp = new JczfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知状态非 1 → status_invalid")
    void notifyNonSuccessStatusFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 0));

        var resp = new JczfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJsonNoAmount());

        var resp = new JczfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知订单号不符 → order_mismatch")
    void notifyOrderMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJsonForOrder("OTHER"));

        var resp = new JczfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("order_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"0.99\"", "0.99", 1));

        var resp = new JczfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(0, "1.00", "C1")));
            var resp = new JczfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "C1")));
            var resp = new JczfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("complete_error");
        }
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private BizResult queryWith(String body) throws Exception {
        var ctx = ctx("v2", "https://gw.test", mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, body));
            return new JczfpayHandler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static String queryJson(int status, String money, String cOrderSn) {
        return "{\"code\":1,\"msg\":\"请求成功\",\"time\":\"1\",\"data\":{"
                + "\"status\":" + status + ",\"orderno\":\"" + TRADE_NO + "\","
                + "\"c_order_sn\":\"" + cOrderSn + "\",\"money\":\"" + money + "\","
                + "\"mno\":\"M1\"}}";
    }

    private static String notifyJson(String amountJson, String signAmount, int status) {
        var signParams = new LinkedHashMap<String, String>();
        signParams.put("status", String.valueOf(status));
        signParams.put("orderno", TRADE_NO);
        signParams.put("amount", signAmount);
        signParams.put("c_orderno", "N1");
        var sign = JczfpaySign.sign(signParams, KEY);
        return "{\"status\":" + status + ",\"orderno\":\"" + TRADE_NO + "\","
                + "\"amount\":" + amountJson + ",\"c_orderno\":\"N1\",\"sign\":\"" + sign + "\"}";
    }

    private static String notifyJsonNoAmount() {
        var signParams = new LinkedHashMap<String, String>();
        signParams.put("status", "1");
        signParams.put("orderno", TRADE_NO);
        signParams.put("c_orderno", "N1");
        var sign = JczfpaySign.sign(signParams, KEY);
        return "{\"status\":1,\"orderno\":\"" + TRADE_NO
                + "\",\"c_orderno\":\"N1\",\"sign\":\"" + sign + "\"}";
    }

    private static String notifyJsonForOrder(String orderNo) {
        var signParams = new LinkedHashMap<String, String>();
        signParams.put("status", "1");
        signParams.put("orderno", orderNo);
        signParams.put("amount", "1.00");
        signParams.put("c_orderno", "N1");
        var sign = JczfpaySign.sign(signParams, KEY);
        return "{\"status\":1,\"orderno\":\"" + orderNo
                + "\",\"amount\":\"1.00\",\"c_orderno\":\"N1\",\"sign\":\"" + sign + "\"}";
    }

    private static HttpHelper.HttpResponse response(int status, String body) {
        return new HttpHelper.HttpResponse(status, Map.of(), body.getBytes(StandardCharsets.UTF_8),
                "req", 10, 1);
    }

    private static InvokeContext notifyCtx(HostCallback cb, String body) {
        var ctx = ctx("v2", "https://gw.test", cb);
        ctx.setRequest(RequestSnapshot.builder().method("POST")
                .body(body.getBytes(StandardCharsets.UTF_8)).build());
        return ctx;
    }

    private static InvokeContext ctx(String version, String apiUrl, HostCallback cb) {
        var order = OrderSnapshot.builder()
                .tradeNo(TRADE_NO).type("alipay").real(REAL).ip("1.2.3.4").build();
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw(version, apiUrl)).build())
                .order(order)
                .callback(cb)
                .config(ConfigSnapshot.builder()
                        .siteDomain("https://pay.example.com")
                        .notifyDomain("https://notify.example.com")
                        .goodsName("测试商品").build())
                .build();
    }

    private static byte[] cfgRaw(String version, String apiUrl) {
        try {
            var cfg = new LinkedHashMap<String, Object>();
            cfg.put("apiUrl", apiUrl);
            cfg.put("mno", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("code", "2000");
            cfg.put("version", version);
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
