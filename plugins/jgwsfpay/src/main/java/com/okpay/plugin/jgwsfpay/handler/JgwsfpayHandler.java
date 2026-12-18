package com.okpay.plugin.jgwsfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.jgwsfpay.util.JgwsfpayConfig;
import com.okpay.plugin.jgwsfpay.util.JgwsfpaySign;
import com.okpay.plugin.model.BizRequest;
import com.okpay.plugin.model.BizResult;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.model.NotifyResponse;
import com.okpay.plugin.model.OrderSnapshot;
import com.okpay.plugin.model.PageOutcome;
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
 * 甲骨文四方下单、查单与异步通知。
 */
public class JgwsfpayHandler {

    private static final String JSON = "application/json;charset=UTF-8";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = JgwsfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, Object>();
            params.put("mchId", cfg.getMchId());
            params.put("wayCode", cfg.getWayCode());
            params.put("subject", cfg.getGoodsName());
            params.put("body", cfg.getGoodsName());
            params.put("outTradeNo", order.getTradeNo());
            params.put("amount", order.getReal());
            params.put("extParam", cfg.getGoodsName());
            params.put("clientIp", order.getIp() == null ? "" : order.getIp());
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("returnUrl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("reqTime", System.currentTimeMillis());
            params.put("sign", JgwsfpaySign.sign(params, cfg.getSecretKey()));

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
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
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
        var cfg = JgwsfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("mchId", cfg.getMchId());
        params.put("outTradeNo", tradeNo);
        params.put("reqTime", System.currentTimeMillis());
        params.put("sign", JgwsfpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/query",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            return parse(resp);
        } catch (Exception e) {
            return new Parsed(Map.of(), Map.of(), null);
        }
    }

    private static Parsed parse(HttpHelper.HttpResponse resp) {
        var root = JgwsfpaySign.parseObject(resp.bodyAsString());
        return new Parsed(JgwsfpaySign.textMap(root),
                JgwsfpaySign.textMap(asMap(root.get("data"))), resp);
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
        var cfg = JgwsfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!JgwsfpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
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
                var root = JgwsfpaySign.parseObject(text);
                if (!root.isEmpty()) return JgwsfpaySign.textMap(root);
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
