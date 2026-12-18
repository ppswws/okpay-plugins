package com.okpay.plugin.jczfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.encodeForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;
import static com.okpay.plugin.sdk.PaymentUtils.toCents;
import static com.okpay.plugin.sdk.PaymentUtils.toYuan;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.jczfpay.util.JczfpayConfig;
import com.okpay.plugin.jczfpay.util.JczfpaySign;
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
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 金蟾下单、查单与异步通知。
 *
 * <p>下单/查单为 GET；通知 JSON 优先、兼容表单。查单返回 {@code c_order_sn}，
 * 通知返回 {@code c_orderno}，两者不可互读。</p>
 */
public class JczfpayHandler {

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = JczfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, String>();
            params.put("mno", cfg.getMno());
            params.put("orderno", order.getTradeNo());
            params.put("amount", toYuan(order.getReal()));
            params.put("code", cfg.getCode());
            params.put("async_notify_url", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("sign", JczfpaySign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.get(ctx, cfg.getCreateUrl() + "?" + encodeForm(params));
                final Map<String, Object> root;
                try {
                    root = JczfpaySign.parseObject(resp.bodyAsString());
                } catch (Exception e) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                var code = JczfpaySign.phpText(root.get("code"));
                if (code.isBlank()) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"1".equals(code)) {
                    return Sdk.FetchResult.of(Pages.fail(rejectMessage(root)), resp);
                }
                var payUrl = JczfpaySign.phpText(asMap(root.get("data")).get("payurl"));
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

    private static String rejectMessage(Map<String, Object> root) {
        var msg = JczfpaySign.phpText(root.get("msg"));
        return msg.isBlank() ? "下单失败" : msg;
    }

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        var code = q.top().get("code");
        if (!"1".equals(code)) {
            return Responses.wait("QUERY_ERROR",
                    q.top().getOrDefault("msg", "订单查询失败"), q.resp());
        }
        if (!isPaid(q.data(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.data().getOrDefault("c_order_sn", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(code).msg(q.top().get("msg"))
                .traced(q.resp()).build();
    }

    /** 查询结果：顶层字段 + data 字段 + HTTP 响应；瞬时失败返回空结果。 */
    record QueryResult(Map<String, String> top, Map<String, String> data,
                       HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static QueryResult queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = JczfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, String>();
        params.put("mno", cfg.getMno());
        params.put("orderno", tradeNo);
        params.put("sign", JczfpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.get(ctx, cfg.getQueryUrl() + "?" + encodeForm(params));
            var root = JczfpaySign.parseObject(resp.bodyAsString());
            return new QueryResult(JczfpaySign.textMap(root),
                    JczfpaySign.textMap(asMap(root.get("data"))), resp);
        } catch (Exception e) {
            return new QueryResult(Map.of(), Map.of(), null);
        }
    }

    private static boolean isPaid(Map<String, String> data, OrderSnapshot order) {
        if (!"1".equals(data.get("status"))) return false;
        if (!order.getTradeNo().equals(data.get("orderno"))) return false;
        var amount = yuanCentsOrNull(data.get("money"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = JczfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!JczfpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!"1".equals(params.get("status"))) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("orderno"))) return Notify.fail("order_mismatch");

        var amount = yuanCentsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!isPaid(q.data(), order)) return Notify.fail("query_failed");

        var apiNo = firstNonBlank(q.data().get("c_order_sn"), params.get("c_orderno"));
        if (apiNo.isBlank()) return Notify.fail("api_no_missing");
        try {
            Sdk.completeOrderOk(ctx, order.getTradeNo(), apiNo, null);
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
                var root = JczfpaySign.parseObject(text);
                if (!root.isEmpty()) return JczfpaySign.textMap(root);
            } catch (Exception ignored) {
                // 非 JSON：回退表单
            }
            var form = parseForm(text);
            if (!form.isEmpty()) return form;
        }
        return parseForm(req.getQuery());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) return Map.of();
        var out = new LinkedHashMap<String, Object>();
        ((Map<Object, Object>) map).forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    private static Long yuanCentsOrNull(String raw) {
        try {
            return toCents(raw);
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
