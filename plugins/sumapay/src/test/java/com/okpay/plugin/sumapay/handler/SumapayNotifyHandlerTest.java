package com.okpay.plugin.sumapay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.model.*;
import com.okpay.plugin.sdk.HttpHelper;
import com.okpay.plugin.sdk.Notify;
import com.okpay.plugin.sumapay.TestKeys;
import com.okpay.plugin.sumapay.util.SumapaySignUtil;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * SumapayNotifyHandler 通知：GBK 表单解析、双路径退款验签、金额校验、
 * 状态推进（completeOrder/completeRefund）与 ack 文案（Notify.ok / Notify.fail）。
 *
 * <p>终态推进前必经官方查单确认（共享 SumapayQueryHandler）：查单未确认同终态 → query_failed
 * 不推进。退款通知经支付订单查单（无退款查询接口）。</p>
 */
@DisplayName("SumapayNotifyHandler 通知")
class SumapayNotifyHandlerTest {

    private static final Charset GBK = Charset.forName("GBK");

    private static final List<String> ORDER_NOTIFY_FIELDS = List.of(
            "requestId", "payId", "fiscalDate", "description", "totalPrice",
            "tradeAmount", "tradeFee");
    private static final List<String> REFUND_NOTIFY_FIELDS = List.of(
            "requestId", "originalRequestId", "refundResult", "refundTime");
    private static final List<String> PAY_MERCHANT_NOTIFY_FIELDS = List.of(
            "requestId", "merchantCode", "result");
    private static final List<String> TRANSFER_NOTIFY_FIELDS = List.of(
            "requestId", "result", "sum");

    // =========================================================================
    // 支付通知
    // =========================================================================

    @Test
    @DisplayName("支付通知验签通过 + 查单确认成功 → 完成订单（apiNo=查单回执优先、buyer=openId）→ success")
    void orderNotifyOk() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "2", "bankCode", "wechatpay",
                "openId", "wxOPENID1", "alipayUserId", "2088-1",
                "channelSn", "FX202608230001", "totalPrice", "1.00"), ORDER_NOTIFY_FIELDS));
        var cb = ctx.getCallback();

        var resp = run(() -> new SumapayNotifyHandler().notify(ctx),
                orderQueryResp("2", "FXQRY1"));

        assertThat(resp).isEqualTo(Notify.ok("success"));
        var captor = ArgumentCaptor.forClass(com.okpay.plugin.model.CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getApiNo()).isEqualTo("FXQRY1");
        assertThat(captor.getValue().getBuyer()).isEqualTo("wxOPENID1");
    }

    @Test
    @DisplayName("支付通知查单未确认成功（处理中）→ query_failed，不推进")
    void orderNotifyQueryNotConfirmed() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "2", "bankCode", "wechatpay",
                "openId", "wxOPENID1", "channelSn", "FX001", "totalPrice", "1.00"),
                ORDER_NOTIFY_FIELDS));
        var cb = ctx.getCallback();

        var resp = run(() -> new SumapayNotifyHandler().notify(ctx),
                orderQueryResp("1", ""));

        assertThat(resp).isEqualTo(Notify.fail("query_failed"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知（非微信支付）+ 查单确认 → buyer 取 alipayUserId")
    void orderNotifyAlipayBuyer() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "2", "bankCode", "alipay",
                "alipayUserId", "2088-2", "channelSn", "FX001", "totalPrice", "1.00"),
                ORDER_NOTIFY_FIELDS));
        var cb = ctx.getCallback();

        run(() -> { new SumapayNotifyHandler().notify(ctx); return null; },
                orderQueryResp("2", "FXQRY1"));

        var captor = ArgumentCaptor.forClass(com.okpay.plugin.model.CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBuyer()).isEqualTo("2088-2");
    }

    @Test
    @DisplayName("支付通知无 totalPrice → 拒收 amount_missing，不推进")
    void orderNotifyWithoutPriceRejected() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "2", "channelSn", "FX001"),
                ORDER_NOTIFY_FIELDS));
        var cb = ctx.getCallback();

        var resp = new SumapayNotifyHandler().notify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("amount_missing"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知 totalPrice 非数字 → 拒收 amount_invalid，不推进")
    void orderNotifyInvalidPriceRejected() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "2", "totalPrice", "abc"),
                ORDER_NOTIFY_FIELDS));
        var cb = ctx.getCallback();

        var resp = new SumapayNotifyHandler().notify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("amount_invalid"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知金额不符 → amount_mismatch")
    void orderNotifyAmountMismatch() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "2", "totalPrice", "2.00"),
                ORDER_NOTIFY_FIELDS));

        var resp = new SumapayNotifyHandler().notify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("amount_mismatch"));
    }

    @Test
    @DisplayName("支付通知验签失败 → sign_error，不推进状态")
    void orderNotifySignError() throws Exception {
        var ctx = notifyCtx(gbkForm(Map.of(
                "requestId", "T1", "status", "2", "totalPrice", "1.00",
                "resultSignature", "BAD")));
        var cb = ctx.getCallback();

        var resp = new SumapayNotifyHandler().notify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("sign_error"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知 status != 2 → fail")
    void orderNotifyStatusInvalid() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "T1", "status", "1"), ORDER_NOTIFY_FIELDS));

        var resp = new SumapayNotifyHandler().notify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("fail"));
    }

    @Test
    @DisplayName("支付通知 requestId 与订单不符 → fail")
    void orderNotifyTradeNoMismatch() throws Exception {
        var ctx = notifyCtx(orderForm(Map.of(
                "requestId", "OTHER1", "status", "2", "totalPrice", "1.00"),
                ORDER_NOTIFY_FIELDS));

        var resp = new SumapayNotifyHandler().notify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("fail"));
    }

    // =========================================================================
    // 退款通知
    // =========================================================================

    @Test
    @DisplayName("退款通知 refundResult=0 + 查单确认支付成功 → 退款成功终态")
    void refundNotifyOk() throws Exception {
        var ctx = refundNotifyCtx(refundForm(Map.of(
                "requestId", "R1", "originalRequestId", "T1",
                "refundResult", "0", "refundTime", "20260823120000")));
        var cb = ctx.getCallback();

        var resp = run(() -> new SumapayNotifyHandler().refundNotify(ctx),
                orderQueryResp("2", "FX001"));

        assertThat(resp).isEqualTo(Notify.ok("success"));
        var captor = ArgumentCaptor.forClass(com.okpay.plugin.model.CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getState()).isEqualTo(com.okpay.plugin.enums.BizState.S_OK);
        // apiNo 取支付订单查单回执优先（丰付无退款查询接口，无法取得退款渠道流水）
        assertThat(captor.getValue().getApiNo()).isEqualTo("FX001");
    }

    @Test
    @DisplayName("退款通知 refundResult=0 + 查单未确认（处理中）→ query_failed，不推进")
    void refundNotifyQueryNotConfirmed() throws Exception {
        var ctx = refundNotifyCtx(refundForm(Map.of(
                "requestId", "R1", "originalRequestId", "T1",
                "refundResult", "0", "refundTime", "20260823120000")));
        var cb = ctx.getCallback();

        var resp = run(() -> new SumapayNotifyHandler().refundNotify(ctx),
                orderQueryResp("1", ""));

        assertThat(resp).isEqualTo(Notify.fail("query_failed"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("退款通知 refundResult=1 → 退款失败终态（丰付无退款查询接口，验签+单号校验即为确认上限）")
    void refundNotifyFail() throws Exception {
        var ctx = refundNotifyCtx(refundForm(Map.of(
                "requestId", "R1", "originalRequestId", "T1",
                "refundResult", "1", "refundTime", "20260823120000")));
        var cb = ctx.getCallback();

        new SumapayNotifyHandler().refundNotify(ctx);

        var captor = ArgumentCaptor.forClass(com.okpay.plugin.model.CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getState()).isEqualTo(com.okpay.plugin.enums.BizState.S_FAIL);
    }

    @Test
    @DisplayName("退款通知 refundResult 其他 → 退款处理中")
    void refundNotifyPending() throws Exception {
        var ctx = refundNotifyCtx(refundForm(Map.of(
                "requestId", "R1", "originalRequestId", "T1",
                "refundResult", "9", "refundTime", "20260823120000")));
        var cb = ctx.getCallback();

        new SumapayNotifyHandler().refundNotify(ctx);

        var captor = ArgumentCaptor.forClass(com.okpay.plugin.model.CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getState()).isEqualTo(com.okpay.plugin.enums.BizState.S_WAIT);
        assertThat(captor.getValue().getApiNo()).isEqualTo("T1");
    }

    @Test
    @DisplayName("退款通知 requestId 与退款单号不符 → refund_mismatch")
    void refundNotifyMismatch() throws Exception {
        var ctx = refundNotifyCtx(refundForm(Map.of(
                "requestId", "R9", "originalRequestId", "T1",
                "refundResult", "0", "refundTime", "20260823120000")));

        var resp = new SumapayNotifyHandler().refundNotify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("refund_mismatch"));
    }

    @Test
    @DisplayName("退款通知带 result 字段 → 按付款通知字段表验签（误走退款表则无 resultSignature 直接 sign_error）")
    void refundNotifyWithResultField() throws Exception {
        // requestId 为付款单（F 前缀），验签通过后命中 refund_mismatch 而非 sign_error，
        // 证明验签走了付款通知字段表（signature 而非 resultSignature）
        var ctx = refundNotifyCtx(gbkForm(signedFields(Map.of(
                "requestId", "FR1", "merchantCode", "SM1", "result", "00000"),
                PAY_MERCHANT_NOTIFY_FIELDS, "signature")));

        var resp = new SumapayNotifyHandler().refundNotify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("refund_mismatch"));
    }

    @Test
    @DisplayName("退款通知验签失败 → sign_error")
    void refundNotifySignError() throws Exception {
        var ctx = refundNotifyCtx(gbkForm(Map.of(
                "requestId", "R1", "originalRequestId", "T1",
                "refundResult", "0", "refundTime", "20260823120000",
                "resultSignature", "BAD")));

        var resp = new SumapayNotifyHandler().refundNotify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("sign_error"));
    }

    // =========================================================================
    // 付款至二级户通知
    // =========================================================================

    @Test
    @DisplayName("付款至二级户通知验签通过 → 仅签收 success")
    void payMerchantNotifyOk() throws Exception {
        var ctx = notifyCtx(gbkForm(signedFields(Map.of(
                "requestId", "FR1", "merchantCode", "SM1", "result", "00000"),
                PAY_MERCHANT_NOTIFY_FIELDS, "signature")));

        var resp = new SumapayNotifyHandler().payMerchantNotify(ctx);

        assertThat(resp).isEqualTo(Notify.ok("success"));
    }

    @Test
    @DisplayName("付款至二级户通知验签失败 → sign_error")
    void payMerchantNotifySignError() throws Exception {
        var ctx = notifyCtx(gbkForm(Map.of(
                "requestId", "FR1", "merchantCode", "SM1", "result", "00000")));

        var resp = new SumapayNotifyHandler().payMerchantNotify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("sign_error"));
    }

    // =========================================================================
    // 打款通知
    // =========================================================================

    @Test
    @DisplayName("打款通知 result=00000 + 查单确认成功 + 金额一致 → 打款成功（apiNo=查单回执优先）")
    void transferNotifyOk() throws Exception {
        var ctx = transferNotifyCtx(transferForm(Map.of(
                "requestId", "T1", "result", "00000", "sum", "1.00")));

        var resp = run(() -> new SumapayNotifyHandler().transferNotify(ctx),
                payoutQueryResp("2"));

        assertThat(resp).isEqualTo(Notify.ok("success"));
        var d = capturedComplete(ctx).getValue();
        assertThat(d.getBizType()).isEqualTo(com.okpay.plugin.enums.BizType.T_XFER);
        assertThat(d.getState()).isEqualTo(com.okpay.plugin.enums.BizState.S_OK);
    }

    @Test
    @DisplayName("打款通知 result=00000 + 查单未确认（处理中）→ query_failed，不推进")
    void transferNotifyQueryNotConfirmed() throws Exception {
        var ctx = transferNotifyCtx(transferForm(Map.of(
                "requestId", "T1", "result", "00000", "sum", "1.00")));
        var cb = ctx.getCallback();

        var resp = run(() -> new SumapayNotifyHandler().transferNotify(ctx),
                payoutQueryResp("1"));

        assertThat(resp).isEqualTo(Notify.fail("query_failed"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("打款通知金额不符 → amount_mismatch")
    void transferNotifyAmountMismatch() throws Exception {
        var ctx = transferNotifyCtx(transferForm(Map.of(
                "requestId", "T1", "result", "00000", "sum", "2.00")));

        var resp = new SumapayNotifyHandler().transferNotify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("amount_mismatch"));
        verify(ctx.getCallback(), never()).completeBiz(any());
    }

    @Test
    @DisplayName("打款通知明确失败码 + 查单确认失败 → S_FAIL；处理中码 → S_WAIT（无查单）")
    void transferNotifyStatusMapping() throws Exception {
        var fail = transferNotifyCtx(transferForm(Map.of(
                "requestId", "T1", "result", "200300162", "sum", "1.00")));
        run(() -> { new SumapayNotifyHandler().transferNotify(fail); return null; },
                payoutQueryResp("3"));
        assertThat(capturedComplete(fail).getValue().getState())
                .isEqualTo(com.okpay.plugin.enums.BizState.S_FAIL);

        var wait = transferNotifyCtx(transferForm(Map.of(
                "requestId", "T1", "result", "00001", "sum", "1.00")));
        new SumapayNotifyHandler().transferNotify(wait);
        assertThat(capturedComplete(wait).getValue().getState())
                .isEqualTo(com.okpay.plugin.enums.BizState.S_WAIT);
    }

    @Test
    @DisplayName("打款通知明确失败码 + 查单未确认失败（处理中）→ query_failed，不推进")
    void transferNotifyFailQueryNotConfirmed() throws Exception {
        var ctx = transferNotifyCtx(transferForm(Map.of(
                "requestId", "T1", "result", "200300162", "sum", "1.00")));
        var cb = ctx.getCallback();

        var resp = run(() -> new SumapayNotifyHandler().transferNotify(ctx),
                payoutQueryResp("1"));

        assertThat(resp).isEqualTo(Notify.fail("query_failed"));
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("打款通知验签失败 → sign_error")
    void transferNotifySignError() throws Exception {
        var ctx = transferNotifyCtx(gbkForm(Map.of(
                "requestId", "T1", "result", "00000", "sum", "1.00")));

        var resp = new SumapayNotifyHandler().transferNotify(ctx);

        assertThat(resp).isEqualTo(Notify.fail("sign_error"));
        verify(ctx.getCallback(), never()).completeBiz(any());
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private static ArgumentCaptor<CompleteBizRequest> capturedComplete(InvokeContext ctx) {
        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(ctx.getCallback()).completeBiz(captor.capture());
        return captor;
    }

    // -------------------------------------------------------------------------
    // 查单确认桩（与 SumapayQueryHandler 应答验签同源）
    // -------------------------------------------------------------------------

    private static final List<String> ORDER_QUERY_RESP_FIELDS = List.of(
            "requestId", "result", "merchantCode", "originalRequestId",
            "tradeId", "tradeSum", "status", "requestTime");
    private static final List<String> PAYOUT_QUERY_RESP_FIELDS = List.of(
            "requestId", "result", "status", "dealRemark");

    /** 在 HttpHelper.postBytes 桩（返回查单确认应答）内执行通知处理 */
    private static NotifyResponse run(Supplier<NotifyResponse> action, HttpHelper.HttpResponse queryResp) {
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.postBytes(any(), anyString(), any(), anyString(), any()))
                    .thenReturn(queryResp);
            return action.get();
        }
    }

    /** 支付订单查单应答：status 2 成功 / 其余处理中；tradeId 用 Q 前缀区分通知值优先级 */
    private static HttpHelper.HttpResponse orderQueryResp(String status, String tradeId) {
        try {
            var m = new LinkedHashMap<String, String>();
            m.put("requestId", "ST1");
            m.put("result", "00000");
            m.put("merchantCode", "SM1");
            m.put("originalRequestId", "T1");
            m.put("tradeId", tradeId);
            m.put("tradeSum", "1.00");
            m.put("status", status);
            m.put("requestTime", "20260823120000");
            m.put("signature", SumapaySignUtil.sign(TestKeys.PRIVATE_KEY,
                    SumapaySignUtil.concat(m, ORDER_QUERY_RESP_FIELDS)));
            return new HttpHelper.HttpResponse(200, Map.of(),
                    HttpHelper.MAPPER.writeValueAsBytes(m), "req", 10, 1);
        } catch (Exception e) {
            throw new IllegalStateException("查单应答序列化失败", e);
        }
    }

    /** 打款查单应答：status 2 成功 / 3.. 明确失败 / 其余处理中 */
    private static HttpHelper.HttpResponse payoutQueryResp(String status) {
        try {
            var m = new LinkedHashMap<String, String>();
            m.put("requestId", "ST1");
            m.put("result", "00000");
            m.put("status", status);
            m.put("dealRemark", "");
            m.put("signature", SumapaySignUtil.sign(TestKeys.PRIVATE_KEY,
                    SumapaySignUtil.concat(m, PAYOUT_QUERY_RESP_FIELDS)));
            return new HttpHelper.HttpResponse(200, Map.of(),
                    HttpHelper.MAPPER.writeValueAsBytes(m), "req", 10, 1);
        } catch (Exception e) {
            throw new IllegalStateException("查单应答序列化失败", e);
        }
    }

    private InvokeContext notifyCtx(byte[] body) {
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw()).build())
                .order(OrderSnapshot.builder().tradeNo("T1").real(100L).type("alipay").build())
                .callback(mock(HostCallback.class))
                .config(ConfigSnapshot.builder().siteDomain("https://pay.example.com")
                        .notifyDomain("https://pay.example.com").build())
                .request(RequestSnapshot.builder().body(body).build())
                .build();
    }

    private InvokeContext refundNotifyCtx(byte[] body) {
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw()).build())
                .refund(RefundSnapshot.builder().refundNo("R1").tradeNo("T1").amount(100L).build())
                .callback(mock(HostCallback.class))
                .config(ConfigSnapshot.builder().siteDomain("https://pay.example.com")
                        .notifyDomain("https://pay.example.com").build())
                .request(RequestSnapshot.builder().body(body).build())
                .build();
    }

    private InvokeContext transferNotifyCtx(byte[] body) {
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw()).build())
                .transfer(TransferSnapshot.builder().tradeNo("T1").amount(100L).build())
                .callback(mock(HostCallback.class))
                .config(ConfigSnapshot.builder().siteDomain("https://pay.example.com")
                        .notifyDomain("https://pay.example.com").build())
                .request(RequestSnapshot.builder().body(body).build())
                .build();
    }

    private static byte[] cfgRaw() {
        try {
            var cfg = new LinkedHashMap<String, Object>();
            cfg.put("appid", "SM1");
            cfg.put("appuserid", "AU1");
            cfg.put("appmchid", "SUB1");
            cfg.put("appkey", TestKeys.PUBLIC_KEY);
            cfg.put("appsecret", TestKeys.PRIVATE_KEY);
            cfg.put("biztype", "1");
            return HttpHelper.MAPPER.writeValueAsBytes(cfg);
        } catch (Exception e) {
            throw new IllegalStateException("通道配置序列化失败", e);
        }
    }

    /** 支付通知表单（GBK 编码 + resultSignature 签名） */
    private static byte[] orderForm(Map<String, String> fields, List<String> signFields) throws Exception {
        return gbkForm(signedFields(fields, signFields, "resultSignature"));
    }

    /** 退款通知表单（GBK 编码 + resultSignature 签名） */
    private static byte[] refundForm(Map<String, String> fields) throws Exception {
        return gbkForm(signedFields(fields, REFUND_NOTIFY_FIELDS, "resultSignature"));
    }

    /** 打款通知表单（GBK 编码 + signature 签名） */
    private static byte[] transferForm(Map<String, String> fields) throws Exception {
        return gbkForm(signedFields(fields, TRANSFER_NOTIFY_FIELDS, "signature"));
    }

    private static Map<String, String> signedFields(Map<String, String> fields,
                                                    List<String> signFields, String signKey) throws Exception {
        var m = new LinkedHashMap<String, String>();
        m.put("merchantCode", "SM1");
        m.putAll(fields);
        m.put(signKey, SumapaySignUtil.sign(TestKeys.PRIVATE_KEY,
                SumapaySignUtil.concat(m, signFields)));
        return m;
    }

    /** GBK 编码表单体 */
    private static byte[] gbkForm(Map<String, String> params) throws Exception {
        var sb = new StringBuilder();
        for (var e : params.entrySet()) {
            if (!sb.isEmpty()) sb.append('&');
            sb.append(URLEncoder.encode(e.getKey(), GBK)).append('=')
              .append(URLEncoder.encode(e.getValue(), GBK));
        }
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }
}
