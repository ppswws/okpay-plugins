package com.okpay.plugin.hasfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;
import static com.okpay.plugin.sdk.PaymentUtils.toYuan;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.hasfpay.util.HasfpayConfig;
import com.okpay.plugin.hasfpay.util.HasfpaySign;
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
 * HA四方下单、查单与异步通知。
 */
public class HasfpayHandler {

    private static final String JSON = "application/json;charset=UTF-8";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx, "alipay"); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx, "wxpay"); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx, "bank"); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx, String payType) {
        var cfg = HasfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, Object>();
            params.put("outTradeId", order.getTradeNo());
            params.put("amount", toYuan(order.getReal()));
            params.put("productCode", cfg.getProductCode());
            params.put("merchantId", cfg.getMerchantId());
            putIfPresent(params, "ip", order.getIp());
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("sign", HasfpaySign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/order/create",
                        HttpHelper.MAPPER.writeValueAsString(params), JSON);
                final Parsed parsed;
                try {
                    parsed = parse(resp);
                } catch (Exception e) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                var code = parsed.top().getOrDefault("code", "");
                if (code.isBlank()) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"200".equals(code)) {
                    return Sdk.FetchResult.of(Pages.fail(messageOr(parsed.top(), "下单失败")), resp);
                }
                var payUrl = parsed.data().getOrDefault("payUrl", "");
                if (!payUrl.isBlank()) {
                    return Sdk.FetchResult.of(Pages.redirect(payUrl), resp);
                }
                var qrcodeUrl = parsed.data().getOrDefault("qrcodeUrl", "");
                if (!qrcodeUrl.isBlank()) {
                    return Sdk.FetchResult.of(Pages.page(payType + "_qrcode", qrcodeUrl), resp);
                }
                return Sdk.FetchResult.of(Pages.fail("渠道下单成功但未返回支付地址"), resp);
            } catch (IOException e) {
                return Sdk.FetchResult.of(Pages.fail(channelFailure()), Sdk.RequestStats.builder().build());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Sdk.FetchResult.of(Pages.fail(channelFailure()), Sdk.RequestStats.builder().build());
            }
        });
    }

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        if (!"200".equals(q.top().get("code"))) {
            return Responses.wait("QUERY_ERROR", messageOr(q.top(), "订单查询失败"), q.resp());
        }
        if (!isPaid(q.data(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.data().getOrDefault("orderId", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(q.top().get("code")).msg(messageOr(q.top(), null))
                .traced(q.resp()).build();
    }

    /** 解析结果：顶层字段 + data 字段 + HTTP 响应。 */
    record Parsed(Map<String, String> top, Map<String, String> data,
                  HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static Parsed queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = HasfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("outTradeId", tradeNo);
        params.put("merchantId", cfg.getMerchantId());
        params.put("sign", HasfpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/order/search",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            return parse(resp);
        } catch (Exception e) {
            return new Parsed(Map.of(), Map.of(), null);
        }
    }

    private static Parsed parse(HttpHelper.HttpResponse resp) {
        var root = HasfpaySign.parseObject(resp.bodyAsString());
        return new Parsed(HasfpaySign.textMap(root),
                HasfpaySign.textMap(asMap(root.get("data"))), resp);
    }

    private static boolean isPaid(Map<String, String> data, OrderSnapshot order) {
        if (!"1".equals(data.get("orderStatus"))) return false;
        var outTradeId = data.get("outTradeId");
        if (outTradeId != null && !outTradeId.isBlank() && !order.getTradeNo().equals(outTradeId)) return false;
        var amountRaw = data.get("amount");
        if (amountRaw == null || amountRaw.isBlank()) return false;
        var amount = yuanToCentsOrNull(amountRaw);
        return amount != null && amount == order.getReal();
    }

    private static String messageOr(Map<String, String> top, String fallback) {
        var msg = top.get("message");
        if (msg == null || msg.isBlank()) msg = top.get("msg");
        return msg == null || msg.isBlank() ? fallback : msg;
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = HasfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!HasfpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!"1".equals(params.get("orderStatus"))) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("outTradeId"))) return Notify.fail("order_mismatch");

        var amount = yuanToCentsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!"200".equals(q.top().get("code")) || !isPaid(q.data(), order)) {
            return Notify.fail("query_failed");
        }
        var apiNo = firstNonBlank(q.data().get("orderId"), params.get("orderId"));
        if (apiNo.isBlank()) return Notify.fail("api_no_missing");
        try {
            Sdk.completeOrderOk(ctx, order.getTradeNo(), apiNo, null);
        } catch (Exception e) {
            return Notify.fail("complete_error");
        }
        return Notify.ok("success");
    }

    private static Map<String, String> notifyParams(InvokeContext ctx) {
        var req = ctx.getRequest();
        if (req == null) return Map.of();
        if (req.getBody() != null && req.getBody().length > 0) {
            var body = parseForm(new String(req.getBody(), StandardCharsets.UTF_8));
            if (!body.isEmpty()) return body;
        }
        return parseForm(req.getQuery());
    }

    // =========================================================================
    // 内部
    // =========================================================================

    private static void putIfPresent(Map<String, Object> params, String key, String value) {
        if (value != null && !value.isBlank()) params.put(key, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) return Map.of();
        var out = new LinkedHashMap<String, Object>();
        ((Map<Object, Object>) map).forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    private static Long yuanToCentsOrNull(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            var value = new BigDecimal(raw.trim());
            if (value.signum() < 0) return null;
            var stripped = value.stripTrailingZeros();
            if (stripped.scale() > 2) return null;
            return stripped.movePointRight(2).longValueExact();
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
