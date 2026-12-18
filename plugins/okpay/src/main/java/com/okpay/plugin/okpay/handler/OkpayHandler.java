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

/**
 * OK支付下单、查单与支付通知。
 */
public class OkpayHandler {

    private static final String JSON = "application/json;charset=UTF-8";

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
