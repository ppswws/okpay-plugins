package com.okpay.plugin.yyzfpay.handler;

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
import com.okpay.plugin.yyzfpay.util.YyzfpaySign;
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

@DisplayName("YyzfpayHandler 下单/查单/通知")
class YyzfpayHandlerTest {

    private static final String KEY = "yykey";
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
                var data = new LinkedHashMap<String, Object>();
                data.put("trade_no", "U1");
                data.put("out_no", TRADE_NO);
                data.put("pay_url", "https://pay.yy/1");
                return response(200, signedResponse(data, null, true));
            });

            var outcome = new YyzfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.yy/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/api/trade/create");
        @SuppressWarnings("unchecked")
        var sent = (Map<String, Object>) HttpHelper.MAPPER.readValue(captured[1], Map.class);
        assertThat(sent).containsEntry("mch_id", "M1")
                .containsEntry("channel_code", "C1")
                .containsEntry("out_no", TRADE_NO)
                .containsEntry("amount", 100);
        assertThat(YyzfpaySign.verify(YyzfpaySign.textMap(sent), KEY)).isTrue();
    }

    @Test
    @DisplayName("业务拒绝 → 失败页透出 message")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":400,\"message\":\"通道关闭\"}"));

            var outcome = new YyzfpayHandler().alipay(ctx);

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

            assertThatThrownBy(() -> new YyzfpayHandler().alipay(ctx))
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

            assertThatThrownBy(() -> new YyzfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("接口通道服务异常，未返回预期响应！");
        }
    }

    @Test
    @DisplayName("成功但无 pay_url → 结果未知")
    void createSuccessWithoutUrlIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(new LinkedHashMap<>(), null, true)));

            assertThatThrownBy(() -> new YyzfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("status=Paid + 单号/金额/签名 → S_OK，apiNo=trade_no")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(signedResponse(paidData(), null, true));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("U1");
    }

    @Test
    @DisplayName("未支付 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        var data = paidData();
        data.put("status", "Unpaid");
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
    @DisplayName("查单成功（响应体无 sign）→ S_OK")
    void queryMissingSignIgnored() throws Exception {
        assertThat(queryWith(signedResponse(paidData(), null, false)).getState())
                .isEqualTo(BizState.S_OK);
    }

    @Test
    @DisplayName("查单成功（响应体带无效 sign）→ S_OK")
    void queryBadSignIgnored() throws Exception {
        assertThat(queryWith(signedResponse(paidData(), "bad", true)).getState())
                .isEqualTo(BizState.S_OK);
    }

    @Test
    @DisplayName("查单业务码非 200 → S_WAIT")
    void queryBizErrorIsWait() throws Exception {
        assertThat(queryWith("{\"code\":500,\"message\":\"订单不存在\"}").getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new YyzfpayHandler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单并应答 SUCCESS")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("Paid", "100", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(paidData(), null, true)));
            var resp = new YyzfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("SUCCESS");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("U1");
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("Paid", "100", TRADE_NO);
        params.put("sign", "bad");
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new YyzfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知状态非 Paid → status_invalid")
    void notifyUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("Unpaid", "100", TRADE_NO)));

        var resp = new YyzfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("Paid", "100", TRADE_NO);
        params.remove("amount");
        params.put("sign", YyzfpaySign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new YyzfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("Paid", "99", TRADE_NO)));

        var resp = new YyzfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("Paid", "100", TRADE_NO)));
        var data = paidData();
        data.put("status", "Unpaid");

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(data, null, true)));
            var resp = new YyzfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("Paid", "100", TRADE_NO)));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(paidData(), null, true)));
            var resp = new YyzfpayHandler().notify(ctx);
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
            return new YyzfpayHandler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static Map<String, Object> paidData() {
        var data = new LinkedHashMap<String, Object>();
        data.put("mch_id", "M1");
        data.put("trade_no", "U1");
        data.put("out_no", TRADE_NO);
        data.put("amount", 100);
        data.put("status", "Paid");
        data.put("pay_time", "2026-11-30 20:00:00");
        return data;
    }

    private static String signedResponse(Map<String, Object> data, String signOverride,
                                         boolean includeSign) {
        try {
            if (includeSign) {
                data.put("sign", signOverride != null ? signOverride
                        : YyzfpaySign.sign(YyzfpaySign.textMap(data), KEY));
            }
            var root = new LinkedHashMap<String, Object>();
            root.put("code", 200);
            root.put("msg", "查询成功");
            root.put("data", data);
            return HttpHelper.MAPPER.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("响应序列化失败", e);
        }
    }

    private static Map<String, String> notifyParams(String status, String amount, String orderNo) {
        var params = new LinkedHashMap<String, String>();
        params.put("mch_id", "M1");
        params.put("trade_no", "U1");
        params.put("out_no", orderNo);
        params.put("amount", amount);
        params.put("status", status);
        params.put("pay_time", "2026-11-30 20:00:00");
        params.put("sign", YyzfpaySign.sign(params, KEY));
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
            cfg.put("mchId", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("channelCode", "C1");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
