package com.okpay.plugin.alipay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.toCents;

import tools.jackson.databind.JsonNode;
import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.model.*;
import com.okpay.plugin.sdk.*;
import com.okpay.plugin.alipay.util.AlipayConfig;
import org.slf4j.*;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 支付宝异步通知处理器。
 *
 * <p>流程：验签（RSA2）→ 校验字段 → 推进订单/退款状态机。</p>
 *
 * <p>支付订单没有”失败”终态：TRADE_CLOSED（未付款超时关闭/支付后全额退款）等非成功状态只 ack，
 * 不推进状态、不写失败结果（退款造成的关闭由退款链路推进）。退款通知只有 REFUND_SUCCESS 是成功，
 * 文档未给出明确的”退款失败”通知状态，其余一律 S_WAIT。</p>
 *
 * <p>防伪造回调入账：验签/单号/金额校验通过后，凡终态推进（支付成功/退款成功）
 * 必须先经官方查单接口确认同一终态（{@link AlipayQueryHandler} 共享查询）；
 * 查单异常/未确认终态 → 应答 query_failed 不推进，交渠道重发或查询轮询收敛。
 * 合单子单累计（updateSubOrder）以及退款处理中（S_WAIT）簿记不查单。</p>
 */
public class AlipayNotifyHandler {

    private static final Logger log = LoggerFactory.getLogger(AlipayNotifyHandler.class);

    /** 支付通知 */
    public NotifyResponse payNotify(InvokeContext ctx) {
        // 契约：notify 回调按 tradeNo 前缀路由，实体缺失不发插件（PluginPageService.dispatch），order 恒非空
        var order = ctx.getOrder();
        var cfg = AlipayConfig.from(ctx);
        var params = parseNotifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_params");

        try {
            // RSA2 验签（AlipayOpenApiClient 内置，对照官方 rsaCheckV1）
            if (!cfg.client().verifyNotify(params)) {
                log.debug("支付宝通知验签失败, tradeNo={}", order.getTradeNo());
                return Notify.fail("sign_error");
            }

            // app_id 校验
            if (!cfg.getAppId().equals(params.get("app_id"))) {
                return Notify.fail("app_mismatch");
            }

            // 商户订单号交叉校验（fail-closed）：验签通过仅证明来自支付宝，不保证回调就是这笔本地订单
            if (!order.getTradeNo().equals(params.get("out_trade_no"))) {
                return Notify.fail("order_mismatch");
            }

            // 合单支付通知（直付通 merge 协议）：merge_pay_status 判定，order_detail_results 参与 RSA2 签名
            var mergeStatus = params.get("merge_pay_status");
            if (mergeStatus != null) {
                return handleMergeNotify(ctx, order, params, mergeStatus);
            }

            var tradeStatus = params.get("trade_status");
            if (!"TRADE_SUCCESS".equals(tradeStatus) && !"TRADE_FINISHED".equals(tradeStatus)) {
                // 未支付/关闭等非成功状态：ack 不再重推，但不推进订单状态（支付订单无失败终态）
                log.debug("支付宝通知状态非成功, tradeNo={}, status={}", order.getTradeNo(), tradeStatus);
                return Notify.ok("success");
            }

            // 校验金额（fail-closed）
            var notifyAmount = params.get("total_amount");
            if (notifyAmount == null || order.getReal() != toCents(notifyAmount)) {
                return Notify.fail("amount_mismatch");
            }

            try {
                // 查单确认（防伪造回调）：官方查询未确认支付成功 → 不推进，交渠道重发
                var confirmed = AlipayQueryHandler.queryOrder(ctx, order.getTradeNo());
                if (confirmed.getState() != BizState.S_OK)
                    return Notify.fail("query_failed");
                Sdk.completeOrderOk(ctx, order.getTradeNo(),
                        firstNonBlank(confirmed.getApiNo(), params.get("trade_no")),
                        firstNonBlank(confirmed.getBuyer(), buyerIdOf(params)));
            } catch (Exception e) {
                return Notify.fail("complete_error");
            }

            return Notify.ok("success");

        } catch (Exception e) {
            if (!PluginLog.isExpected(e)) {
                log.error("支付宝通知处理失败, tradeNo={}", order.getTradeNo(), e);
            }
            return Notify.fail("notify_error");
        }
    }

    /** 退款通知 */
    public NotifyResponse refundNotify(InvokeContext ctx) {
        // 契约：notify 回调实体恒非空（同 payNotify）；refund.tradeNo 恒非空（RefundSnapshot 契约）
        var refund = ctx.getRefund();
        var cfg = AlipayConfig.from(ctx);
        var params = parseNotifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_refund_params");

        try {
            if (!cfg.client().verifyNotify(params))
                return Notify.fail("refund_sign_error");

            var refundStatus = params.get("refund_status");
            if (!"REFUND_SUCCESS".equals(refundStatus)) {
                // 只有 REFUND_SUCCESS 是成功；文档无明确的退款失败通知状态，其余 ack 不推进（查单收敛）
                log.debug("支付宝退款通知非成功, refundNo={}, status={}",
                        refund.getRefundNo(), refundStatus);
                return Notify.ok("success");
            }
            var tradeNo = refund.getTradeNo();
            List<SubOrderSnapshot> subs;
            try {
                subs = Sdk.getSubOrders(ctx, tradeNo);
            } catch (Exception e) {
                // 宿主回调失败已由宿主记录，回 FAIL 让通道重试。
                return Notify.fail("notify_error");
            }
            if (subs.isEmpty()) {
                // 单笔退款通知：查单确认 REFUND_SUCCESS 后推进终态（防伪造回调）
                try {
                    var confirmed = AlipayQueryHandler.queryRefund(ctx, refund.getRefundNo());
                    if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                    Sdk.completeRefundOk(ctx, refund.getRefundNo(),
                            firstNonBlank(confirmed.getApiNo(), params.get("trade_no")));
                } catch (Exception e) {
                    return Notify.fail("notify_error");
                }
                return Notify.ok("success");
            }
            // 合单退款通知：out_request_no = refundNo_序号 → 累计对应子单（通知重发 → 超限=已累计，幂等）
            var idx = PaymentUtils.refundIdx(params.get("out_request_no"), refund.getRefundNo());
            if (idx > 0 && idx <= subs.size()) {
                var fee = refundFeeCents(params.get("refund_fee"));
                if (fee == null) {
                    // 金额缺失/非法 → 不累计不推进，靠查单续退兜底
                    log.debug("合单退款通知金额缺失, refundNo={}, sub={}",
                            refund.getRefundNo(), subs.get(idx - 1).getSubTradeNo());
                } else {
                    try {
                        Sdk.updateSubOrder(ctx, UpdateSubOrderRequest.builder()
                                .tradeNo(tradeNo)
                                .subTradeNo(subs.get(idx - 1).getSubTradeNo())
                                .refundDelta(fee).build());
                    } catch (IllegalStateException e) {
                        // 重复累计被拒（已到额）是正常重复通知结果，不落日志。
                    } catch (Exception e) {
                        return Notify.fail("notify_error");
                    }
                }
            }
            // 全部子单退完才推进主退款单终态（部分退完保持 PENDING，靠查单续退）；
            // 全退终态同样先经退款查单确认（合单退款查单内部续退，见 AlipayQueryHandler.queryRefund）
            try {
                var after = Sdk.getSubOrders(ctx, tradeNo);
                if (after.stream().allMatch(s -> s.getRefundMoney() >= s.getMoney())) {
                    var confirmed = AlipayQueryHandler.queryRefund(ctx, refund.getRefundNo());
                    if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                    Sdk.completeRefundOk(ctx, refund.getRefundNo(),
                            firstNonBlank(confirmed.getApiNo(), params.get("trade_no")));
                }
            } catch (Exception e) {
                // 宿主回调失败已由宿主记录，回 FAIL 让通道重试。
                return Notify.fail("notify_error");
            }
        } catch (Exception e) {
            // 仅解析/校验阶段的代码缺陷写 ERROR；渠道数据问题由回调记录承载。
            if (!PluginLog.isExpected(e)) {
                log.error("支付宝退款通知处理失败, refundNo={}", refund.getRefundNo(), e);
            }
        }

        return Notify.ok("success");
    }

    /** 退款金额（元字符串）→ 分；缺失/非法 → null（不累计，防误推进，靠查单兜底） */
    private static Long refundFeeCents(String yuan) {
        if (yuan == null || yuan.isBlank()) return null;
        try {
            return PaymentUtils.toCents(yuan);
        } catch (ExpectedFailureException e) {
            return null;
        }
    }

    /**
     * 合单支付通知：merge_pay_status=='FINISHED' 才推进。
     * order_detail_results 是 JSON 数组字符串（参与 RSA2 签名，验签已通过），
     * 逐项校验与库内子单一一对应（数量一致、无重复、全 SUCCESS）；
     * 全通过 → 逐子单已付（apiTradeNo=渠道交易号）→ 主单完成。
     * 任一不符 → 应答失败拒收（宿主保持 PENDING，等重发/查单兜底）。
     */
    private NotifyResponse handleMergeNotify(InvokeContext ctx, OrderSnapshot order,
                                           Map<String, String> params, String mergeStatus) {
        if (!"FINISHED".equals(mergeStatus)) {
            log.debug("支付宝合单通知非终态, tradeNo={}, status={}", order.getTradeNo(), mergeStatus);
            return Notify.ok("success");
        }
        var subs = Sdk.getSubOrders(ctx, order.getTradeNo());
        if (subs.isEmpty()) {
            log.debug("支付宝合单通知无子单记录, tradeNo={}", order.getTradeNo());
            return Notify.fail("order_mismatch");
        }
        try {
            var results = HttpHelper.MAPPER.readTree(params.get("order_detail_results"));
            if (results == null || !results.isArray() || results.size() != subs.size())
                return Notify.fail("amount_mismatch");
            var bySubNo = new LinkedHashMap<String, JsonNode>();
            for (var r : results) {
                var no = r.path("out_trade_no").asString("");
                if (no.isEmpty() || !"SUCCESS".equals(r.path("result_code").asString(""))
                        || bySubNo.put(no, r) != null) {
                    return Notify.fail("amount_mismatch");
                }
            }
            String firstApi = null;
            for (var sub : subs) {
                var r = bySubNo.get(sub.getSubTradeNo());
                if (r == null) return Notify.fail("amount_mismatch");
                // 子单金额校验（fail-closed）：通知金额与库内子单不一致拒绝推进
                var subAmount = r.path("total_amount").asString(null);
                if (subAmount == null || sub.getMoney() != toCents(subAmount)) {
                    log.debug("支付宝合单通知子单金额不符, tradeNo={}, sub={}",
                            order.getTradeNo(), sub.getSubTradeNo());
                    return Notify.fail("amount_mismatch");
                }
                var api = r.path("trade_no").asString("");
                if (firstApi == null) firstApi = api;
                try {
                    Sdk.updateSubOrder(ctx, UpdateSubOrderRequest.builder()
                            .tradeNo(order.getTradeNo()).subTradeNo(sub.getSubTradeNo())
                            .apiTradeNo(api).status(SubOrderSnapshot.STATUS_PAID).build());
                } catch (Exception e) {
                    // 宿主回调失败已由宿主记录，回 FAIL 让通道重试。
                    return Notify.fail("notify_error");
                }
            }
            try {
                // 查单确认（防伪造合单回调）：查询未确认成功 → 拒收交渠道重发
                var confirmed = AlipayQueryHandler.queryOrder(ctx, order.getTradeNo());
                if (confirmed.getState() != BizState.S_OK) return Notify.fail("query_failed");
                Sdk.completeOrderOk(ctx, order.getTradeNo(),
                        firstNonBlank(confirmed.getApiNo(), firstApi),
                        firstNonBlank(confirmed.getBuyer(), buyerIdOf(params)));
            } catch (Exception e) {
                return Notify.fail("notify_error");
            }
            return Notify.ok("success");
        } catch (Exception e) {
            // 仅解析/校验阶段的代码缺陷写 ERROR；渠道数据问题由回调记录承载。
            if (!PluginLog.isExpected(e)) {
                log.error("支付宝合单通知解析失败, tradeNo={}", order.getTradeNo(), e);
            }
            return Notify.fail("notify_error");
        }
    }

    /** 买家标识：buyer_id（账号级 userId）缺失时回退 buyer_open_id（应用级，随新版接口返回） */
    private static String buyerIdOf(Map<String, String> params) {
        var buyer = params.get("buyer_id");
        return buyer != null && !buyer.isBlank() ? buyer : params.get("buyer_open_id");
    }

    /** 返回第一个非 null 且非空白的值；全空则返回空字符串。 */
    private static String firstNonBlank(String... values) {
        for (var v : values) if (v != null && !v.isBlank()) return v;
        return "";
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private Map<String, String> parseNotifyParams(InvokeContext ctx) {
        if (ctx.getRequest() == null || ctx.getRequest().getBody() == null)
            return Map.of();

        var body = new String(ctx.getRequest().getBody(), StandardCharsets.UTF_8);
        var params = new LinkedHashMap<String, String>();
        for (var p : body.split("&")) {
            var idx = p.indexOf("=");
            if (idx > 0) {
                params.put(
                    URLDecoder.decode(p.substring(0, idx), StandardCharsets.UTF_8),
                    URLDecoder.decode(p.substring(idx + 1), StandardCharsets.UTF_8));
            }
        }
        return params;
    }

}
