package com.okpay.plugin.hasfpay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.hasfpay.util.HasfpaySign;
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

@DisplayName("HasfpayHandler 下单/查单/通知")
class HasfpayHandlerTest {

    private static final String KEY = "haskey";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 下单
    // =========================================================================

    @Test
    @DisplayName("下单成功 → Redirect，字段与签名正确")
    void createSuccess() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[2];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                return response(200,
                        "{\"code\":\"200\",\"msg\":\"\",\"data\":{\"payUrl\":\"https://pay.ha/1\"}}");
            });

            var outcome = new HasfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.ha/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/api/order/create");
        @SuppressWarnings("unchecked")
        var sent = (Map<String, Object>) HttpHelper.MAPPER.readValue(captured[1], Map.class);
        assertThat(sent)
                .containsEntry("outTradeId", TRADE_NO)
                .containsEntry("amount", "1.00")
                .containsEntry("productCode", "P1")
                .containsEntry("merchantId", "M1")
                .containsEntry("ip", "1.2.3.4")
                .containsEntry("notifyUrl", "https://notify.example.com/pay/notify/" + TRADE_NO)
                .doesNotContainKeys("attach", "param");
        assertThat(HasfpaySign.verify(HasfpaySign.textMap(sent), KEY)).isTrue();
    }

    @Test
    @DisplayName("空 ip 不上送")
    void createOmitsBlankIp() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        ctx.getOrder().setIp(null);
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[1];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(2);
                return response(200,
                        "{\"code\":\"200\",\"msg\":\"\",\"data\":{\"payUrl\":\"https://pay.ha/1\"}}");
            });

            new HasfpayHandler().alipay(ctx);
        }
        @SuppressWarnings("unchecked")
        var sent = (Map<String, Object>) HttpHelper.MAPPER.readValue(captured[0], Map.class);
        assertThat(sent).doesNotContainKey("ip");
        assertThat(HasfpaySign.verify(HasfpaySign.textMap(sent), KEY)).isTrue();
    }

    @Test
    @DisplayName("无 payUrl 有 qrcodeUrl → 按支付方式走对应 *_qrcode 中转页")
    void createQrcodeUrlReturnsQrcodePage() throws Exception {
        var pages = Map.of(
                "alipay", "alipay_qrcode",
                "wxpay", "wxpay_qrcode",
                "bank", "bank_qrcode");
        for (var entry : pages.entrySet()) {
            var ctx = ctx(mock(HostCallback.class));
            when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
            try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
                mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                        .thenAnswer(inv -> response(200,
                                "{\"code\":\"200\",\"msg\":\"\",\"data\":{\"qrcodeUrl\":\"https://qr.ha/1\"}}"));
                var outcome = switch (entry.getKey()) {
                    case "alipay" -> new HasfpayHandler().alipay(ctx);
                    case "wxpay" -> new HasfpayHandler().wxpay(ctx);
                    default -> new HasfpayHandler().bank(ctx);
                };

                assertThat(outcome).isInstanceOf(PageOutcome.Page.class);
                var page = (PageOutcome.Page) outcome;
                assertThat(page.page()).isEqualTo(entry.getValue());
                assertThat(page.url()).isEqualTo("https://qr.ha/1");
            }
        }
    }

    @Test
    @DisplayName("payUrl 与 qrcodeUrl 同时存在 → 优先 payUrl 跳转")
    void createPreferPayUrl() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200,
                            "{\"code\":\"200\",\"msg\":\"\",\"data\":{\"payUrl\":\"https://pay.ha/1\","
                                    + "\"qrcodeUrl\":\"https://qr.ha/1\"}}"));

            var outcome = new HasfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.ha/1");
        }
    }

    @Test
    @DisplayName("业务拒绝 → 失败页透出 msg")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":\"400\",\"msg\":\"通道关闭\"}"));

            var outcome = new HasfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("通道关闭");
        }
    }

    @Test
    @DisplayName("业务拒绝 → 兼容 message 字段")
    void createBizRejectionUsesMessageField() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":400,\"message\":\"签名错误\"}"));

            var outcome = new HasfpayHandler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("签名错误");
        }
    }

    @Test
    @DisplayName("响应缺业务码 → 结果未知")
    void createMissingCodeThrowsResultUnknown() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"msg\":\"oops\"}"));

            assertThatThrownBy(() -> new HasfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessageContaining("HTTP Status Code:200");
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

            assertThatThrownBy(() -> new HasfpayHandler().alipay(ctx))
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

            assertThatThrownBy(() -> new HasfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("接口通道服务异常，未返回预期响应！");
        }
    }

    @Test
    @DisplayName("成功但无 payUrl/qrcodeUrl → 结果未知")
    void createSuccessWithoutUrlIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":\"200\",\"msg\":\"\",\"data\":{}}"));

            assertThatThrownBy(() -> new HasfpayHandler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("orderStatus=1 + 单号/金额 → S_OK，apiNo=orderId")
    void queryPaidIsOk() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        var captured = new String[2];
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                return response(200, queryResponse(paidData()));
            });
            var result = new HasfpayHandler().query(ctx, req());

            assertThat(result.getState()).isEqualTo(BizState.S_OK);
            assertThat(result.getApiNo()).isEqualTo("U1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/api/order/search");
        @SuppressWarnings("unchecked")
        var sent = (Map<String, Object>) HttpHelper.MAPPER.readValue(captured[1], Map.class);
        assertThat(sent)
                .containsEntry("outTradeId", TRADE_NO)
                .containsEntry("merchantId", "M1");
        assertThat(HasfpaySign.verify(HasfpaySign.textMap(sent), KEY)).isTrue();
    }

    @Test
    @DisplayName("未支付 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        var data = paidData();
        data.put("orderStatus", 0);
        assertThat(queryWith(queryResponse(data)).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        var data = paidData();
        data.put("amount", "0.99");
        assertThat(queryWith(queryResponse(data)).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("单号不符 → S_WAIT")
    void queryOrderMismatchIsWait() throws Exception {
        var data = paidData();
        data.put("outTradeId", "T2");
        assertThat(queryWith(queryResponse(data)).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("支付成功但缺渠道单号 → S_WAIT")
    void queryMissingOrderIdIsWait() throws Exception {
        var data = paidData();
        data.remove("orderId");
        var result = queryWith(queryResponse(data));

        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
        assertThat(result.getCode()).isEqualTo("QUERY_ERROR");
        assertThat(result.getMsg()).isEqualTo("订单查询未返回渠道单号");
    }

    @Test
    @DisplayName("查单业务码非 200 → S_WAIT")
    void queryBizErrorIsWait() throws Exception {
        var result = queryWith("{\"code\":500,\"msg\":\"订单不存在\"}");

        assertThat(result.getState()).isEqualTo(BizState.S_WAIT);
        assertThat(result.getMsg()).isEqualTo("订单不存在");
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new HasfpayHandler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    @Test
    @DisplayName("查单响应不可解析 → S_WAIT")
    void queryUnparseableIsWait() throws Exception {
        assertThat(queryWith("<html>blocked</html>").getState()).isEqualTo(BizState.S_WAIT);
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单并应答 success")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("orderId", "U1");
        params.put("orderStatus", "1");
        params.put("outTradeId", TRADE_NO);
        params.put("amount", "1.00");
        params.put("param", "extra");
        params.put("sign", HasfpaySign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryResponse(paidData())));
            var resp = new HasfpayHandler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("U1");
    }

    @Test
    @DisplayName("通知请求为空 → invalid_notify_params")
    void notifyEmptyBodyFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, "");

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("invalid_notify_params");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("1", "1.00", TRADE_NO);
        params.put("sign", "bad");
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知状态非 1 → status_invalid")
    void notifyUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("0", "1.00", TRADE_NO)));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知超时状态 → status_invalid")
    void notifyTimeoutStatusFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("2", "1.00", TRADE_NO)));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("status_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知单号不符 → order_mismatch")
    void notifyOrderMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1", "1.00", "T2")));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("order_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("1", "1.00", TRADE_NO);
        params.remove("amount");
        params.put("sign", HasfpaySign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额非法 → amount_invalid")
    void notifyAmountMalformedFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1", "abc", TRADE_NO)));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1", "0.99", TRADE_NO)));

        var resp = new HasfpayHandler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1", "1.00", TRADE_NO)));
        var data = paidData();
        data.put("orderStatus", 0);

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryResponse(data)));
            var resp = new HasfpayHandler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1", "1.00", TRADE_NO)));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, queryResponse(paidData())));
            var resp = new HasfpayHandler().notify(ctx);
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
            return new HasfpayHandler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static Map<String, Object> paidData() {
        var data = new LinkedHashMap<String, Object>();
        data.put("orderId", "U1");
        data.put("outTradeId", TRADE_NO);
        data.put("amount", "1.00");
        data.put("orderStatus", 1);
        return data;
    }

    private static String queryResponse(Map<String, Object> data) {
        try {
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
        params.put("orderId", "U1");
        params.put("orderStatus", status);
        params.put("outTradeId", orderNo);
        params.put("amount", amount);
        params.put("sign", HasfpaySign.sign(params, KEY));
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
            cfg.put("merchantId", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("productCode", "P1");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
