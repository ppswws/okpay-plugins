package com.okpay.plugin.yzsfpay.handler;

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
import com.okpay.plugin.yzsfpay.util.YzsfpaySign;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.math.BigDecimal;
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

@DisplayName("YzsfpayHandler 下单/查单/通知")
class YzsfpayHandlerTest {

    private static final String KEY = "yzkey";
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
                data.put("payOrderId", "Y1");
                data.put("mchOrderNo", TRADE_NO);
                data.put("payData", "https://pay.yz/1");
                data.put("orderState", 1);
                return response(200, signedResponse(data, null));
            });

            var outcome = new YzsfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.yz/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/api/pay/unifiedOrder");
        @SuppressWarnings("unchecked")
        var sent = (Map<String, Object>) HttpHelper.MAPPER.readValue(captured[1], Map.class);
        assertThat(sent).containsEntry("mchNo", "M1")
                .containsEntry("mchOrderNo", TRADE_NO)
                .containsEntry("productId", "1000")
                .containsEntry("amount", 100);
        assertThat(YzsfpaySign.verify(YzsfpaySign.textMap(sent), KEY)).isTrue();
    }

    @Test
    @DisplayName("业务拒绝 → 失败页透出 msg")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":1,\"msg\":\"通道关闭\"}"));

            var outcome = new YzsfpayHandler().alipay(ctx);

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

            assertThatThrownBy(() -> new YzsfpayHandler().alipay(ctx))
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

            assertThatThrownBy(() -> new YzsfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("接口通道服务异常，未返回预期响应！");
        }
    }

    @Test
    @DisplayName("成功但无 payData → 结果未知")
    void createSuccessWithoutUrlIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(new LinkedHashMap<>(), null)));

            assertThatThrownBy(() -> new YzsfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("state=2 + 单号/金额匹配 → S_OK，apiNo=payOrderId")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(signedResponse(paidData(), null));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("Y1");
    }

    @Test
    @DisplayName("state=5 测试冲正 → S_WAIT，不推进实收")
    void queryStateFiveIsWait() throws Exception {
        var data = paidData();
        data.put("state", 5);
        assertThat(queryWith(signedResponse(data, null)).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        var data = paidData();
        data.put("amount", 99);
        assertThat(queryWith(signedResponse(data, null)).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单成功（响应体带无效 sign）→ S_OK")
    void queryBadSignIgnored() throws Exception {
        assertThat(queryWith(signedResponse(paidData(), "bad")).getState())
                .isEqualTo(BizState.S_OK);
    }

    @Test
    @DisplayName("查单业务码非 0 → S_WAIT")
    void queryBizErrorIsWait() throws Exception {
        assertThat(queryWith("{\"code\":1,\"msg\":\"订单不存在\"}").getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new YzsfpayHandler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单并应答 success")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams(2, "100", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(paidData(), null)));
            var resp = new YzsfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("Y1");
    }

    @Test
    @DisplayName("通知 state=5 测试冲正 → status_invalid，不推进")
    void notifyStateFiveFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams(5, "100", TRADE_NO)));

        var resp = new YzsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams(2, "100", TRADE_NO);
        params.put("sign", "bad");
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new YzsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams(2, "100", TRADE_NO);
        params.remove("amount");
        params.put("sign", YzsfpaySign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new YzsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams(2, "99", TRADE_NO)));

        var resp = new YzsfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams(2, "100", TRADE_NO)));
        var data = paidData();
        data.put("state", 1);

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(data, null)));
            var resp = new YzsfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams(2, "100", TRADE_NO)));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, signedResponse(paidData(), null)));
            var resp = new YzsfpayHandler().notify(ctx);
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
            return new YzsfpayHandler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static Map<String, Object> paidData() {
        var data = new LinkedHashMap<String, Object>();
        data.put("state", 2);
        data.put("mchOrderNo", TRADE_NO);
        data.put("amount", 100);
        data.put("payOrderId", "Y1");
        return data;
    }

    private static String signedResponse(Map<String, Object> data, String signOverride) {
        try {
            data.put("sign", signOverride != null ? signOverride
                    : YzsfpaySign.sign(YzsfpaySign.textMap(data), KEY));
            var root = new LinkedHashMap<String, Object>();
            root.put("code", 0);
            root.put("msg", "SUCCESS");
            root.put("data", data);
            return HttpHelper.MAPPER.writeValueAsString(root);
        } catch (Exception e) {
            throw new IllegalStateException("响应序列化失败", e);
        }
    }

    private static Map<String, String> notifyParams(int state, String amount, String orderNo) {
        var params = new LinkedHashMap<String, String>();
        params.put("ifCode", "yzsfpay");
        params.put("createdAt", "1796040000000");
        params.put("amount", amount);
        params.put("payOrderId", "Y1");
        params.put("mchOrderNo", orderNo);
        params.put("clientIp", "1.2.3.4");
        params.put("successTime", "1796040050000");
        params.put("state", String.valueOf(state));
        params.put("reqTime", "1796040100000");
        params.put("mchNo", "M1");
        params.put("sign", YzsfpaySign.sign(params, KEY));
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
            cfg.put("mchNo", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("productId", "1000");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
