package com.okpay.plugin.ezfpay1.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.encodeForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;
import static com.okpay.plugin.sdk.PaymentUtils.toCents;
import static com.okpay.plugin.sdk.PaymentUtils.toYuan;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.ezfpay1.util.Ezfpay1Config;
import com.okpay.plugin.ezfpay1.util.Ezfpay1Sign;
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
 * 易支付1 下单、查单与异步通知。
 */
public class Ezfpay1Handler {

    private static final String FORM = "application/x-www-form-urlencoded";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = Ezfpay1Config.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, String>();
            params.put("mid", cfg.getMid());
            params.put("merOrderTid", order.getTradeNo());
            params.put("money", toYuan(order.getReal()));
            params.put("channelCode", cfg.getChannelCode());
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("returnUrl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("sign", Ezfpay1Sign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx,
                        cfg.getApiUrl() + "/api/services/app/Api_PayOrder/CreateOrderPay",
                        encodeForm(params), FORM);
                final Map<String, Object> root;
                try {
                    root = Ezfpay1Sign.parseObject(resp.bodyAsString());
                } catch (Exception e) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                var status = Ezfpay1Sign.phpText(root.get("status"));
                if (status.isBlank()) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"0".equals(status)) {
                    var msg = Ezfpay1Sign.phpText(root.get("errMsg"));
                    return Sdk.FetchResult.of(Pages.fail(msg.isBlank() ? "下单失败" : msg), resp);
                }
                var payUrl = Ezfpay1Sign.phpText(asMap(root.get("result")).get("payUrl"));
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

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        if (!"0".equals(q.top().get("status"))) {
            return Responses.wait("QUERY_ERROR", q.top().getOrDefault("errMsg", "订单查询失败"), q.resp());
        }
        if (!isPaid(q.result(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.result().getOrDefault("tid", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(q.top().get("status"))
                .traced(q.resp()).build();
    }

    /** 查询结果：顶层字段 + result 字段 + HTTP 响应；瞬时失败返回空结果。 */
    record QueryResult(Map<String, String> top, Map<String, String> result,
                       HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static QueryResult queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = Ezfpay1Config.from(ctx);
        var params = new LinkedHashMap<String, String>();
        params.put("mid", cfg.getMid());
        params.put("merOrderTid", tradeNo);
        params.put("sign", Ezfpay1Sign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx,
                    cfg.getApiUrl() + "/api/services/app/Api_PayOrder/QueryPayOrder",
                    encodeForm(params), FORM);
            var root = Ezfpay1Sign.parseObject(resp.bodyAsString());
            return new QueryResult(Ezfpay1Sign.textMap(root),
                    Ezfpay1Sign.textMap(asMap(root.get("result"))), resp);
        } catch (Exception e) {
            return new QueryResult(Map.of(), Map.of(), null);
        }
    }

    private static boolean isPaid(Map<String, String> result, OrderSnapshot order) {
        if (!"1".equals(result.get("payOrderStatus"))) return false;
        if (!order.getTradeNo().equals(result.get("merOrderTid"))) return false;
        var amount = yuanCentsOrNull(result.get("money"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = Ezfpay1Config.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!Ezfpay1Sign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!"1".equals(params.get("status"))) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("merOrderTid"))) return Notify.fail("order_mismatch");

        var amount = yuanCentsOrNull(params.get("money"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!isPaid(q.result(), order)) return Notify.fail("query_failed");

        var apiNo = firstNonBlank(q.result().get("tid"), params.get("tid"));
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
                var root = Ezfpay1Sign.parseObject(text);
                if (!root.isEmpty()) return Ezfpay1Sign.textMap(root);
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
