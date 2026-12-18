package com.okpay.plugin.bbasfpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.channelFailure;
import static com.okpay.plugin.sdk.PaymentUtils.encodeForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseForm;
import static com.okpay.plugin.sdk.PaymentUtils.parseJsonMap;
import static com.okpay.plugin.sdk.PaymentUtils.toCents;
import static com.okpay.plugin.sdk.PaymentUtils.toYuan;

import com.okpay.plugin.bbasfpay.util.BbasfpayConfig;
import com.okpay.plugin.bbasfpay.util.BbasfpaySign;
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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * BBA 四方下单、查单与异步通知。
 */
public class BbasfpayHandler {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter APPLY_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String FORM = "application/x-www-form-urlencoded";

    public PageOutcome alipay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome wxpay(InvokeContext ctx) { return create(ctx); }
    public PageOutcome bank(InvokeContext ctx) { return create(ctx); }

    // =========================================================================
    // 下单
    // =========================================================================

    private PageOutcome create(InvokeContext ctx) {
        var cfg = BbasfpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            var order = ctx.getOrder();
            var params = new LinkedHashMap<String, String>();
            params.put("pay_memberid", cfg.getMemberId());
            params.put("pay_bankcode", cfg.getBankCode());
            params.put("pay_notifyurl", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
            params.put("pay_callbackurl", PaymentPaths.result(cfg.getSiteDomain(), order.getTradeNo()));
            params.put("pay_orderid", order.getTradeNo());
            params.put("pay_amount", toYuan(order.getReal()));
            params.put("pay_productname", cfg.getGoodsName());
            params.put("pay_applydate", LocalDateTime.now(SHANGHAI).format(APPLY_DATE));
            params.put("pay_ip", order.getIp() == null ? "" : order.getIp());
            params.put("pay_md5sign", BbasfpaySign.sign(params, cfg.getSecretKey()));

            try {
                var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/Pay_Index.html",
                        encodeForm(params), FORM);
                var body = parseJsonMap(resp.bodyAsString());
                var status = body.get("status");
                if (status == null) {
                    return Sdk.FetchResult.of(Pages.fail(channelFailure(resp.statusCode())), resp);
                }
                if (!"1".equals(status)) {
                    return Sdk.FetchResult.of(Pages.fail(rejectMessage(body)), resp);
                }
                var payUrl = firstNonBlank(body.get("h5_url"), body.get("pay_url"));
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
        var msg = body.get("msg");
        return msg == null || msg.isBlank() ? "下单失败" : msg;
    }

    // =========================================================================
    // 查单
    // =========================================================================

    public BizResult query(InvokeContext ctx, BizRequest req) {
        var order = ctx.getOrder();
        var q = queryRaw(ctx, order.getTradeNo());
        if (q.resp() == null) return Responses.wait("QUERY_ERROR", "订单查询暂时失败");
        var body = q.body();
        if (!queryPaid(body, order)) {
            return Responses.wait("QUERY_PENDING", "订单未支付或查询失败", q.resp());
        }
        var apiNo = body.getOrDefault("transaction_id", "");
        if (apiNo.isBlank()) {
            return Responses.wait("QUERY_ERROR", "订单查询未返回渠道单号", q.resp());
        }
        return Responses.result(BizState.S_OK)
                .apiNo(apiNo).code(body.get("returncode")).msg(body.get("trade_state"))
                .traced(q.resp()).build();
    }

    /** 查询结果：解析后的响应体 + HTTP 响应；瞬时失败返回空响应体。 */
    record QueryResult(Map<String, String> body, HttpHelper.HttpResponse resp) {}

    /** 内部查单：供 query 与通知二次确认共用；不抛异常。 */
    static QueryResult queryRaw(InvokeContext ctx, String tradeNo) {
        var cfg = BbasfpayConfig.from(ctx);
        var params = new LinkedHashMap<String, String>();
        params.put("pay_memberid", cfg.getMemberId());
        params.put("pay_orderid", tradeNo);
        params.put("pay_md5sign", BbasfpaySign.sign(params, cfg.getSecretKey()));
        try {
            var resp = HttpHelper.post(ctx, cfg.getApiUrl() + "/Pay_Trade_query.html",
                    encodeForm(params), FORM);
            return new QueryResult(parseJsonMap(resp.bodyAsString()), resp);
        } catch (Exception e) {
            return new QueryResult(Map.of(), null);
        }
    }

    private static boolean queryPaid(Map<String, String> body, OrderSnapshot order) {
        if (!"00".equals(body.get("returncode"))) return false;
        if (!"SUCCESS".equalsIgnoreCase(body.getOrDefault("trade_state", ""))) return false;
        if (!order.getTradeNo().equals(body.get("orderid"))) return false;
        var amount = yuanCentsOrNull(body.get("amount"));
        return amount != null && amount == order.getReal();
    }

    // =========================================================================
    // 异步通知
    // =========================================================================

    public NotifyResponse notify(InvokeContext ctx) {
        var order = ctx.getOrder();
        var cfg = BbasfpayConfig.from(ctx);
        var params = notifyParams(ctx);
        if (params.isEmpty()) return Notify.fail("invalid_notify_params");
        if (!BbasfpaySign.verify(params, cfg.getSecretKey())) return Notify.fail("sign_error");
        if (!"00".equals(params.get("returncode"))) return Notify.fail("FAIL");
        if (!order.getTradeNo().equals(params.get("orderid"))) return Notify.fail("order_mismatch");

        var amount = yuanCentsOrNull(params.get("amount"));
        if (amount == null) return Notify.fail("amount_invalid");
        if (amount != order.getReal()) return Notify.fail("amount_mismatch");

        var q = queryRaw(ctx, order.getTradeNo());
        if (!queryPaid(q.body(), order)) return Notify.fail("query_failed");

        var apiNo = firstNonBlank(q.body().get("transaction_id"), params.get("transaction_id"));
        if (apiNo.isBlank()) return Notify.fail("api_no_missing");
        try {
            Sdk.completeOrderOk(ctx, order.getTradeNo(), apiNo, params.get("channelUser"));
        } catch (Exception e) {
            return Notify.fail("complete_error");
        }
        return Notify.ok("OK");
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
