package com.okpay.plugin.ezfpay2.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.ezfpay2.util.Ezfpay2Sign;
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

@DisplayName("Ezfpay2Handler 下单/查单/通知")
class Ezfpay2HandlerTest {

    private static final String KEY = "ez2key";
    private static final String TRADE_NO = "T1";
    private static final long REAL = 100L;

    // =========================================================================
    // 下单
    // =========================================================================

    @Test
    @DisplayName("data 为字符串 URL → Redirect，签名正确")
    void createSuccessStringData() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        var captured = new String[2];

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any())).thenAnswer(inv -> {
                captured[0] = inv.getArgument(1);
                captured[1] = inv.getArgument(2);
                return response(200, "{\"code\":200,\"status\":\"success\",\"data\":\"https://pay.ez2/1\"}");
            });

            var outcome = new Ezfpay2Handler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Redirect.class);
            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.ez2/1");
        }
        assertThat(captured[0]).isEqualTo("https://gw.test/submit");
        var params = PaymentUtils.parseForm(captured[1]);
        assertThat(params).containsEntry("pid", "M1")
                .containsEntry("type", "alipay")
                .containsEntry("out_trade_no", TRADE_NO)
                .containsEntry("money", "1.00")
                .containsEntry("sign_type", "MD5");
        assertThat(Ezfpay2Sign.verify(params, KEY)).isTrue();
    }

    @Test
    @DisplayName("data 为对象 {url} → Redirect（源码实际形态）")
    void createSuccessObjectData() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200,
                            "{\"code\":200,\"data\":{\"url\":\"https://pay.ez2/2\"}}"));

            var outcome = new Ezfpay2Handler().alipay(ctx);

            assertThat(((PageOutcome.Redirect) outcome).url()).isEqualTo("https://pay.ez2/2");
        }
    }

    @Test
    @DisplayName("code 非 200 → 失败页透出 message")
    void createBizRejectionFails() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        when(ctx.getCallback().lockOrderExt(any())).thenReturn(LockExtResult.builder().build());
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> response(200, "{\"code\":500,\"message\":\"商户无效\"}"));

            var outcome = new Ezfpay2Handler().alipay(ctx);

            assertThat(outcome).isInstanceOf(PageOutcome.Failed.class);
            assertThat(((PageOutcome.Failed) outcome).failure().message()).isEqualTo("商户无效");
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

            assertThatThrownBy(() -> new Ezfpay2Handler().alipay(ctx))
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

            assertThatThrownBy(() -> new Ezfpay2Handler().alipay(ctx))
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
                    .thenAnswer(inv -> response(200, "{\"code\":200,\"data\":{}}"));

            assertThatThrownBy(() -> new Ezfpay2Handler().alipay(ctx))
                    .isInstanceOf(ResultUnknownException.class)
                    .hasMessage("渠道下单成功但未返回支付地址");
        }
    }

    // =========================================================================
    // 查单
    // =========================================================================

    @Test
    @DisplayName("status=1 + 单号/金额匹配 → S_OK，apiNo=trade_no")
    void queryPaidIsOk() throws Exception {
        var result = queryWith(queryJson(1, "1.00", "X1"));

        assertThat(result.getState()).isEqualTo(BizState.S_OK);
        assertThat(result.getApiNo()).isEqualTo("X1");
    }

    @Test
    @DisplayName("查单 money 缺失 → S_OK（源 PHP 二次确认只校验状态与单号）")
    void queryWithoutMoneyIsOk() throws Exception {
        var result = queryWith("""
                {"code":200,"data":{"status":1,"out_trade_no":"T1","trade_no":"X1"}}
                """);
        assertThat(result.getState()).isEqualTo(BizState.S_OK);
    }

    @Test
    @DisplayName("未支付 → S_WAIT")
    void queryUnpaidIsWait() throws Exception {
        assertThat(queryWith(queryJson(0, "1.00", "X1")).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("金额不符 → S_WAIT")
    void queryAmountMismatchIsWait() throws Exception {
        assertThat(queryWith(queryJson(1, "0.99", "X1")).getState()).isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单 code 非 200 → S_WAIT")
    void queryBizErrorIsWait() throws Exception {
        assertThat(queryWith("{\"code\":500,\"message\":\"商户无效\"}").getState())
                .isEqualTo(BizState.S_WAIT);
    }

    @Test
    @DisplayName("查单传输失败 → S_WAIT")
    void queryTransportFailureIsWait() throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenThrow(new IOException("timeout"));
            assertThat(new Ezfpay2Handler().query(ctx, req()).getState()).isEqualTo(BizState.S_WAIT);
        }
    }

    // =========================================================================
    // 通知
    // =========================================================================

    @Test
    @DisplayName("通知成功 + 二次查单已支付 → 完成订单并应答 success")
    void notifySuccessCompletesOrder() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1.00", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "X1")));
            var resp = new Ezfpay2Handler().notify(ctx);
            assertThat(resp).isInstanceOf(NotifyResponse.Ok.class);
            assertThat(((NotifyResponse.Ok) resp).body()).isEqualTo("success");
        }

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizNo()).isEqualTo(TRADE_NO);
        assertThat(captor.getValue().getState()).isEqualTo(BizState.S_OK);
        assertThat(captor.getValue().getApiNo()).isEqualTo("O1");
    }

    @Test
    @DisplayName("通知验签失败 → sign_error")
    void notifyBadSignFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("1.00", TRADE_NO);
        params.put("sign", "bad");
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new Ezfpay2Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额缺失 → amount_invalid")
    void notifyAmountMissingFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("1.00", TRADE_NO);
        params.remove("money");
        params.remove("real_money");
        params.put("sign", Ezfpay2Sign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new Ezfpay2Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_invalid");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知金额不符 → amount_mismatch")
    void notifyAmountMismatchFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("0.99", TRADE_NO)));

        var resp = new Ezfpay2Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("amount_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("通知商户号不符 → merchant_mismatch")
    void notifyMerchantMismatchFails() {
        var cb = mock(HostCallback.class);
        var params = notifyParams("1.00", TRADE_NO);
        params.put("access_id", "OTHER");
        params.put("sign", Ezfpay2Sign.sign(params, KEY));
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(params));

        var resp = new Ezfpay2Handler().notify(ctx);

        assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("merchant_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("二次查单未支付 → query_failed")
    void notifyQueryUnpaidFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1.00", TRADE_NO)));

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(0, "1.00", "X1")));
            var resp = new Ezfpay2Handler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("query_failed");
        }
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("完成订单抛异常 → complete_error")
    void notifyCompleteFailureFails() {
        var cb = mock(HostCallback.class);
        var ctx = notifyCtx(cb, PaymentUtils.encodeForm(notifyParams("1.00", TRADE_NO)));
        doThrow(new RuntimeException("db down")).when(cb).completeBiz(any());

        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, queryJson(1, "1.00", "X1")));
            var resp = new Ezfpay2Handler().notify(ctx);
            assertThat(((NotifyResponse.Fail) resp).body()).isEqualTo("complete_error");
        }
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private BizResult queryWith(String body) throws Exception {
        var ctx = ctx(mock(HostCallback.class));
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.get(any(), anyString()))
                    .thenAnswer(inv -> response(200, body));
            return new Ezfpay2Handler().query(ctx, req());
        }
    }

    private static BizRequest req() {
        return BizRequest.builder().bizType(BizType.T_PAY).build();
    }

    private static String queryJson(int status, String money, String tradeNo) {
        return "{\"code\":200,\"data\":{\"status\":" + status
                + ",\"out_trade_no\":\"" + TRADE_NO + "\",\"money\":\"" + money
                + "\",\"trade_no\":\"" + tradeNo + "\"}}";
    }

    private static Map<String, String> notifyParams(String money, String orderNo) {
        var params = new LinkedHashMap<String, String>();
        params.put("access_id", "M1");
        params.put("money", money);
        params.put("real_money", money);
        params.put("order_number", "O1");
        params.put("out_trade_no", orderNo);
        params.put("sign", Ezfpay2Sign.sign(params, KEY));
        return params;
    }

    private static HttpHelper.HttpResponse response(int status, String body) {
        return new HttpHelper.HttpResponse(status, Map.of(), body.getBytes(StandardCharsets.UTF_8),
                "req", 10, 1);
    }

    private static InvokeContext notifyCtx(HostCallback cb, String query) {
        var ctx = ctx(cb);
        ctx.setRequest(RequestSnapshot.builder().method("GET").query(query).build());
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
            cfg.put("pid", "M1");
            cfg.put("secretKey", KEY);
            cfg.put("gatewayCode", "alipay");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }
}
