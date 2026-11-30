package com.okpay.plugin.jksfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.jksfpay.util.JksfpayConfig;
import com.okpay.plugin.jksfpay.util.JksfpaySign;
import com.okpay.plugin.model.BizRequest;
import com.okpay.plugin.model.BizResult;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.model.NotifyResponse;
import com.okpay.plugin.model.OrderSnapshot;
import com.okpay.plugin.model.PageOutcome;
import com.okpay.plugin.sdk.ExpectedFailureException;
import com.okpay.plugin.sdk.HttpHelper;
import com.okpay.plugin.sdk.Notify;
import com.okpay.plugin.sdk.Pages;
import com.okpay.plugin.sdk.PaymentPaths;
import com.okpay.plugin.sdk.Responses;
import com.okpay.plugin.sdk.ResultUnknownException;
import com.okpay.plugin.sdk.Sdk;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 金科四方下单、查单与异步通知。
 */
public class JksfpayHandler {

    private static final String JSON = "application/json;charset=UTF-8";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = JksfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, Object>();
            params.put("mchId", cfg.getMchId());
            params.put("productId", parseProductId(cfg.getProductId()));
            params.put("outTradeNo", order.getTradeNo());
            params.put("amount", order.getReal());
            params.put("reqTime", System.currentTimeMillis());
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("returnUrl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("userIp", order.getIp() == null ? "" : order.getIp());
            params.put("sign", JksfpaySign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/v1/pay/unifiedOrder",
                        HttpHelper.MAPPER.writeValueAsString(params), JSON);
                final Parsed parsed;
                try {
                    parsed = parse(resp);
                } catch (Exception e) {
                    throw new ResultUnknownException(channelFailure(resp.statusCode()), resp);
                }
                if (parsed.top().get("code").isBlank()) {
                    throw new ResultUnknownException(channelFailure(resp.statusCode()), resp);
                }
                if (!"0".equals(parsed.top().get("code"))) {
                    return Sdk.FetchResult.of(Pages.fail(rejectMessage(parsed.top())), resp);
                }
                var payUrl = parsed.data().getOrDefault("payUrl", "");
                if (payUrl.isBlank()) {
                    throw new ResultUnknownException("渠道下单成功但未返回支付地址", resp);
                }
                return Sdk.FetchResult.of(Pages.redirect(payUrl), resp);
            } catch (IOException e) {
                throw new ResultUnknownException(channelFailure(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResultUnknownException(channelFailure(), e);
            }
        });
    }

    private static String rejectMessage(Map<String, String> top) {
        var msg = top.get("message");
        return msg == null || msg.isBlank() ? "下单失败" : msg;
    }

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var cfg = JksfpayConfig.from(ctx);
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        if (!"0".equals(q.top().get("code"))) {
            return Responses.wait("QUERY_ERROR", q.top().getOrDefault("message", "订单查询失败"), q.resp());
        }
        if (!isPaid(q.data(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.data().getOrDefault("tradeNo", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(q.top().get("code")).msg(q.top().get("message"))
                .traced(q.resp()).build();
    }

    /** 解析结果：顶层字段 + data 字段 + HTTP 响应。 */
    record Parsed(Map<String, String> top, Map<String, String> data,
                  HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static Parsed queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = JksfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("mchId", cfg.getMchId());
        params.put("outTradeNo", tradeNo);
        params.put("reqTime", System.currentTimeMillis());
        params.put("sign", JksfpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/v1/pay/queryOrder",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            return parse(resp);
        } catch (Exception e) {
            return new Parsed(Map.of(), Map.of(), null);
        }
    }

    private static Parsed parse(HttpHelper.HttpResponse resp) {
        var root = JksfpaySign.parseObject(resp.bodyAsString());
        return new Parsed(JksfpaySign.textMap(root),
                JksfpaySign.textMap(asMap(root.get("data"))), resp);
    }

    private static long parseProductId(String raw) {
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new ExpectedFailureException("通道类型 productId 非法[" + raw + "]");
        }
    }

    private static boolean isPaid(Map<String, String> data, OrderSnapshot order) {
        if (!"1".equals(data.get("state"))) return false;
        if (!order.getTradeNo().equals(data.get("outTradeNo"))) return false;
        var amount = centsOrNull(data.get("amount"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = JksfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty() || !JksfpaySign.verify(params, cfg.getSecretKey())) {
            return Notify.fail(params.isEmpty() ? "invalid_notify_params" : "sign_error");
        }
        if (!"1".equals(params.get("state"))) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("outTradeNo"))) return Notify.fail("order_mismatch");

        var amount = centsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!"0".equals(q.top().get("code")) || !isPaid(q.data(), order)) {
            return Notify.fail("query_failed");
        }
        var apiNo = firstNonBlank(q.data().get("tradeNo"), params.get("tradeNo"));
        if (apiNo.isBlank()) return Notify.fail("api_no_missing");
        try {
            Sdk.completeOrderOk(ctx, order.getTradeNo(), apiNo, null);
        } catch (Exception e) {
            return Notify.fail("complete_error");
        }
        return Notify.ok("SUCCESS");
    }

    /** 通知解析：JSON 优先，回退表单/query。 */
    private static Map<String, String> notifyParams(InvokeContext ctx) {
        var req = ctx.getRequest();
        if (req == null) return Map.of();
        if (req.getBody() != null && req.getBody().length > 0) {
            var text = new String(req.getBody(), StandardCharsets.UTF_8);
            try {
                var root = JksfpaySign.parseObject(text);
                if (!root.isEmpty()) return JksfpaySign.textMap(root);
            } catch (Exception ignored) {
                // 非 JSON：回退表单
            }
            var form = parseForm(text);
            if (!form.isEmpty()) return form;
        }
        return parseForm(req.getQuery());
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

    private static String firstNonBlank(String... values) {
        for (var value : values) {
            if (value != null && !value.isBlank()) return value;
        }
        return "";
    }
}
