package com.okpay.plugin.okpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.model.BizRequest;
import com.okpay.plugin.model.BizResult;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.model.NotifyResponse;
import com.okpay.plugin.model.OrderSnapshot;
import com.okpay.plugin.model.PageOutcome;
import com.okpay.plugin.okpay.util.OkpayConfig;
import com.okpay.plugin.okpay.util.OkpaySign;
import com.okpay.plugin.sdk.HttpHelper;
import com.okpay.plugin.sdk.Notify;
import com.okpay.plugin.sdk.Pages;
import com.okpay.plugin.sdk.PaymentPaths;
import com.okpay.plugin.sdk.Responses;
import com.okpay.plugin.sdk.Sdk;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * OK支付下单、查单、支付通知与退款申请/查单/通知。
 */
public class OkpayHandler {

    private static final String JSON = "application/json;charset=UTF-8";
    /** 退款申请明确业务失败码：9999 业务失败、11 参数有误、5007 风控拦截。 */
    private static final Set<String> REFUND_EXPLICIT_FAIL = Set.of("9999", "11", "5007");

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 支付下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = OkpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, Object>();
            params.put("merchantId", cfg.getMerchantId());
            params.put("productId", cfg.getProductId());
            params.put("subject", limitSubject(cfg.getGoodsName()));
            params.put("outTradeNo", order.getTradeNo());
            params.put("amount", order.getReal());
            params.put("clientIp", order.getIp() == null ? "" : order.getIp());
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("returnUrl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("reqTime", System.currentTimeMillis() / 1000);
            params.put("sign", OkpaySign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/unifiedorder",
                        HttpHelper.MAPPER.writeValueAsString(params), JSON);
                final Parsed parsed;
                try {
                    parsed = parse(resp);
                } catch (Exception e) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (parsed.top().getOrDefault("code", "").isBlank()) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"0".equals(parsed.top().get("code"))) {
                    return Sdk.FetchResult.of(Pages.fail(rejectMessage(parsed.top())), resp);
                }
                if (!verifyDataSign(parsed, cfg.getSecretKey())) {
                    return Sdk.FetchResult.of(Pages.fail("返回验签失败"), resp);
                }
                var payUrl = parsed.data().getOrDefault("payUrl", "");
                if (payUrl.isBlank()) {
                    return Sdk.FetchResult.of(Pages.fail("渠道下单成功但未返回支付地址"), resp);
                }
                return Sdk.FetchResult.of(Pages.redirect(payUrl), resp);
            } catch (IOException e) {
                return Sdk.FetchResult.of(Pages.fail(channelFailure()), Sdk.RequestStats.builder().build());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Sdk.FetchResult.of(Pages.fail(channelFailure()), Sdk.RequestStats.builder().build());
            }
        });
    }

    private static String rejectMessage(Map<String, String> top) {
        var msg = top.get("message");
        return msg == null || msg.isBlank() ? "下单失败" : msg;
    }

    // =========================================================================
    // 支付查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var cfg = OkpayConfig.from(ctx);
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        if (!"0".equals(q.top().get("code"))) {
            return Responses.wait("QUERY_ERROR", q.top().getOrDefault("message", "订单查询失败"), q.resp());
        }
        if (!verifyDataSign(q, cfg.getSecretKey())) {
            return Responses.wait("SIGN_ERROR", "返回验签失败", q.resp());
        }
        if (!isPaid(q.data(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.data().getOrDefault("tradeNo", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).buyer(q.data().get("buyer"))
                .code(q.top().get("code")).msg(q.top().get("message"))
                .traced(q.resp()).build();
    }

    /** 解析结果：顶层字段 + data 字段 + HTTP 响应。 */
    record Parsed(Map<String, String> top, Map<String, String> data,
                  HttpHelper.HttpResponse resp) {}

    /** 内部支付查单：供 query 与支付通知二次确认共用；不抛异常。 */
    static Parsed queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = OkpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("merchantId", cfg.getMerchantId());
        params.put("outTradeNo", tradeNo);
        params.put("reqTime", System.currentTimeMillis() / 1000);
        params.put("sign", OkpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/query",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            return parse(resp);
        } catch (Exception e) {
            return new Parsed(Map.of(), Map.of(), null);
        }
    }

    private static Parsed parse(HttpHelper.HttpResponse resp) {
        var root = OkpaySign.parseObject(resp.bodyAsString());
        return new Parsed(OkpaySign.textMap(root),
                OkpaySign.textMap(asMap(root.get("data"))), resp);
    }

    /** OKPay 成功响应 data.sign 为必带字段，缺失/验签失败均不可信。 */
    private static boolean verifyDataSign(Parsed parsed, String key) {
        var sig = parsed.data().get("sign");
        return sig != null && !sig.isBlank()
                && OkpaySign.verifySignature(sig, parsed.data(), key);
    }

    private static boolean isPaid(Map<String, String> data, OrderSnapshot order) {
        if (!"1".equals(data.get("status"))) return false;
        if (!order.getTradeNo().equals(data.get("outTradeNo"))) return false;
        var amount = centsOrNull(data.get("amount"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 支付通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = OkpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!OkpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!"1".equals(params.get("status"))) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("outTradeNo"))) return Notify.fail("order_mismatch");

        var amount = centsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!"0".equals(q.top().get("code")) || !verifyDataSign(q, cfg.getSecretKey())
                || !isPaid(q.data(), order)) {
            return Notify.fail("query_failed");
        }
        var apiNo = firstNonBlank(q.data().get("tradeNo"), params.get("tradeNo"));
        if (apiNo.isBlank()) return Notify.fail("api_no_missing");
        var buyer = firstNonBlank(params.get("buyer"), q.data().get("buyer"));
        try {
            Sdk.completeOrderOk(ctx, order.getTradeNo(), apiNo, buyer.isBlank() ? null : buyer);
        } catch (Exception e) {
            return Notify.fail("complete_error");
        }
        return Notify.ok("success");
    }

    /** 通知解析：JSON 优先，回退表单/query。 */
    private static Map<String, String> notifyParams(InvokeContext ctx) {
        var req = ctx.getRequest();
        if (req == null) return Map.of();
        if (req.getBody() != null && req.getBody().length > 0) {
            var text = new String(req.getBody(), StandardCharsets.UTF_8);
            try {
                var root = OkpaySign.parseObject(text);
                if (!root.isEmpty()) return OkpaySign.textMap(root);
            } catch (Exception ignored) {
                // 非 JSON：回退表单
            }
            var form = parseForm(text);
            if (!form.isEmpty()) return form;
        }
        return parseForm(req.getQuery());
    }

    // =========================================================================
    // 退款申请
    // =========================================================================

    public BizResult refundSubmit(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var refund = ctx.getRefund();
        var cfg = OkpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("merchantId", cfg.getMerchantId());
        // 源 PHP 优先用 api_trade_no（OKPay 平台单号）；缺失时回退本地订单号作为 outTradeNo。
        var apiTradeNo = order.getApiTradeNo();
        if (apiTradeNo != null && !apiTradeNo.isBlank()) {
            params.put("tradeNo", apiTradeNo);
        } else {
            params.put("outTradeNo", order.getTradeNo());
        }
        params.put("outRefundNo", refund.getRefundNo());
        params.put("amount", refund.getAmount());
        params.put("notifyUrl", PaymentPaths.refundNotify(
                cfg.getNotifyDomain(), refund.getRefundNo()));
        params.put("reqTime", System.currentTimeMillis() / 1000);
        params.put("sign", OkpaySign.sign(params, cfg.getSecretKey()));

        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/refund/apply",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            final Parsed parsed;
            try {
                parsed = parse(resp);
            } catch (Exception e) {
                return Responses.wait("REFUND_ERROR", channelFailure(resp.statusCode()), resp);
            }
            var code = parsed.top().get("code");
            if (code.isBlank()) return Responses.wait("REFUND_ERROR", "退款返回缺少业务码", resp);
            if (!"0".equals(code)) {
                var msg = parsed.top().getOrDefault("message", "退款失败");
                return REFUND_EXPLICIT_FAIL.contains(code)
                        ? Responses.fail(code, msg, resp)
                        : Responses.wait(code, msg, resp);
            }
            if (!verifyDataSign(parsed, cfg.getSecretKey())) {
                return Responses.wait("SIGN_ERROR", "返回验签失败", resp);
            }
            // 源 PHP 只读 status；单号/金额存在时按本地数据加强核对，缺失不阻塞。
            var outRefundNo = parsed.data().get("outRefundNo");
            if (outRefundNo != null && !outRefundNo.isBlank()
                    && !refund.getRefundNo().equals(outRefundNo)) {
                return Responses.wait("REFUND_ERROR", "退款单号不一致", resp);
            }
            var amountRaw = parsed.data().get("amount");
            if (amountRaw != null && !amountRaw.isBlank()) {
                var amount = centsOrNull(amountRaw);
                if (amount == null || amount != refund.getAmount()) {
                    return Responses.wait("REFUND_ERROR", "退款金额不一致", resp);
                }
            }
            var status = parsed.data().getOrDefault("status", "");
            return switch (status) {
                case "1" -> Responses.result(BizState.S_OK)
                        .apiNo(firstNonBlank(parsed.data().get("refundNo"), refund.getRefundNo()))
                        .code(code).msg(parsed.top().get("message")).traced(resp).build();
                case "-1" -> Responses.fail(status,
                        parsed.top().getOrDefault("message", "退款失败"), resp);
                default -> Responses.wait(status.isBlank() ? "REFUND_WAIT" : status,
                        parsed.top().getOrDefault("message", "退款处理中"), resp);
            };
        } catch (IOException e) {
            return Responses.wait("REFUND_ERROR", channelFailure());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Responses.wait("REFUND_ERROR", channelFailure());
        }
    }

    // =========================================================================
    // 退款查单
    // =========================================================================

    public BizResult refundQuery(InvokeContext ctx, BizRequest req) {
        var cfg = OkpayConfig.from(ctx);
        var refund = ctx.getRefund();
        var q = refundQueryRaw(ctx, refund.getRefundNo());
        if (q.resp() == null) return Responses.wait("REFUND_ERROR", "退款查询暂时失败");
        if (!"0".equals(q.top().get("code"))) {
            return Responses.wait("REFUND_ERROR",
                    q.top().getOrDefault("message", "退款查询失败"), q.resp());
        }
        if (!verifyDataSign(q, cfg.getSecretKey())) {
            return Responses.wait("SIGN_ERROR", "返回验签失败", q.resp());
        }
        var status = q.data().getOrDefault("status", "");
        var apiNo = firstNonBlank(q.data().get("apiRefundNo"), q.data().get("refundNo"));
        return switch (status) {
            case "1" -> Responses.result(BizState.S_OK)
                    .apiNo(apiNo).code(q.top().get("code"))
                    .msg(q.top().get("message")).traced(q.resp()).build();
            case "-1" -> Responses.fail(status,
                    q.top().getOrDefault("message", "退款失败"), q.resp());
            default -> Responses.wait(status.isBlank() ? "REFUND_WAIT" : status,
                    q.top().getOrDefault("message", "退款处理中"), q.resp());
        };
    }

    /** 内部退款查单：供 refundQuery 与退款通知二次确认共用；不抛异常。 */
    static Parsed refundQueryRaw(InvokeContext ctx, String refundNo) {
        var cfg = OkpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("merchantId", cfg.getMerchantId());
        params.put("outRefundNo", refundNo);
        params.put("reqTime", System.currentTimeMillis() / 1000);
        params.put("sign", OkpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/refund/query",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            return parse(resp);
        } catch (Exception e) {
            return new Parsed(Map.of(), Map.of(), null);
        }
    }

    // =========================================================================
    // 退款通知
    // =========================================================================

    public NotifyResponse refundNotify(InvokeContext ctx) {
        var refund = ctx.getRefund();
        var cfg = OkpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!OkpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!refund.getRefundNo().equals(params.get("outRefundNo"))) {
            return Notify.fail("refund_mismatch");
        }
        var orderNo = params.get("outTradeNo");
        if (orderNo != null && !orderNo.isBlank() && !refund.getTradeNo().equals(orderNo)) {
            return Notify.fail("order_mismatch");
        }
        var amount = centsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != refund.getAmount()) return Notify.fail("amount_mismatch");

        var status = params.getOrDefault("status", "");
        var apiNo = firstNonBlank(params.get("apiRefundNo"), params.get("refundNo"),
                refund.getRefundNo());
        // status=1 推进成功前，查单二次确认退款已完成；-1/其他状态通知本身即权威，不再重查。
        if ("1".equals(status)) {
            var q = refundQueryRaw(ctx, refund.getRefundNo());
            if (q.resp() == null || !"0".equals(q.top().get("code"))
                    || !verifyDataSign(q, cfg.getSecretKey())
                    || !"1".equals(q.data().get("status"))) {
                return Notify.fail("query_failed");
            }
            apiNo = firstNonBlank(q.data().get("apiRefundNo"), q.data().get("refundNo"), apiNo);
        }
        try {
            switch (status) {
                case "1" -> Sdk.completeRefundOk(ctx, refund.getRefundNo(), apiNo, null);
                case "-1" -> Sdk.completeRefundFail(ctx, refund.getRefundNo(), status, null);
                default -> Sdk.completeRefundWait(ctx, refund.getRefundNo(), apiNo, status, null);
            }
        } catch (Exception e) {
            return Notify.fail("complete_error");
        }
        return Notify.ok("success");
    }

    // =========================================================================
    // 内部
    // =========================================================================

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) return Map.of();
        var out = new LinkedHashMap<String, Object>();
        ((Map<Object, Object>) map).forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    private static Long centsOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            var value = new BigDecimal(raw.trim());
            if (value.signum() < 0 || value.stripTrailingZeros().scale() > 0) return null;
            return value.longValueExact();
        } catch (Exception e) {
            return null;
        }
    }

    private static String limitSubject(String subject) {
        if (subject == null) return "";
        return subject.codePointCount(0, subject.length()) <= 64
                ? subject : subject.substring(0, subject.offsetByCodePoints(0, 64));
    }

    private static String firstNonBlank(String... values) {
        for (var value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }
}
