package com.okpay.plugin.xxsfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.encodeForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseJsonMap;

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
import com.okpay.plugin.xxsfpay.util.XxsfpayConfig;
import com.okpay.plugin.xxsfpay.util.XxsfpaySign;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * XXPay 下单、查单与异步通知。
 *
 * <p>下单/查单为表单 POST；通知兼容 POST/GET。回调必须二次查单后才完成订单。</p>
 */
public class XxsfpayHandler {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter REQ_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String FORM = "application/x-www-form-urlencoded";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = XxsfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, String>();
            params.put("mchId", cfg.getMchId());
            if (!cfg.getAppId().isEmpty()) params.put("appId", cfg.getAppId());
            params.put("productId", cfg.getProductId());
            params.put("mchOrderNo", order.getTradeNo());
            params.put("amount", String.valueOf(order.getReal()));
            params.put("currency", "cny");
            params.put("notifyUrl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("returnUrl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("subject", cfg.getGoodsName());
            params.put("body", cfg.getGoodsName());
            params.put("reqTime", LocalDateTime.now(SHANGHAI).format(REQ_TIME));
            params.put("version", "1.0");
            params.put("sign", XxsfpaySign.signUpper(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/create_order",
                        encodeForm(params), FORM);
                var body = parseJsonMap(resp.bodyAsString());
                var retCode = body.get("retCode");
                if (retCode == null) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"0".equals(retCode)) {
                    return Sdk.FetchResult.of(Pages.fail(rejectMessage(body)), resp);
                }
                var payUrl = body.getOrDefault("payUrl", "");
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

    private static String rejectMessage(Map<String, String> body) {
        var msg = body.get("retMsg");
        var ret = body.getOrDefault("retCode", "");
        return "[" + ret + "]" + (msg == null || msg.isBlank() ? "下单失败" : msg);
    }

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        var body = q.body();
        var retCode = body.get("retCode");
        if (body.isEmpty() || retCode == null) {
            return Responses.wait("QUERY_ERROR", "订单查询返回缺少业务码", q.resp());
        }
        if (!"0".equals(retCode)) {
            return Responses.wait(retCode, body.getOrDefault("retMsg", "查询失败"), q.resp());
        }
        if (!isPaid(body, order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付", q.resp());
        }
        var apiNo = body.getOrDefault("payOrderId", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).buyer(body.get("channelUser"))
                .code(retCode).msg(body.get("retMsg"))
                .traced(q.resp()).build();
    }

    /** 查询结果：解析后的响应体 + HTTP 响应；瞬时失败返回空响应体。 */
    record QueryResult(Map<String, String> body, HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static QueryResult queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = XxsfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, String>();
        params.put("mchId", cfg.getMchId());
        params.put("mchOrderNo", tradeNo);
        params.put("reqTime", LocalDateTime.now(SHANGHAI).format(REQ_TIME));
        params.put("version", "1.0");
        params.put("sign", XxsfpaySign.signUpper(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/api/pay/query_order",
                    encodeForm(params), FORM);
            return new QueryResult(parseJsonMap(resp.bodyAsString()), resp);
        } catch (Exception e) {
            return new QueryResult(Map.of(), null);
        }
    }

    private static boolean isPaid(Map<String, String> body, OrderSnapshot order) {
        if (!"0".equals(body.get("retCode"))) return false;
        var status = body.getOrDefault("status", "");
        if (!"2".equals(status) && !"3".equals(status)) return false;
        if (!order.getTradeNo().equals(body.get("mchOrderNo"))) return false;
        var amount = centsOrNull(body.get("amount"));
        if (amount == null) amount = centsOrNull(body.get("income"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = XxsfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!XxsfpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        var status = params.getOrDefault("status", "");
        if (!"2".equals(status) && !"3".equals(status)) return Notify.fail("status_invalid");
        if (!order.getTradeNo().equals(params.get("mchOrderNo"))) return Notify.fail("order_mismatch");

        var amount = notifyCents(params);
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!isPaid(q.body(), order)) return Notify.fail("query_failed");

        var apiNo = firstNonBlank(q.body().get("payOrderId"), params.get("payOrderId"));
        if (apiNo.isBlank()) return Notify.fail("api_no_missing");
        try {
            Sdk.completeOrderOk(ctx, order.getTradeNo(), apiNo, params.get("channelUser"));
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

    /** 兼容旧版 income 与新版 amount；两者同时存在且不一致时拒绝。 */
    private static Long notifyCents(Map<String, String> params) {
        var income = centsOrNull(params.get("income"));
        var amount = centsOrNull(params.get("amount"));
        if (income != null && amount != null) return income.equals(amount) ? income : null;
        return income != null ? income : amount;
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
