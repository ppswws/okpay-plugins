package com.okpay.plugin.ezfpay2.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.encodeForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;
import static com.okpay.plugin.sdk.PaymentUtils.toCents;
import static com.okpay.plugin.sdk.PaymentUtils.toYuan;

import com.okpay.plugin.enums.BizState;
import com.okpay.plugin.ezfpay2.util.Ezfpay2Config;
import com.okpay.plugin.ezfpay2.util.Ezfpay2Sign;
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
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 易支付2 下单、查单与异步通知。
 */
public class Ezfpay2Handler {

    private static final String FORM = "application/x-www-form-urlencoded";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = Ezfpay2Config.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, String>();
            params.put("pid", cfg.getPid());
            params.put("type", cfg.getGatewayCode());
            params.put("out_trade_no", order.getTradeNo());
            params.put("notify_url", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("return_url", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("name", cfg.getGoodsName());
            params.put("money", toYuan(order.getReal()));
            params.put("sign", Ezfpay2Sign.sign(params, cfg.getSecretKey()));
            params.put("sign_type", "MD5");

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/submit",
                        encodeForm(params), FORM);
                final Map<String, Object> root;
                try {
                    root = parseObject(resp.bodyAsString());
                } catch (Exception e) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                var code = text(root.get("code"));
                if (code.isBlank()) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"200".equals(code)) {
                    return Sdk.FetchResult.of(Pages.fail(rejectMessage(root)), resp);
                }
                var payUrl = payUrlOf(root.get("data"));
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

    /** data 兼容文档的字符串 URL 与源码实际的对象 {@code {url}}。 */
    private static String payUrlOf(Object data) {
        if (data instanceof String url) return url.trim();
        if (data instanceof Map<?, ?> map) {
            var url = map.get("url");
            return url == null ? "" : String.valueOf(url).trim();
        }
        return "";
    }

    private static String rejectMessage(Map<String, Object> root) {
        var msg = text(root.get("message"));
        if (msg.isBlank()) msg = text(root.get("msg"));
        return msg.isBlank() ? "下单失败" : msg;
    }

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        if (!"200".equals(q.top().get("code"))) {
            return Responses.wait("QUERY_ERROR", q.top().getOrDefault("message", "订单查询失败"), q.resp());
        }
        if (!isPaid(q.data(), order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = q.data().getOrDefault("trade_no", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(q.top().get("code"))
                .traced(q.resp()).build();
    }

    /** 查询结果：顶层字段 + data 字段 + HTTP 响应；瞬时失败返回空结果。 */
    record QueryResult(Map<String, String> top, Map<String, String> data,
                       HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static QueryResult queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = Ezfpay2Config.from(ctx);
        var params = new LinkedHashMap<String, String>();
        params.put("pid", cfg.getPid());
        params.put("key", cfg.getSecretKey());
        params.put("out_trade_no", tradeNo);
        try {
            var resp = HttpHelper.get(ctx, cfg.getApiUrl() + "/queryOrder?" + encodeForm(params));
            var root = parseObject(resp.bodyAsString());
            return new QueryResult(textMap(root), textMap(asMap(root.get("data"))), resp);
        } catch (Exception e) {
            return new QueryResult(Map.of(), Map.of(), null);
        }
    }

    private static boolean isPaid(Map<String, String> data, OrderSnapshot order) {
        if (!"1".equals(data.get("status"))) return false;
        if (!order.getTradeNo().equals(data.get("out_trade_no"))) return false;
        // 源 PHP 的二次确认只校验状态与单号；money 缺失时放行，存在时按订单金额核对。
        var raw = data.get("money");
        if (raw == null || raw.isBlank()) return true;
        var amount = yuanCentsOrNull(raw);
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = Ezfpay2Config.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!Ezfpay2Sign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        var accessId = params.get("access_id");
        if (accessId != null && !accessId.isBlank() && !accessId.equals(cfg.getPid())) {
            return Notify.fail("merchant_mismatch");
        }
        if (!order.getTradeNo().equals(params.get("out_trade_no"))) {
            return Notify.fail("order_mismatch");
        }
        var amount = yuanCentsOrNull(params.get("money"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!isPaid(q.data(), order)) return Notify.fail("query_failed");

        var apiNo = firstNonBlank(params.get("order_number"), q.data().get("trade_no"));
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
    private static Map<String, Object> parseObject(String json) {
        if (json == null || json.isBlank()) throw new ExpectedFailureException("空 JSON");
        try {
            return (Map<String, Object>) HttpHelper.MAPPER.readValue(json, Map.class);
        } catch (Exception e) {
            throw new ExpectedFailureException("JSON 解析失败", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        if (!(value instanceof Map<?, ?> map)) return Map.of();
        var out = new LinkedHashMap<String, Object>();
        ((Map<Object, Object>) map).forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }

    private static Map<String, String> textMap(Map<String, Object> raw) {
        var map = new LinkedHashMap<String, String>();
        if (raw != null) raw.forEach((k, v) -> map.put(k, text(v)));
        return map;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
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
