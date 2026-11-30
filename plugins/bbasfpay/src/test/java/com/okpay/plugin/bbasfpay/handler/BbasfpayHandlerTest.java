package com.okpay.plugin.bbasfpay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.bbasfpay.util.BbasfpaySign;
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

@DisplayName("BbasfpayHandler 下单/查单/通知")
class BbasfpayHandlerTest {

    private static final String KEY = "bbkey";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 下单
    // =========================================================================

    @Test
    @DisplayName("下单成功优先 h5_url → Redirect，签名与金额正确")
    void createSuccess() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[2];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                return response(200, "{\"status\":\"1\",\"h5_url\":\"https://pay.bb/1\"}");
            });

            var outcome = new BbasfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.bb/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/Pay_Index.html");
        var params = PaymentUtils.parseForm(captured[1]);
        assertThat(params).containsEntry("pay_memberid", "M1")
                .containsEntry("pay_bankcode", "1001")
                .containsEntry("pay_orderid", TRADE_NO)
                .containsEntry("pay_amount", "1.00");
        assertThat(BbasfpaySign.sign(params, KEY)).isEqualTo(params.get("pay_md5sign"));
    }

    @Test
    @DisplayName("status 非 1 → 失败页透出 msg")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"status\":\"0\",\"msg\":\"通道关闭\"}"));

            var outcome = new BbasfpayHandler().alipay(ctx);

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

            assertThatThrownBy(() -> new BbasfpayHandler().alipay(ctx))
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

            assertThatThrownBy(() -> new BbasfpayHandler().alipay(ctx))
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
                    .thenAnswer(inv -> response(200, "{\"status\":\"1\"}"));

            assertThatThrownBy(() -> new BbasfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("returncode=00 + trade_state=SUCCESS + 单号/金额匹配 → S_OK")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(signedQuery("SUCCESS", "1.00", TRADE_NO, "B1"));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("B1");
    }

    @Test
    @DisplayName("未支付 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        var result = queryWith(signedQuery("NOTPAY", "1.00", TRADE_NO, "B1"));
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        var result = queryWith(signedQuery("SUCCESS", "0.99", TRADE_NO, "B1"));
        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单成功（响应体带无效 sign）→ S_OK")
    void queryBadResponseSignIgnored() throws Exception {
        var body = signedQuery("SUCCESS", "1.00", TRADE_NO, "B1").replace("\"sign\":\"", "\"sign\":\"bad");
        var result = queryWith(body);
        assertThat(result.getState()).isEqualTo(BizState.S_OK);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new BbasfpayHandler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单并应答 OK")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("00", "1.00", TRADE_NO);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedQuery("SUCCESS", "1.00", TRADE_NO, "B1")));
            var resp = new BbasfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("OK");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("B1");
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("00", "1.00", TRADE_NO);
        params.put("sign", "bad");
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new BbasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("returncode 非 00 → FAIL")
    void notifyNonSuccessFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("01", "1.00", TRADE_NO)));

        var resp = new BbasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("FAIL");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("00", "1.00", TRADE_NO);
        params.remove("amount");
        params.put("sign", BbasfpaySign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new BbasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("00", "0.99", TRADE_NO)));

        var resp = new BbasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("00", "1.00", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedQuery("NOTPAY", "1.00", TRADE_NO, "B1")));
            var resp = new BbasfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("00", "1.00", TRADE_NO)));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedQuery("SUCCESS", "1.00", TRADE_NO, "B1")));
            var resp = new BbasfpayHandler().notify(ctx);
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
            return new BbasfpayHandler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static String signedQuery(String tradeState, String amount, String orderId, String apiNo) {
        try {
            var body = new LinkedHashMap<String, Object>();
            body.put("returncode", "00");
            body.put("trade_state", tradeState);
            body.put("orderid", orderId);
            body.put("amount", amount);
            body.put("transaction_id", apiNo);
            var signMap = new LinkedHashMap<String, String>();
            body.forEach((k, v) -> signMap.put(k, String.valueOf(v)));
            body.put("sign", BbasfpaySign.sign(signMap, KEY));
            return HttpHelper.MAPPER.writeValueAsString(body);
        } catch (Exception e) {
            throw new IllegalStateException("查询报文序列化失败", e);
        }
    }

    private static Map<String, String> notifyParams(String returncode, String amount, String orderId) {
        var params = new LinkedHashMap<String, String>();
        params.put("memberid", "M1");
        params.put("orderid", orderId);
        params.put("amount", amount);
        params.put("transaction_id", "N1");
        params.put("datetime", "2026-11-30 20:00:00");
        params.put("returncode", returncode);
        params.put("channelUser", "B1");
        params.put("sign", BbasfpaySign.sign(params, KEY));
        return params;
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
            cfg.put("memberId", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("bankCode", "1001");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
