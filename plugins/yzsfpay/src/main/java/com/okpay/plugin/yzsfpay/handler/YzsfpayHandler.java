package com.okpay.plugin.yzsfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;

import com.okpay.plugin.enums.BizState;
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
import com.okpay.plugin.yzsfpay.util.YzsfpayConfig;
import com.okpay.plugin.yzsfpay.util.YzsfpaySign;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 亚洲四方下单、查单与异步通知。
 *
 * <p>支付成功状态仅认 {@code state=2}；{@code state=5} 为测试冲正，不推进实收。</p>
 */
public class YzsfpayHandler {

    private static final String JSON = "application/json;charset=UTF-8";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = YzsfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, Object>();
            params.put("mchNo", cfg.getMchNo());
            params.put("mchOrderNo", order.getTradeNo());
            params.put("productId", cfg.getProductId());
            params.put("amount", order.getReal());
            params.put("clientIp", order.getIp() == null ? "" : order.getIp());
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("returnUrl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("extParam", cfg.getGoodsName());
            params.put("reqTime", System.currentTimeMillis());
            params.put("sign", YzsfpaySign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/unifiedOrder",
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
                var payUrl = parsed.data().getOrDefault("payData", "");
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
        var msg = top.get("msg");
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
            return Responses.wait("QUERY_ERROR", q.top().getOrDefault("msg", "订单查询失败"), q.resp());
        }
        if (!isPaid(q.data(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.data().getOrDefault("payOrderId", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(q.top().get("code")).msg(q.top().get("msg"))
                .traced(q.resp()).build();
    }

    /** 解析结果：顶层字段 + data 字段 + HTTP 响应。 */
    record Parsed(Map<String, String> top, Map<String, String> data,
                  HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static Parsed queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = YzsfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, Object>();
        params.put("mchNo", cfg.getMchNo());
        params.put("mchOrderNo", tradeNo);
        params.put("amount", ctx.getOrder().getReal());
        params.put("reqTime", System.currentTimeMillis());
        params.put("sign", YzsfpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/query",
                    HttpHelper.MAPPER.writeValueAsString(params), JSON);
            return parse(resp);
        } catch (Exception e) {
            return new Parsed(Map.of(), Map.of(), null);
        }
    }

    private static Parsed parse(HttpHelper.HttpResponse resp) {
        var root = YzsfpaySign.parseObject(resp.bodyAsString());
        return new Parsed(YzsfpaySign.textMap(root),
                YzsfpaySign.textMap(asMap(root.get("data"))), resp);
    }

    private static boolean isPaid(Map<String, String> data, OrderSnapshot order) {
        if (!"2".equals(data.get("state"))) return false;
        if (!order.getTradeNo().equals(data.get("mchOrderNo"))) return false;
        var amount = centsOrNull(data.get("amount"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知（application/x-www-form-urlencoded）
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = YzsfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!YzsfpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!"2".equals(params.get("state"))) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("mchOrderNo"))) return Notify.fail("order_mismatch");

        var amount = centsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!"0".equals(q.top().get("code")) || !isPaid(q.data(), order)) {
            return Notify.fail("query_failed");
        }
        var apiNo = firstNonBlank(q.data().get("payOrderId"), params.get("payOrderId"));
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
