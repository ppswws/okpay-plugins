package com.okpay.plugin.ezfpay1.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.ezfpay1.util.Ezfpay1Sign;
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
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Ezfpay1Handler 下单/查单/通知")
class Ezfpay1HandlerTest {

    private static final String KEY = "ez1key";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 下单
    // =========================================================================

    @Test
    @DisplayName("下单成功 → Redirect，签名与金额正确")
    void createSuccess() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[2];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                return response(200, "{\"status\":0,\"result\":{\"payUrl\":\"https://pay.ez1/1\"}}");
            });

            var outcome = new Ezfpay1Handler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.ez1/1");
        }
        assertThat(captured[0]).endsWith("/api/services/app/Api_PayOrder/CreateOrderPay");
        var params = PaymentUtils.parseForm(captured[1]);
        assertThat(params).containsEntry("mid", "M1")
                .containsEntry("merOrderTid", TRADE_NO)
                .containsEntry("money", "1.00")
                .containsEntry("channelCode", "C1")
                .containsEntry("returnUrl", "https://pay.example.com/pay/result/T1");
        assertThat(Ezfpay1Sign.verify(params, KEY)).isTrue();
    }

    @Test
    @DisplayName("status=1 → 失败页透出 errMsg")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"status\":1,\"errMsg\":\"通道关闭\"}"));

            var outcome = new Ezfpay1Handler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("通道关闭");
        }
    }

    @Test
    @DisplayName("响应不可解析 → 结果未知")
    void createUnparseableThrowsResultUnknown() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "<html>blocked</html>"));

            assertThatThrownBy(() -> new Ezfpay1Handler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessageContaining("HTTP Status Code:200");
        }
    }

    @Test
    @DisplayName("传输失败 → 结果未知")
    void createTransportFailureThrowsResultUnknown() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));

            assertThatThrownBy(() -> new Ezfpay1Handler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("接口通道服务异常，未返回预期响应！");
        }
    }

    @Test
    @DisplayName("成功但无支付地址 → 结果未知")
    void createSuccessWithoutUrlIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"status\":0,\"result\":{}}"));

            assertThatThrownBy(() -> new Ezfpay1Handler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("payOrderStatus=1 + 单号/金额匹配 → S_OK，apiNo=tid")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(queryJson(1, "1.00", "E1"));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("E1");
    }

    @Test
    @DisplayName("payOrderStatus=0 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        assertThat(queryWith(queryJson(0, "1.00", "E1")).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        assertThat(queryWith(queryJson(1, "0.99", "E1")).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查询顶层 status 非 0 → S_WAIT")
    void queryBizErrorIsWait() throws Exception {
        assertThat(queryWith("{\"status\":1,\"errMsg\":\"订单不存在\"}").getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new Ezfpay1Handler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单并应答 success")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "E1")));
            var resp = new Ezfpay1Handler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("E1");
    }

    @Test
    @DisplayName("JSON 数字金额 1.0 按 PHP 的 1 参与验签")
    void notifyNumericAmountVerifiesLikePhp() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("1.0", "1", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "E1")));
            assertThat(new Ezfpay1Handler().notify(ctx)).isInstanceOf(NotifyResponse.Ok.class);
        }
        verify(cb).completeBiz(any());
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1)
                .replace("\"sign\":\"", "\"sign\":\"bad"));

        var resp = new Ezfpay1Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知状态非 1 → status_invalid")
    void notifyNonSuccessStatusFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 0));

        var resp = new Ezfpay1Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("null", "", 1));

        var resp = new Ezfpay1Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"0.99\"", "0.99", 1));

        var resp = new Ezfpay1Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, notifyJson("\"1.00\"", "1.00", 1));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryJson(0, "1.00", "E1")));
            var resp = new Ezfpay1Handler().notify(ctx);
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
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "E1")));
            var resp = new Ezfpay1Handler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("complete_error");
        }
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private BizResult queryWith(String body) throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, body));
            return new Ezfpay1Handler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static String queryJson(int payOrderStatus, String money, String tid) {
        return "{\"status\":0,\"result\":{\"payOrderStatus\":" + payOrderStatus
                + ",\"merOrderTid\":\"" + TRADE_NO + "\",\"money\":\"" + money
                + "\",\"tid\":\"" + tid + "\"}}";
    }

    private static String notifyJson(String moneyJson, String signMoney, int status) {
        var signParams = new LinkedHashMap<String, String>();
        signParams.put("status", String.valueOf(status));
        signParams.put("merOrderTid", TRADE_NO);
        signParams.put("money", signMoney);
        signParams.put("tid", "N1");
        var sign = Ezfpay1Sign.sign(signParams, KEY);
        return "{\"status\":" + status + ",\"merOrderTid\":\"" + TRADE_NO + "\","
                + "\"money\":" + moneyJson + ",\"tid\":\"N1\",\"sign\":\"" + sign + "\"}";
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
            cfg.put("mid", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("channelCode", "C1");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
