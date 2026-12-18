package com.okpay.plugin.joinpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.toCents;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.model.*;
import com.okpay.plugin.sdk.*;
import com.okpay.plugin.joinpay.util.*;
import org.slf4j.*;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 汇聚支付异步通知处理器（支付/退款/打款）。
 *
 * <p>成功语义严格按官方文档：支付通知 r6_Status=100 才是支付成功；退款通知 ra_Status=100/101/其他；
 * 打款通知 status=205 成功、204/208/214 失败、其余处理中。验签字段表与文档签名顺序一致，
 * hmac 单独取值不参与拼接。</p>
 *
 * <p>防伪造回调入账：验签/单号/金额校验通过后，凡终态推进（支付成功/退款成功失败/打款成功失败）
 * 必须先经官方查单接口确认同一终态（{@link JoinpayQueryHandler} 共享查询）；
 * 查单异常/未确认终态 → 应答 query_failed 不推进，交渠道重发或查询轮询收敛。
 * 处理中（S_WAIT）簿记推进不查单。</p>
 */
public class JoinpayNotifyHandler {

    private static final Logger log = LoggerFactory.getLogger(JoinpayNotifyHandler.class);

    /** uniPay 支付通知（GET，验签字段序与文档一致；hmac 单独取不进表） */
    static final List<String> ORDER_NOTIFY_FIELDS = List.of(
            "r0_Version","r1_MerchantNo","r2_OrderNo","r3_Amount","r4_Cur","r5_Mp","r6_Status","r7_TrxNo",
            "r8_BankOrderNo","r9_BankTrxNo","ra_PayTime","rb_DealTime","rc_BankCode","rd_OpenId",
            "re_DiscountAmount","rh_cardType","rj_Fee","rk_FrpCode","rl_ContractId","rm_SpecialInfo","ro_SettleAmount");
    /** 退款通知（实际通知比文档「退款应答通知参数列表」多 r6/r7/r8/rd、无 re，按实际报文序验签） */
    static final List<String> REFUND_NOTIFY_FIELDS = List.of(
            "r0_Version","r1_MerchantNo","r2_OrderNo","r3_RefundOrderNo","r4_RefundAmount","r5_RefundTrxNo",
            "r6_RefundCompleteTime","r7_RefundWay","r8_ReceiveAccountNo","ra_Status","rb_Code",
            "rc_CodeMsg","rd_MarketRefAmount");
    /** 单笔代付异步通知（hmac 单独取不进表） */
    static final List<String> TRANSFER_NOTIFY_FIELDS = List.of(
            "status","errorCode","errorCodeDesc","userNo","tradeMerchantNo","merchantOrderNo","platformSerialNo",
            "receiverAccountNoEnc","receiverNameEnc","paidAmount","fee");

    // =========================================================================
    // 支付通知
    // =========================================================================

    public NotifyResponse payNotify(InvokeContext ctx) {
        var cfg = JoinpayConfig.from(ctx);
        var params = parseNotifyBody(ctx);
        if (params.isEmpty() || !JoinpaySignUtil.verify(params, ORDER_NOTIFY_FIELDS, cfg.getAppkey()))
            return Notify.fail(params.isEmpty() ? "invalid_notify_params" : "sign_error");
        var status = params.getOrDefault("r6_Status", "");
        if (!"100".equals(status))
            return Notify.fail("status=" + status);
        // 契约：notify 回调实体恒非空（PluginPageService.dispatch 无单据即 404）
        var order = ctx.getOrder();
        if (!order.getTradeNo().equals(params.get("r2_OrderNo")))
            return Notify.fail("order_mismatch");
        if (order.getReal() != toCents(params.getOrDefault("r3_Amount", "0")))
            return Notify.fail("amount_mismatch");
        try {
            // 查单确认（防伪造回调）：官方查询未确认支付成功 → 不推进，交渠道重发
            var confirmed = JoinpayQueryHandler.queryOrder(ctx);
            if (confirmed.getState() != BizState.S_OK)
                return Notify.fail("query_failed");
            Sdk.completeOrderOk(ctx, order.getTradeNo(),
                    firstNonBlank(confirmed.getApiNo(), params.get("r7_TrxNo")),
                    firstNonBlank(confirmed.getBuyer(), params.get("rd_OpenId")));
        } catch (Exception e) {
            log.debug("支付通知推进订单失败, tradeNo={}, exception={}", order.getTradeNo(), PluginLog.summary(e));
            return Notify.fail("fail");
        }
        return Notify.ok("success");
    }

    // =========================================================================
    // 退款通知
    // =========================================================================

    public NotifyResponse refundNotify(InvokeContext ctx) {
        var cfg = JoinpayConfig.from(ctx);
        var params = parseNotifyBody(ctx);
        if (params.isEmpty() || !JoinpaySignUtil.verify(params, REFUND_NOTIFY_FIELDS, cfg.getAppkey()))
            return Notify.fail(params.isEmpty() ? "invalid_notify_params" : "sign_error");
        var status = params.getOrDefault("ra_Status", "");
        var refund = ctx.getRefund();
        if (!refund.getRefundNo().equals(params.get("r3_RefundOrderNo")))
            return Notify.fail("refund_mismatch");
        if (refund.getAmount() != toCents(params.getOrDefault("r4_RefundAmount", "0")))
            return Notify.fail("amount_mismatch");
        try {
            switch (status) {
                case "100" -> {
                    // 查单确认退款成功终态（防伪造回调）；未确认 → query_failed 不推进
                    var confirmed = JoinpayQueryHandler.queryRefund(ctx);
                    if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                    Sdk.completeRefundOk(ctx, refund.getRefundNo(),
                            firstNonBlank(confirmed.getApiNo(), params.get("r5_RefundTrxNo")),
                            params.get("rc_CodeMsg"));
                }
                case "101" -> {
                    var confirmed = JoinpayQueryHandler.queryRefund(ctx);
                    if (confirmed.getState() != BizState.S_FAIL) return Notify.fail("query_failed");
                    Sdk.completeRefundFail(ctx, refund.getRefundNo(), status, params.get("rc_CodeMsg"));
                }
                default -> Sdk.completeRefundWait(ctx, refund.getRefundNo(), params.get("r5_RefundTrxNo"), status, params.get("rc_CodeMsg"));
            }
        } catch (Exception e) {
            log.debug("退款通知推进退款失败, refundNo={}, exception={}", refund.getRefundNo(), PluginLog.summary(e));
            return Notify.fail("fail");
        }
        // 终态通知（成功/失败）均已完成状态机推进，一律回 success 阻止渠道重推
        return Notify.ok("success");
    }

    // =========================================================================
    // 打款通知
    // =========================================================================

    public NotifyResponse transferNotify(InvokeContext ctx) {
        var cfg = JoinpayConfig.from(ctx);
        var params = parseNotifyBody(ctx);
        if (params.isEmpty() || !JoinpaySignUtil.verify(params, TRANSFER_NOTIFY_FIELDS, cfg.getAppkey()))
            return Notify.fail(params.isEmpty() ? "invalid_notify_params" : "sign_error");
        var status = params.getOrDefault("status", "");
        var transfer = ctx.getTransfer();
        if (!transfer.getTradeNo().equals(params.get("merchantOrderNo")))
            return Notify.fail("transfer_mismatch");
        try {
            switch (status) {
                case "205" -> {
                    // 查单确认打款成功终态（防伪造回调）；未确认 → query_failed 不推进
                    var confirmed = JoinpayQueryHandler.queryTransfer(ctx);
                    if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                    Sdk.completeTransferOk(ctx, transfer.getTradeNo(),
                            firstNonBlank(confirmed.getApiNo(), params.get("platformSerialNo")),
                            params.get("errorCodeDesc"));
                }
                case "204","208","214" -> {
                    var confirmed = JoinpayQueryHandler.queryTransfer(ctx);
                    if (confirmed.getState() != BizState.S_FAIL) return Notify.fail("query_failed");
                    Sdk.completeTransferFail(ctx, transfer.getTradeNo(),
                            params.get("errorCode"), params.get("errorCodeDesc"));
                }
                default -> Sdk.completeTransferWait(ctx, transfer.getTradeNo(),
                        params.get("platformSerialNo"), params.get("errorCode"), params.get("errorCodeDesc"));
            }
        } catch (Exception e) {
            log.debug("打款通知推进打款失败, tradeNo={}, exception={}", transfer.getTradeNo(), PluginLog.summary(e));
            return Notify.fail("fail");
        }
        // 终态通知（成功/失败）均已完成状态机推进，一律回 success 阻止渠道重推
        return Notify.ok("success");
    }

    // =========================================================================
    // 内部
    // =========================================================================

    /** 返回第一个非 null 且非空白的值；全空则返回空字符串。 */
    private static String firstNonBlank(String... values) {
        for (var v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }

    /**
     * 通知参数解析：JSON body 优先（数值保真，验签按原文拼接），失败/为空回退 query 表单
     * （支付通知为 GET 请求，参数在 query 上且需 URL 解码后验签）。
     */
    private Map<String, String> parseNotifyBody(InvokeContext ctx) {
        var req = ctx.getRequest();
        if (req == null) return Map.of();
        if (req.getBody() != null && req.getBody().length > 0) {
            var m = JoinpayUtil.parseJsonNum(new String(req.getBody(), StandardCharsets.UTF_8));
            if (!m.isEmpty()) return m;
            log.debug("通知体非 JSON, fallback 到 form 解析");
        }
        return PaymentUtils.parseForm(req.getQuery());
    }

}
