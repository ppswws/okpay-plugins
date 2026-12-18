package com.okpay.plugin.alipay.handler;

import com.okpay.plugin.HostCallback;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.model.ChannelSnapshot;
import com.okpay.plugin.model.CompleteBizRequest;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.model.NotifyResponse;
import com.okpay.plugin.model.OrderSnapshot;
import com.okpay.plugin.model.RefundSnapshot;
import com.okpay.plugin.model.RequestSnapshot;
import com.okpay.plugin.model.SubOrderSnapshot;
import com.okpay.plugin.model.UpdateSubOrderRequest;
import com.okpay.plugin.sdk.AlipayOpenApiClient;
import com.okpay.plugin.sdk.HttpHelper;
import com.okpay.plugin.sdk.RsaKeys;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

/**
 * 支付通知金额校验 fail-closed；
 * 合单退款通知：首个子单成功不终态，全子单退完才推进主退款单，重发幂等，金额缺失不推进。
 *
 * <p>真实密钥 + 真实验签（RSA2 通知签名走真实公钥校验）。</p>
 *
 * <p>终态推进前必经官方查单确认（共享 AlipayQueryHandler）：查单未确认同终态 → query_failed 不推进。</p>
 */
@DisplayName("AlipayNotifyHandler 支付通知/合单退款通知")
class AlipayNotifyHandlerTest {

    /** 通知应答体（Ok/Fail 共用可读文案） */
    private static String bodyOf(NotifyResponse resp) {
        return switch (resp) {
            case NotifyResponse.Ok ok -> ok.body();
            case NotifyResponse.Fail fail -> fail.body();
        };
    }

    private static final String APP_ID = "2021000000000001";
    private static KeyPair KP;
    /** 支付宝证书对应私钥（用于查询应答签名，cert mode 验签走证书公钥） */
    private static java.security.PrivateKey ALIPAY_CERT_KEY;

    @BeforeAll
    static void setUp() throws Exception {
        var kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KP = kpg.generateKeyPair();
        ALIPAY_CERT_KEY = RsaKeys.loadPrivateKey(loadResource("alipay.key"));
    }

    private static String pem(String header, byte[] der) {
        var b64 = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.UTF_8))
                .encodeToString(der);
        return "-----BEGIN " + header + "-----\n" + b64 + "\n-----END " + header + "-----";
    }

    private static byte[] cfgRaw() throws Exception {
        return HttpHelper.MAPPER.writeValueAsBytes(Map.of(
                "appid", APP_ID,
                "appsecret", pem("PRIVATE KEY", KP.getPrivate().getEncoded()),
                "appkey", pem("PUBLIC KEY", KP.getPublic().getEncoded())));
    }

    // =========================================================================
    // 证书模式（authMode=cert）：通知验签密钥取自支付宝公钥证书
    // =========================================================================

    private static String loadResource(String name) throws Exception {
        try (var in = AlipayNotifyHandlerTest.class.getResourceAsStream("/certs/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 证书模式配置：认证维度 authMode=cert + 三证书（测试资源，openssl 生成） */
    private static byte[] certCfgRaw() throws Exception {
        return HttpHelper.MAPPER.writeValueAsBytes(Map.of(
                "appid", APP_ID,
                "appsecret", pem("PRIVATE KEY", KP.getPrivate().getEncoded()),
                "authMode", "cert",
                "app_cert", loadResource("alipay_app_cert.pem"),
                "alipay_cert", loadResource("alipay_cert.pem"),
                "root_cert", loadResource("alipay_root_cert.pem")));
    }

    /** 证书模式通知体：以支付宝证书对应私钥签名（验签公钥 = 支付宝公钥证书公钥） */
    private static byte[] certSignedForm(LinkedHashMap<String, String> params) throws Exception {
        var alipayKey = RsaKeys.loadPrivateKey(loadResource("alipay.key"));
        params.put("sign", RsaKeys.sign(
                AlipayOpenApiClient.signContentForVerify(params), alipayKey));
        params.put("sign_type", "RSA2");
        var sb = new StringBuilder();
        for (var e : params.entrySet())
            sb.append(e.getKey()).append("=")
                    .append(java.net.URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).append("&");
        return sb.substring(0, sb.length() - 1).getBytes(StandardCharsets.UTF_8);
    }

    private InvokeContext certNotifyCtx(long real, byte[] body, HostCallback cb) throws Exception {
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(certCfgRaw()).build())
                .order(OrderSnapshot.builder().tradeNo("T1").real(real).build())
                .request(RequestSnapshot.builder().body(body).build())
                .callback(cb)
                .build();
    }

    @Test
    @DisplayName("证书模式支付通知：支付宝证书私钥签名 + 查单确认成功 → 验签通过走完成链路")
    void payNotifyCertModeCompletesOrder() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "T1");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "1.00");
        params.put("trade_no", "ALI_CERT_NO");
        params.put("buyer_id", "BUYER1");
        var ctx = certNotifyCtx(100L, certSignedForm(params), cb);

        // 证书模式：查询应答须用支付宝证书私钥（ALIPAY_CERT_KEY）签名，验签走证书公钥
        var resp = run(() -> new AlipayNotifyHandler().payNotify(ctx),
                certQueryOrderSuccess("T1", "ALI_CERT_NO", "BUYER1"));
        assertThat(bodyOf(resp)).isEqualTo("success");

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getApiNo()).isEqualTo("ALI_CERT_NO");
    }

    @Test
    @DisplayName("证书模式支付通知：篡改金额 → 验签拒绝（sign_error，不推进订单）")
    void payNotifyCertModeRejectsTampered() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "0.01");
        params.put("trade_no", "ALI_CERT_NO");
        // 先按 0.01 真实签名，再改表单体金额为 999.00（不重签）→ 验签必然失败
        var body = new String(certSignedForm(params), StandardCharsets.UTF_8)
                .replace("total_amount=0.01", "total_amount=999.00")
                .getBytes(StandardCharsets.UTF_8);
        var ctx = certNotifyCtx(100L, body, cb);

        var resp = new AlipayNotifyHandler().payNotify(ctx);
        assertThat(bodyOf(resp)).isEqualTo("sign_error");
        verify(cb, never()).completeBiz(any());
    }

    private InvokeContext notifyCtx(long real, byte[] body, HostCallback cb) throws Exception {
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw()).build())
                .order(OrderSnapshot.builder().tradeNo("T1").real(real).build())
                .request(RequestSnapshot.builder().body(body).build())
                .callback(cb)
                .build();
    }

    /** 构造 urlencoded 通知体：RSA2 签名走真实私钥（验签按官方规则剔除 sign/sign_type）。
     *  值必须 URL 编码：签名 base64 含 '+'，服务端 URLDecoder 会将其还原为 '+'。 */
    private static byte[] signedForm(LinkedHashMap<String, String> params) throws Exception {
        params.put("sign", RsaKeys.sign(
                AlipayOpenApiClient.signContentForVerify(params), KP.getPrivate()));
        params.put("sign_type", "RSA2");
        var sb = new StringBuilder();
        for (var e : params.entrySet())
            sb.append(e.getKey()).append("=")
                    .append(java.net.URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).append("&");
        return sb.substring(0, sb.length() - 1).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("支付通知：走完成链路（apiNo/buyer 取查单回执优先）")
    void payNotifyCompletesOrder() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "T1");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "1.00");
        params.put("trade_no", "ALI_NO");
        params.put("buyer_id", "BUYER1");
        var ctx = notifyCtx(100L, signedForm(params), cb);

        var resp = run(() -> new AlipayNotifyHandler().payNotify(ctx),
                queryOrderSuccess("T1", "QALI_NO", "QBUYER1"));
        assertThat(bodyOf(resp)).isEqualTo("success");

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getApiNo()).isEqualTo("QALI_NO");
        assertThat(captor.getValue().getBuyer()).isEqualTo("QBUYER1");
        verify(cb, never()).lockOrderExt(any());
    }

    @Test
    @DisplayName("支付通知查单未确认成功（WAIT_BUYER_PAY）→ query_failed，不推进")
    void payNotifyQueryNotConfirmed() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "T1");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "1.00");
        params.put("trade_no", "ALI_NO");
        var ctx = notifyCtx(100L, signedForm(params), cb);

        var resp = run(() -> new AlipayNotifyHandler().payNotify(ctx),
                queryOrderWait("WAIT_BUYER_PAY"));
        assertThat(bodyOf(resp)).isEqualTo("query_failed");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("支付通知 out_trade_no 与本地订单不符 → 拒收（验签不保证回调就是本地订单）")
    void payNotifyOutTradeNoMismatchRejected() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "OTHER_ORDER");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "1.00");
        params.put("trade_no", "ALI_NO");
        var ctx = notifyCtx(100L, signedForm(params), cb);

        var resp = new AlipayNotifyHandler().payNotify(ctx);
        assertThat(bodyOf(resp)).isEqualTo("order_mismatch");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("buyer_id 缺失回退 buyer_open_id（新版接口返回应用级标识）")
    void payNotifyFallsBackToBuyerOpenId() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "T1");
        params.put("trade_status", "TRADE_SUCCESS");
        params.put("total_amount", "1.00");
        params.put("trade_no", "ALI_NO");
        params.put("buyer_open_id", "OPENID1");
        var ctx = notifyCtx(100L, signedForm(params), cb);

        var resp = run(() -> new AlipayNotifyHandler().payNotify(ctx),
                queryOrderSuccess("T1", "ALI_NO", "QOPENID1"));
        assertThat(bodyOf(resp)).isEqualTo("success");

        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBuyer()).isEqualTo("QOPENID1");
    }

    @Test
    @DisplayName("支付通知 TRADE_CLOSED（未付款超时关闭/支付后全额退款）→ ack，不推进、不写失败（支付订单无失败终态）")
    void payNotifyTradeClosedAckedWithoutStatusWrite() throws Exception {
        var cb = mock(HostCallback.class);
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", "T1");
        params.put("trade_status", "TRADE_CLOSED");
        params.put("total_amount", "1.00");
        params.put("trade_no", "ALI_NO");
        var ctx = notifyCtx(100L, signedForm(params), cb);

        assertThat(bodyOf(new AlipayNotifyHandler().payNotify(ctx))).isEqualTo("success");
        verify(cb, never()).completeBiz(any());
    }

    // =========================================================================
    // 合单退款通知（B2：对称终态——全子单退完才推进主退款单，通知重发幂等）
    // =========================================================================

    /** 合单退款通知 ctx：R 前缀退款单 + 有子单的主订单 */
    private InvokeContext refundNotifyCtx(LinkedHashMap<String, String> params, HostCallback cb) throws Exception {
        return InvokeContext.builder()
                .requestId("r1")
                .channel(ChannelSnapshot.builder().cfgRaw(cfgRaw()).build())
                .refund(RefundSnapshot.builder().refundNo("R1").tradeNo("T1").amount(30000).build())
                .request(RequestSnapshot.builder().body(signedForm(params)).build())
                .callback(cb)
                .build();
    }

    private static LinkedHashMap<String, String> refundNotifyParams(String subTradeNo, String outRequestNo, String fee) {
        var params = new LinkedHashMap<String, String>();
        params.put("app_id", APP_ID);
        params.put("out_trade_no", subTradeNo);
        params.put("out_request_no", outRequestNo);
        params.put("refund_status", "REFUND_SUCCESS");
        params.put("refund_fee", fee);
        params.put("trade_no", "TX1");
        return params;
    }

    private static List<SubOrderSnapshot> twoSubs(long refunded1, long refunded2) {
        return List.of(
                SubOrderSnapshot.builder().subTradeNo("S1").tradeNo("T1").money(15000).refundMoney(refunded1).build(),
                SubOrderSnapshot.builder().subTradeNo("S2").tradeNo("T1").money(15000).refundMoney(refunded2).build());
    }

    @Test
    @DisplayName("合单退款通知：首个子单成功 → 累计子单但主退款单不终态")
    void combineRefundNotifyFirstSubNotFinal() throws Exception {
        var cb = mock(HostCallback.class);
        when(cb.getSubOrders(any())).thenReturn(twoSubs(0, 0)).thenReturn(twoSubs(15000, 0));
        var ctx = refundNotifyCtx(refundNotifyParams("S1", "R1_1", "150.00"), cb);

        var resp = new AlipayNotifyHandler().refundNotify(ctx);
        assertThat(bodyOf(resp)).isEqualTo("success");

        var captor = ArgumentCaptor.forClass(UpdateSubOrderRequest.class);
        verify(cb).updateSubOrder(captor.capture());
        assertThat(captor.getValue().getSubTradeNo()).isEqualTo("S1");
        assertThat(captor.getValue().getRefundDelta()).isEqualTo(15000);
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("合单退款通知：全子单退完 + 查单确认退款成功 → 推进主退款单终态")
    void combineRefundNotifyAllSubsFinal() throws Exception {
        var cb = mock(HostCallback.class);
        when(cb.getSubOrders(any())).thenReturn(twoSubs(15000, 0)).thenReturn(twoSubs(15000, 15000));
        var ctx = refundNotifyCtx(refundNotifyParams("S2", "R1_2", "150.00"), cb);

        var resp = run(() -> new AlipayNotifyHandler().refundNotify(ctx),
                queryRefundSuccess("R1", "TX1"));
        assertThat(bodyOf(resp)).isEqualTo("success");

        verify(cb).updateSubOrder(any());
        var captor = ArgumentCaptor.forClass(CompleteBizRequest.class);
        verify(cb).completeBiz(captor.capture());
        assertThat(captor.getValue().getBizType()).isEqualTo(com.okpay.plugin.enums.BizType.T_REF);
        assertThat(captor.getValue().getState()).isEqualTo(com.okpay.plugin.enums.BizState.S_OK);
        // apiNo：合单查单回执（refundCombine）不带渠道流水号 → 回退通知报文 trade_no
        assertThat(captor.getValue().getApiNo()).isEqualTo("TX1");
    }

    @Test
    @DisplayName("合单退款通知：全子单退完 + 查单确认异常（回执不可得）→ query_failed，不推进")
    void combineRefundNotifyAllSubsQueryNotConfirmed() throws Exception {
        var cb = mock(HostCallback.class);
        // 前两次 getSubOrders 供通知累计判定（subs / after），第三次由查单续退路径触发并失败
        when(cb.getSubOrders(any())).thenReturn(twoSubs(15000, 0))
                .thenReturn(twoSubs(15000, 15000))
                .thenThrow(new RuntimeException("db down"));
        var ctx = refundNotifyCtx(refundNotifyParams("S2", "R1_2", "150.00"), cb);

        var resp = run(() -> new AlipayNotifyHandler().refundNotify(ctx),
                queryRefundWait("R1"));
        assertThat(bodyOf(resp)).isEqualTo("query_failed");

        verify(cb).updateSubOrder(any());
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("合单退款通知重发：子单已到额 → 超限被拒（幂等）；部分退完不推进终态")
    void combineRefundNotifyResendIdempotent() throws Exception {
        var cb = mock(HostCallback.class);
        // 子单1已退满、子单2未退：重发子单1通知 → 累计超限被拒，且未全退完 → 不推进主退款单
        when(cb.getSubOrders(any())).thenReturn(twoSubs(15000, 0));
        doThrow(new IllegalStateException("子单退款累计超限"))
                .when(cb).updateSubOrder(any());
        var ctx = refundNotifyCtx(refundNotifyParams("S1", "R1_1", "150.00"), cb);

        var resp = new AlipayNotifyHandler().refundNotify(ctx);
        assertThat(bodyOf(resp)).isEqualTo("success");
        verify(cb, never()).completeBiz(any());
    }

    @Test
    @DisplayName("合单退款通知金额缺失/非法 → 不累计不推进（靠查单兜底）")
    void combineRefundNotifyMissingFee() throws Exception {
        var cb = mock(HostCallback.class);
        when(cb.getSubOrders(any())).thenReturn(twoSubs(0, 0));
        var params = refundNotifyParams("S1", "R1_1", "");
        var ctx = refundNotifyCtx(params, cb);

        var resp = new AlipayNotifyHandler().refundNotify(ctx);
        assertThat(bodyOf(resp)).isEqualTo("success");

        verify(cb, never()).updateSubOrder(any());
        verify(cb, never()).completeBiz(any());
    }

    // =========================================================================
    // 内部：查单确认桩（与 AlipayQueryHandler 应答验签同源）
    // =========================================================================

    /** 在 HttpHelper.post 桩（返回查单确认应答）内执行通知处理 */
    private static NotifyResponse run(Supplier<NotifyResponse> action, byte[] queryBody) {
        try (MockedStatic<HttpHelper> mocked = mockStatic(HttpHelper.class)) {
            mocked.when(() -> HttpHelper.post(any(), any(), any(), any()))
                    .thenAnswer(inv -> new HttpHelper.HttpResponse(200, Map.of(), queryBody, "req", 10, 1));
            return action.get();
        }
    }

    /** 订单查单成功（TRADE_SUCCESS）应答；signed with KP （公钥模式） */
    private static byte[] queryOrderSuccess(String outTradeNo, String tradeNo, String buyerUserId) throws Exception {
        return signedResponseWith(KP.getPrivate(), "alipay_trade_query_response",
                "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"" + outTradeNo + "\","
                        + "\"trade_no\":\"" + tradeNo + "\",\"trade_status\":\"TRADE_SUCCESS\","
                        + "\"buyer_user_id\":\"" + buyerUserId + "\","
                        + "\"total_amount\":\"1.00\"}");
    }

    /** 订单查单成功（cert 模式：用 ALIPAY_CERT_KEY 签名） */
    private static byte[] certQueryOrderSuccess(String outTradeNo, String tradeNo, String buyerUserId) throws Exception {
        return signedResponseWith(ALIPAY_CERT_KEY, "alipay_trade_query_response",
                "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"" + outTradeNo + "\","
                        + "\"trade_no\":\"" + tradeNo + "\",\"trade_status\":\"TRADE_SUCCESS\","
                        + "\"buyer_user_id\":\"" + buyerUserId + "\","
                        + "\"total_amount\":\"1.00\"}");
    }

    /** 订单查单处理中（非成功）应答 */
    private static byte[] queryOrderWait(String status) throws Exception {
        return signedResponseWith(KP.getPrivate(), "alipay_trade_query_response",
                "{\"code\":\"10000\",\"msg\":\"Success\","
                        + "\"trade_status\":\"" + status + "\"}");
    }

    /** 退款查单成功（REFUND_SUCCESS）应答 */
    private static byte[] queryRefundSuccess(String outRequestNo, String tradeNo) throws Exception {
        return signedResponseWith(KP.getPrivate(), "alipay_trade_fastpay_refund_query_response",
                "{\"code\":\"10000\",\"msg\":\"Success\","
                        + "\"out_request_no\":\"" + outRequestNo + "\","
                        + "\"trade_no\":\"QTXI\","
                        + "\"refund_status\":\"REFUND_SUCCESS\"}");
    }

    /** 退款查单未确认（无 REFUND_SUCCESS）应答 */
    private static byte[] queryRefundWait(String outRequestNo) throws Exception {
        return signedResponseWith(KP.getPrivate(), "alipay_trade_fastpay_refund_query_response",
                "{\"code\":\"10000\",\"msg\":\"Success\","
                        + "\"out_request_no\":\"" + outRequestNo + "\"}");
    }

    private static byte[] signedResponse(String nodeName, String nodeJson) throws Exception {
        return signedResponseWith(KP.getPrivate(), nodeName, nodeJson);
    }

    private static byte[] signedResponseWith(java.security.PrivateKey key, String nodeName, String nodeJson) throws Exception {
        var sign = RsaKeys.sign(nodeJson, key);
        return ("{\"" + nodeName + "\":" + nodeJson + ",\"sign\":\"" + sign + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }
}
