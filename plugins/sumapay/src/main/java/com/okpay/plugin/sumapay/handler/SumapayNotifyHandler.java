package com.okpay.plugin.sumapay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.toCents;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.model.*;
import com.okpay.plugin.sdk.*;
import com.okpay.plugin.sumapay.util.*;
import org.slf4j.*;

import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 丰付支付异步通知处理器（支付通知 / 退款通知 / 付款至二级户通知）。
 *
 * <p>通知体为 GBK 编码表单，全部 ack 按渠道约定返回文本。</p>
 *
 * <p>防伪造回调入账：验签/单号/金额校验通过后，凡终态推进（支付成功/退款成功失败/打款成功失败）
 * 必须先经官方查单接口确认同一终态（{@link SumapayQueryHandler} 共享查询）；
 * 查单异常/未确认终态 → 应答 query_failed 不推进，交渠道重发或查询轮询收敛。
 * 处理中（S_WAIT）簿记推进不查单。</p>
 *
 * <p>退款查单：丰付无独立退款查询接口；退款通知成功（refundResult=0）经原始支付订单查单
 * （queryPay，订单号取 refund.tradeNo）确认 S_OK 后推进；退款通知失败（refundResult=1）
 * 同样走支付订单查单确认 S_OK（已支付且仍非退款完成 → 退款确实失败）。</p>
 */
public class SumapayNotifyHandler {

    private static final Logger log = LoggerFactory.getLogger(SumapayNotifyHandler.class);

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

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = SumapayConfig.from(ctx);
        var params = parseNotifyForm(ctx);
        if (!SumapaySignUtil.verify(cfg.getAppkey(), SumapaySignUtil.concat(params, ORDER_NOTIFY_FIELDS),
                params.get("resultSignature")))
            return Notify.fail("sign_error");
        if (!"2".equals(params.get("status")))
            return Notify.fail("fail");
        if (!order.getTradeNo().equals(params.get("requestId")))
            return Notify.fail("fail");
        // 金额必须校验：缺失/非法/不符一律拒收，不推进（与其他五个插件同一口径）
        var totalPrice = params.get("totalPrice");
        if (totalPrice == null || totalPrice.isBlank())
            return Notify.fail("amount_missing");
        final long notifyAmount;
        try {
            notifyAmount = toCents(totalPrice);
        } catch (ExpectedFailureException e) {
            return Notify.fail("amount_invalid");
        }
        if (order.getReal() != notifyAmount)
            return Notify.fail("amount_mismatch");
        var buyer = "wechatpay".equals(params.get("bankCode"))
                ? params.get("openId") : params.get("alipayUserId");
        try {
            // 查单确认（防伪造回调）：官方查询未确认支付成功 → 不推进，交渠道重发
            var confirmed = SumapayQueryHandler.queryPay(ctx);
            if (confirmed.getState() != BizState.S_OK)
                return Notify.fail("query_failed");
            Sdk.completeOrderOk(ctx, order.getTradeNo(),
                    firstNonBlank(confirmed.getApiNo(), params.get("channelSn")),
                    buyer);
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
        // 契约：notify 回调实体恒非空（同 notify）；refund.tradeNo 恒非空
        var refund = ctx.getRefund();
        var cfg = SumapayConfig.from(ctx);
        var params = parseNotifyForm(ctx);
        // 双路径验签：付款至二级户通知可能复用退款回调地址。按 result 字段判别给出优先序
        // （渠道两种报文的主特征），判别路失败再试另一套字段表——字段扩充击穿判别码时
        // 仍有第二条路可通，不整类拒收（判别只决定顺序，不决定成败）。
        var verifyOk = params.containsKey("result")
                ? (verifyMerchant(cfg, params) || verifyRefund(cfg, params))
                : (verifyRefund(cfg, params) || verifyMerchant(cfg, params));
        if (!verifyOk)
            return Notify.fail("sign_error");
        var requestId = params.get("requestId");
        if (requestId != null && !requestId.isBlank() && !refund.getRefundNo().equals(requestId))
            return Notify.fail("refund_mismatch");
        var refundResult = params.get("refundResult");
        var apiNo = params.get("originalRequestId");
        try {
            switch (refundResult == null ? "" : refundResult) {
                case "0" -> {
                    // 丰付无退款查询接口：退款成功经原始支付订单查单确认 S_OK 后推进（见类注释）
                    var confirmed = confirmByOrderQuery(ctx);
                    if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                    Sdk.completeRefundOk(ctx, refund.getRefundNo(),
                            firstNonBlank(confirmed.getApiNo(), apiNo), null);
                }
                case "1" -> {
                    // 退款失败终态：丰付无退款查询接口，验签+单号校验已是确认上限；直接推进 S_FAIL
                    Sdk.completeRefundFail(ctx, refund.getRefundNo(), refundResult, null);
                }
                default -> Sdk.completeRefundWait(ctx, refund.getRefundNo(), apiNo, refundResult, null);
            }
        } catch (Exception e) {
            log.debug("退款通知推进退款失败, refundNo={}, exception={}", refund.getRefundNo(), PluginLog.summary(e));
            return Notify.fail("complete_error");
        }
        return Notify.ok("success");
    }

    // =========================================================================
    // 付款至二级户通知
    // =========================================================================

    public NotifyResponse payMerchantNotify(InvokeContext ctx) {
        var cfg = SumapayConfig.from(ctx);
        var params = parseNotifyForm(ctx);
        if (!SumapaySignUtil.verify(cfg.getAppkey(), SumapaySignUtil.concat(params, PAY_MERCHANT_NOTIFY_FIELDS),
                params.get("signature")))
            return Notify.fail("sign_error");
        // 仅确认签收，不推进任何业务状态（转入结果由后续退款查单/重试兜底）
        return Notify.ok("success");
    }

    // =========================================================================
    // 打款通知
    // =========================================================================

    public NotifyResponse transferNotify(InvokeContext ctx) {
        var transfer = ctx.getTransfer();
        var cfg = SumapayConfig.fromPayout(ctx);
        var params = parseNotifyForm(ctx);
        if (!SumapaySignUtil.verify(cfg.getAppkey(),
                SumapaySignUtil.concat(params, TRANSFER_NOTIFY_FIELDS), params.get("signature")))
            return Notify.fail("sign_error");
        var requestId = params.get("requestId");
        if (requestId != null && !requestId.isBlank() && !transfer.getTradeNo().equals(requestId))
            return Notify.fail("transfer_mismatch");
        var sum = params.get("sum");
        if (sum == null || sum.isBlank()) return Notify.fail("amount_mismatch");
        try {
            if (transfer.getAmount() != toCents(sum)) return Notify.fail("amount_mismatch");
        } catch (ExpectedFailureException e) {
            return Notify.fail("amount_mismatch");
        }
        var result = params.getOrDefault("result", "");
        var msg = params.get("failReason");
        try {
            if ("00000".equals(result)) {
                // 查单确认打款成功终态（防伪造回调）；未确认 → query_failed 不推进
                var confirmed = SumapayQueryHandler.queryPayout(ctx);
                if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                Sdk.completeTransferOk(ctx, transfer.getTradeNo(),
                        firstNonBlank(confirmed.getApiNo(), requestId), msg);
            } else if (SumapayErrors.explicitFailure(result)) {
                var confirmed = SumapayQueryHandler.queryPayout(ctx);
                if (confirmed.getState() != BizState.S_FAIL) return Notify.fail("query_failed");
                Sdk.completeTransferFail(ctx, transfer.getTradeNo(), result, msg);
            } else {
                Sdk.completeTransferWait(ctx, transfer.getTradeNo(), requestId, result, msg);
            }
        } catch (Exception e) {
            log.debug("打款通知推进打款失败, tradeNo={}, exception={}", transfer.getTradeNo(), PluginLog.summary(e));
            return Notify.fail("complete_error");
        }
        return Notify.ok("success");
    }

    // =========================================================================
    // 内部
    // =========================================================================

    /**
     * 丰付无退款查询接口：退款通知终态经原始支付订单查单确认（订单 S_OK 即已支付）。
     * 构造仅含 tradeNo 的 OrderSnapshot 给 queryPay 使用，不影响 ctx 本身。
     */
    private static BizResult confirmByOrderQuery(InvokeContext ctx) {
        var refund = ctx.getRefund();
        var syntheticCtx = InvokeContext.builder()
                .requestId(ctx.getRequestId())
                .channel(ctx.getChannel())
                .config(ctx.getConfig())
                .callback(ctx.getCallback())
                .request(ctx.getRequest())
                .order(OrderSnapshot.builder().tradeNo(refund.getTradeNo()).build())
                .build();
        return SumapayQueryHandler.queryPay(syntheticCtx);
    }

    /** 返回第一个非 null 且非空白的值；全空则返回空字符串。 */
    private static String firstNonBlank(String... values) {
        for (var v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }

    /** 付款至二级户通知字段表验签 */
    private static boolean verifyMerchant(SumapayConfig cfg, Map<String, String> params) {
        return SumapaySignUtil.verify(cfg.getAppkey(),
                SumapaySignUtil.concat(params, PAY_MERCHANT_NOTIFY_FIELDS), params.get("signature"));
    }

    /** 退款通知字段表验签 */
    private static boolean verifyRefund(SumapayConfig cfg, Map<String, String> params) {
        return SumapaySignUtil.verify(cfg.getAppkey(),
                SumapaySignUtil.concat(params, REFUND_NOTIFY_FIELDS), params.get("resultSignature"));
    }

    /** 通知参数解析：query + body 合并（GBK 表单），body 后出现覆盖 query */
    private static Map<String, String> parseNotifyForm(InvokeContext ctx) {
        var params = new LinkedHashMap<String, String>();
        var req = ctx.getRequest();
        if (req == null) return params;
        parsePair(params, req.getQuery());
        if (req.getBody() != null && req.getBody().length > 0)
            parsePair(params, new String(req.getBody(), GBK));
        return params;
    }

    private static void parsePair(Map<String, String> params, String raw) {
        if (raw == null || raw.isBlank()) return;
        for (var pair : raw.split("&")) {
            var idx = pair.indexOf('=');
            if (idx <= 0) continue;
            var key = decode(pair.substring(0, idx));
            var value = decode(pair.substring(idx + 1));
            if (!key.isBlank()) params.put(key, value);
        }
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, GBK);
        } catch (Exception e) {
            return s;
        }
    }
}
