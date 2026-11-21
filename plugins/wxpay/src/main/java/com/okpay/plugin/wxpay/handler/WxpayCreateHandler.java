package com.okpay.plugin.wxpay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.*;

import com.okpay.plugin.model.*;
import com.okpay.plugin.sdk.*;
import com.okpay.plugin.wxpay.util.WxpayConfig;
import com.okpay.plugin.wxpay.util.WxpayModeResolver;
import org.slf4j.*;

import java.io.*;
import java.util.*;

/**
 * 微信支付下单处理器（APIv3-only，零第三方 SDK，走 WechatPayV3Client）。
 *
 * <p>渠道请求前先判定本地页面（扫码中转页 / 公众号 OAuth 跳转 / 小程序 scheme）；
 * 收银台由 SDK 基类在 ext 为空时重走建单入口，因此本地页与后续渠道请求只此一条路径。</p>
 */
public class WxpayCreateHandler {

    private static final Logger log = LoggerFactory.getLogger(WxpayCreateHandler.class);

    public PageOutcome wxpay(InvokeContext ctx) {
        var mode = resolveMode(ctx);
        if (mode == null) throw new ExpectedFailureException("当前通道未开启微信支付方式");
        return switch (mode) {
            case QRCODE -> lockCreate(ctx, Native);
            case H5     -> lockCreate(ctx, H5);
            case APP    -> lockCreate(ctx, App);
            case MP     -> handleWxMp(ctx);
            case MINI   -> handleWxMini(ctx);
        };
    }

    /** 按 UA + 已开启方式 + 公众号/小程序绑定解析支付模式。 */
    private static WxpayModeResolver.Mode resolveMode(InvokeContext ctx) {
        var cfg = WxpayConfig.from(ctx);
        var ua = ctx.getRequest() != null ? ctx.getRequest().getUa() : null;
        return WxpayModeResolver.resolve(ua, cfg.modeSet(), cfg.mpAppId() != null, cfg.miniAppId() != null);
    }

    // =========================================================================
    // 支付模式（APIv3）
    // =========================================================================

    @FunctionalInterface
    private interface Mode { Sdk.FetchResult execute(InvokeContext ctx, WxpayConfig cfg, OrderSnapshot order) throws Exception; }

    /** 支付形态（单笔/合单共用分发） */
    private enum Kind { NATIVE, H5, APP, JSAPI }

    /** 组装下单公共字段（服务商模式用 sp_appid/sp_mchid/sub_mchid 结构） */
    private static Map<String, Object> buildBase(WxpayConfig cfg, OrderSnapshot order) {
        if (order.getReal() <= 0) throw new ExpectedFailureException("订单金额无效");
        var base = new LinkedHashMap<String, Object>();
        base.put("out_trade_no", order.getTradeNo());
        base.put("description", cfg.getGoodsName());
        base.put("notify_url", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
        var amount = new LinkedHashMap<String, Object>();
        amount.put("total", Math.toIntExact(order.getReal()));
        amount.put("currency", "CNY");
        base.put("amount", amount);
        if (cfg.isServiceProvider()) {
            base.put("sp_appid", cfg.genericAppId());
            base.put("sp_mchid", cfg.getMchId());
            base.put("sub_mchid", cfg.getSubMchId());
        } else {
            base.put("appid", cfg.genericAppId());
            base.put("mchid", cfg.getMchId());
        }
        return base;
    }

    /** 场景信息（单笔）：四种形态统一带买家 IP payer_client_ip（下单时记录的订单买家 IP）；H5 额外带 h5_info.type=Wap。 */
    private static void putSceneInfo(Map<String, Object> body, Kind kind, OrderSnapshot order) {
        var scene = new LinkedHashMap<String, Object>();
        scene.put("payer_client_ip", order.getIp());
        if (kind == Kind.H5) scene.put("h5_info", Map.of("type", "Wap"));
        body.put("scene_info", scene);
    }

    /** 合单场景信息：仅 H5 形态带 scene_info（其余形态官方请求体无此字段）；payer_client_ip 必填，device_id 为终端标识。 */
    private static void putCombineSceneInfo(Map<String, Object> body, Kind kind, OrderSnapshot order) {
        if (kind != Kind.H5) return;
        var scene = new LinkedHashMap<String, Object>();
        scene.put("payer_client_ip", order.getIp());
        scene.put("h5_info", Map.of("type", "Wap"));
        scene.put("device_id", "10001");
        body.put("scene_info", scene);
    }

    /** 扫码支付 → 二维码 URL（达阈值自动合单拆单） */
    private static final Mode Native = (ctx, cfg, order) ->
            executeWithCombine(ctx, cfg, order, Kind.NATIVE, null, null);

    /** H5 支付 → 跳转 URL（附加 redirect_url；达阈值自动合单拆单） */
    private static final Mode H5 = (ctx, cfg, order) ->
            executeWithCombine(ctx, cfg, order, Kind.H5, null, null);

    /** APP 支付 → weixin:// 调起协议 URL（渲染 wxpay_h5 页，服务端算 sign；达阈值自动合单拆单） */
    private static final Mode App = (ctx, cfg, order) ->
            executeWithCombine(ctx, cfg, order, Kind.APP, null, null);

    /** 微信合单拆单：起拆 3 单；笔数上限分模式——服务商合单 1-50 笔，直连合单 2-10 笔（官方下单一律不得超） */
    private static final int MIN_COMBINE_SUBS = 3;
    private static final int MAX_COMBINE_SUBS_SP = 50;
    private static final int MAX_COMBINE_SUBS_DIRECT = 10;

    /** 拆单判定：通道开关开启 + 全局金额达阈值 → 子单金额列表，否则空（单笔路径） */
    private static List<Long> combinePlan(InvokeContext ctx, WxpayConfig cfg, OrderSnapshot order) {
        if (!cfg.combineOpen()) return List.of();
        var c = ctx.getConfig();
        return CombinePlanner.split(order.getReal(),
                c == null ? 0 : c.getCombineWxpayMinMoneyCents(),
                c == null ? 0 : c.getCombineWxpaySubMoneyCents(),
                MIN_COMBINE_SUBS, cfg.isServiceProvider() ? MAX_COMBINE_SUBS_SP : MAX_COMBINE_SUBS_DIRECT);
    }

    /** 单笔或合单分发（fetch 内执行；合单仅在渠道成功后才落库子单） */
    private static Sdk.FetchResult executeWithCombine(InvokeContext ctx, WxpayConfig cfg, OrderSnapshot order,
                                                      Kind kind, String appId, String openid) throws Exception {
        var plan = combinePlan(ctx, cfg, order);
        if (plan.isEmpty()) return singleExecute(kind, ctx, cfg, order, appId, openid);
        return combineExecute(kind, ctx, cfg, order, plan, appId, openid);
    }

    /** 单笔下单 */
    private static Sdk.FetchResult singleExecute(Kind kind, InvokeContext ctx, WxpayConfig cfg,
                                                 OrderSnapshot order, String appId, String openid) throws Exception {
        var body = buildBase(cfg, order);
        putSceneInfo(body, kind, order);
        if (kind == Kind.JSAPI) {
            if (appId == null || appId.isBlank()) throw new ExpectedFailureException("JSAPI 缺少支付 appid");
            if (openid == null || openid.isBlank()) throw new ExpectedFailureException("JSAPI 缺少 openid");
            // openid 必须与支付 appid 同源：服务商走 sp_openid（绑定公众号默认按服务商应用口径），直连走 openid。
            // appid 一律用 OAuth 来源公众号/小程序（appId），不能用 genericAppId 兜底（可能与 openid 不同源）。
            body.put(cfg.isServiceProvider() ? "sp_appid" : "appid", appId);
            body.put("payer", cfg.isServiceProvider() ? Map.of("sp_openid", openid) : Map.of("openid", openid));
        } else if (kind == Kind.APP) {
            // APP 支付 appid 恒取开放平台移动应用，不参与公众号/小程序兜底（类型不匹配微信必拒）
            appId = requireAppPayAppId(cfg);
            body.put(cfg.isServiceProvider() ? "sp_appid" : "appid", appId);
        }
        var resp = cfg.client().post(singlePath(kind, cfg), HttpHelper.MAPPER.valueToTree(body), ctx);
        if (kind == Kind.NATIVE) {
            var codeUrl = resp.body().path("code_url").asString(null);
            if (codeUrl == null || codeUrl.isBlank())
                return Sdk.FetchResult.of(Pages.fail("下单未返回 code_url"), resp);
            return Sdk.FetchResult.of(Pages.page("wxpay_qrcode", codeUrl), resp);
        }
        if (kind == Kind.H5) {
            var url = resp.body().path("h5_url").asString(null);
            if (url == null || url.isBlank())
                return Sdk.FetchResult.of(Pages.fail("H5 下单未返回 h5_url"), resp);
            url += "&redirect_url=" + urlEncode(resultPageUrl(cfg, ctx));
            return Sdk.FetchResult.of(Pages.redirect(url), resp);
        }
        return appJsapiResult(kind, cfg, resp, appId);
    }

    /** 下单端点：服务商走 partner 端点（/v3/pay/partner/transactions/*），直连走直连端点 */
    private static String singlePath(Kind kind, WxpayConfig cfg) {
        var base = cfg.isServiceProvider()
                ? "/v3/pay/partner/transactions/"
                : "/v3/pay/transactions/";
        return base + switch (kind) {
            case NATIVE -> "native";
            case H5 -> "h5";
            case APP -> "app";
            case JSAPI -> "jsapi";
        };
    }

    /** APP 支付 appid：开放平台移动应用（无绑定槽位），缺失即报错，不参与公众号/小程序兜底。 */
    private static String requireAppPayAppId(WxpayConfig cfg) {
        var appId = cfg.appPayAppId();
        if (appId == null) throw new ExpectedFailureException("APP支付缺少开放平台移动应用 appid");
        return appId;
    }

    /** 合单下单（v3/combine-transactions/*）：顶层 combine_* 字段 + sub_orders[]，子单号确定性生成 */
    private static Sdk.FetchResult combineExecute(Kind kind, InvokeContext ctx, WxpayConfig cfg,
                                                  OrderSnapshot order, List<Long> plan,
                                                  String appId, String openid) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("combine_appid", cfg.genericAppId());
        body.put("combine_mchid", cfg.getMchId());
        body.put("combine_out_trade_no", order.getTradeNo());
        body.put("notify_url", PaymentPaths.notify(cfg.getNotifyDomain(), order.getTradeNo()));
        var subOrders = new ArrayList<Map<String, Object>>(plan.size());
        for (int i = 0; i < plan.size(); i++) {
            var sub = new LinkedHashMap<String, Object>();
            sub.put("out_trade_no", Sdk.subTradeNo(order.getTradeNo(), i + 1));
            // sub_orders.mchid 必填：商品单商户号，与 combine_mchid 有绑定关系；服务商模式下取值即 combine_mchid，
            // 并保留 sub_mchid 标识实际收款子商户
            sub.put("mchid", cfg.getMchId());
            sub.put("description", cfg.getGoodsName());
            sub.put("attach", "combine");
            var amount = new LinkedHashMap<String, Object>();
            amount.put("total_amount", plan.get(i));
            amount.put("currency", "CNY");
            sub.put("amount", amount);
            if (cfg.isServiceProvider()) sub.put("sub_mchid", cfg.getSubMchId());
            subOrders.add(sub);
        }
        body.put("sub_orders", subOrders);
        putCombineSceneInfo(body, kind, order);
        if (kind == Kind.JSAPI) {
            if (appId == null || appId.isBlank()) throw new ExpectedFailureException("合单 JSAPI 缺少支付 appid");
            if (openid == null || openid.isBlank()) throw new ExpectedFailureException("合单 JSAPI 缺少 openid");
            // 合单 payer 挂 combine_appid 下，字段是 combine_payer_info.openid（单 openid，无 sp/sub 之分）；
            // combine_appid 用 OAuth 公众号 appid 保证与 openid 同源
            body.put("combine_appid", appId);
            body.put("combine_payer_info", Map.of("openid", openid));
        } else if (kind == Kind.APP) {
            // APP 支付 appid 恒取开放平台移动应用，不参与公众号/小程序兜底（类型不匹配微信必拒）
            appId = requireAppPayAppId(cfg);
            body.put("combine_appid", appId);
        }
        var path = switch (kind) {
            case NATIVE -> "/v3/combine-transactions/native";
            case H5 -> "/v3/combine-transactions/h5";
            case APP -> "/v3/combine-transactions/app";
            case JSAPI -> "/v3/combine-transactions/jsapi";
        };
        var resp = cfg.client().post(path, HttpHelper.MAPPER.valueToTree(body), ctx);
        var items = new ArrayList<SaveSubOrdersRequest.SubOrderItem>(plan.size());
        for (int i = 0; i < plan.size(); i++) {
            items.add(SaveSubOrdersRequest.SubOrderItem.builder()
                    .subTradeNo(Sdk.subTradeNo(order.getTradeNo(), i + 1))
                    .money(plan.get(i)).build());
        }
        // 拿到可支付数据后才落库：2xx 但缺 code_url/prepay_id 属明确失败，不产生孤儿单
        if (kind == Kind.NATIVE) {
            var codeUrl = resp.body().path("code_url").asString(null);
            if (codeUrl == null || codeUrl.isBlank())
                return Sdk.FetchResult.of(Pages.fail("合单下单未返回 code_url"), resp);
            Sdk.saveSubOrders(ctx, order.getTradeNo(), items);
            return Sdk.FetchResult.of(Pages.page("wxpay_qrcode", codeUrl), resp);
        }
        if (kind == Kind.H5) {
            var url = resp.body().path("h5_url").asString(null);
            if (url == null || url.isBlank())
                return Sdk.FetchResult.of(Pages.fail("合单 H5 未返回 h5_url"), resp);
            Sdk.saveSubOrders(ctx, order.getTradeNo(), items);
            url += "&redirect_url=" + urlEncode(resultPageUrl(cfg, ctx));
            return Sdk.FetchResult.of(Pages.redirect(url), resp);
        }
        var result = appJsapiResult(kind, cfg, resp, appId);
        if (!PageCache.isFailed(result.payload())) Sdk.saveSubOrders(ctx, order.getTradeNo(), items);
        return result;
    }

    /** APP/JSAPI 调起参数（单笔/合单共用；合单 APP 调起键同单笔） */
    private static Sdk.FetchResult appJsapiResult(Kind kind, WxpayConfig cfg,
                                                  WechatPayV3Client.WxResponse resp, String appId) throws Exception {
        var prepayId = resp.body().path("prepay_id").asString(null);
        // 渠道已受理且可解析、只是拿不到调起参数：明确拒绝（不能构造支付页）
        if (prepayId == null || prepayId.isBlank())
            return Sdk.FetchResult.of(Pages.fail(
                    (kind == Kind.APP ? "APP" : "JSAPI") + "下单未返回 prepay_id"), resp);
        var timeStamp = String.valueOf(System.currentTimeMillis() / 1000);
        var nonceStr = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        if (kind == Kind.APP) {
            var params = new LinkedHashMap<String, Object>();
            params.put("noncestr", nonceStr);
            params.put("package", "Sign=WXPay");
            params.put("partnerid", cfg.getMchId());
            params.put("prepayid", prepayId);
            params.put("timestamp", timeStamp);
            // APP 调起签名第 4 行用裸 prepayid（不带 prepay_id= 前缀），与 JSAPI paySign 原文不同
            params.put("sign", cfg.client().appPaySign(appId,
                    Long.parseLong(timeStamp), nonceStr, prepayId));
            var codeUrl = "weixin://app/" + appId + "/pay/?" + formUrlEncode(params);
            return Sdk.FetchResult.of(Pages.page("wxpay_h5", codeUrl), resp);
        }
        var params = new LinkedHashMap<String, Object>();
        params.put("appId", appId);
        params.put("timeStamp", timeStamp);
        params.put("nonceStr", nonceStr);
        params.put("package", "prepay_id=" + prepayId);
        params.put("signType", "RSA");
        params.put("paySign", cfg.client().paySign(appId, Long.parseLong(timeStamp), nonceStr, prepayId));
        // 模板把 js_api_parameters 直接喂 WeixinJSBridge.invoke，调起参数须落在该键且为对象
        return Sdk.FetchResult.of(Pages.page("wxpay_jspay", null,
                Map.of("js_api_parameters", params)), resp);
    }

    // =========================================================================
    // 公众号 / 小程序 OAuth（APIv3 JSAPI）
    // =========================================================================

    private PageOutcome handleWxMp(InvokeContext ctx) {
        var cfg = WxpayConfig.from(ctx);
        var local = mpLocalPage(ctx, cfg);
        if (local != null) return local;
        var mpAppId = cfg.mpAppId();
        // OAuth 兑换在锁外执行：lockOrderExt 只缓存真正下单结果，openid 不做缓存。
        // 兑换、风控（落库 buyer + 黑名单）、失败/拦截终止响应全部由 SDK 内置（exchangeMpOpenid），
        // 插件只提供「拿到 openid 后如何下单」的回调，无任何风控分支
        return OAuthHelper.exchangeMpOpenid(ctx, mpAppId, cfg.mpAppSecret(), queryParam(ctx, "code"),
                openid -> lockCreate(ctx, (ictx, icfg, iorder) ->
                        jsapiFetch(ictx, icfg, iorder, mpAppId, openid)));
    }

    private PageOutcome handleWxMini(InvokeContext ctx) {
        var cfg = WxpayConfig.from(ctx);
        var local = miniLocalPage(ctx, cfg);
        if (local != null) return local;
        var miniAppId = cfg.miniAppId();
        // OAuth 兑换在锁外执行：lockOrderExt 只缓存真正下单结果，openid 不做缓存。
        // 兑换、风控（落库 buyer + 黑名单）、失败/拦截终止响应全部由 SDK 内置（exchangeMiniOpenid），
        // 插件只提供「拿到 openid 后如何下单」的回调，无任何风控分支
        return OAuthHelper.exchangeMiniOpenid(ctx, miniAppId, cfg.miniAppSecret(), queryParam(ctx, "auth_code"),
                openid -> lockCreate(ctx, (ictx, icfg, iorder) ->
                        jsapiFetch(ictx, icfg, iorder, miniAppId, openid)));
    }

    /**
     * 小程序原生支付入口（/pay/minipay/{tradeNo}）：auth_code 由小程序 {@code wx.login}
     * 取得并以 query 传入；身份兑换/风控/下单与收银台小程序链路同源，只把页面载荷转成
     * {@code wx.requestPayment} 参数。
     */
    public PageOutcome miniPay(InvokeContext ctx) {
        var cfg = WxpayConfig.from(ctx);
        if (!cfg.modeSet().contains("2"))
            throw new ExpectedFailureException("当前通道未开启微信小程序支付方式");
        var miniAppId = cfg.miniAppId();
        if (miniAppId == null) throw new ExpectedFailureException("缺少小程序配置（请先在后台绑定小程序）");
        var authCode = queryParam(ctx, "auth_code");
        if (authCode.isBlank()) throw new ExpectedFailureException("缺少auth_code");
        return OAuthHelper.exchangeMiniOpenid(ctx, miniAppId, cfg.miniAppSecret(), authCode,
                openid -> {
                    var outcome = lockCreate(ctx, (ictx, icfg, iorder) ->
                            jsapiFetch(ictx, icfg, iorder, miniAppId, openid));
                    if (outcome instanceof PageOutcome.Page page
                            && page.data() instanceof Map<?, ?> data
                            && data.get("js_api_parameters") instanceof Map<?, ?> params) {
                        var view = new LinkedHashMap<String, Object>();
                        view.put("platform", "wechat");
                        view.put("orderNo", ctx.getOrder().getTradeNo());
                        view.put("payParams", params);
                        return Pages.json(view);
                    }
                    if (outcome instanceof PageOutcome.Failed) return outcome;
                    return Pages.fail("当前订单支付方式不支持小程序，请重新下单");
                });
    }

    /**
     * 公众号本地页：未配置 → 预期失败；无 code → 微信内跳授权、其余 UA 出扫码中转页；
     * 有 code → null（继续 OAuth 兑换并下单）。
     */
    private static PageOutcome mpLocalPage(InvokeContext ctx, WxpayConfig cfg) {
        var mpAppId = cfg.mpAppId();
        if (mpAppId == null) throw new ExpectedFailureException("缺少公众号配置（请先在后台绑定公众号）");
        if (!queryParam(ctx, "code").isBlank()) return null;
        var retUrl = buildReturnUrl(ctx, cfg);
        if (HttpHelper.isWeChat(uaOf(ctx))) {
            // 授权 URL 由 SDK 内置决策：统一公众号已配置 → 先经宿主 /oauth/wxmp 用系统公众号授权
            //（风控身份落库 buyer + 黑名单），随后微信重定向到本通道公众号授权；未配置 → 直接
            // 通道授权。两条路径最终兑换的 openid 恒为本通道公众号 openid（支付 appid 同源），
            // buyer 由宿主/SDK 内部管理，插件不读不判。参数已由上下文保证非空，无需防御分支
            return Pages.redirect(OAuthHelper.buildMpPayAuthUrl(ctx, mpAppId, retUrl,
                    ctx.getOrder().getTradeNo()));
        }
        return Pages.page("wxpay_qrcode", retUrl);
    }

    /** 小程序本地页：未配置 → 预期失败；无 auth_code → 生成 scheme 跳小程序；有 → null（继续下单） */
    private static PageOutcome miniLocalPage(InvokeContext ctx, WxpayConfig cfg) {
        var miniAppId = cfg.miniAppId();
        if (miniAppId == null) throw new ExpectedFailureException("缺少小程序配置（请先在后台绑定小程序）");
        if (!queryParam(ctx, "auth_code").isBlank()) return null;
        try {
            // 小程序自己拉订单数据；入口只传单号 + 站点域，不再透传金额/收银台地址
            var scheme = OAuthHelper.getMiniScheme(ctx, miniAppId, cfg.miniAppSecret(), "page/pay",
                    "tradeNo=" + ctx.getOrder().getTradeNo() + "&siteDomain="
                            + java.net.URLEncoder.encode(cfg.getSiteDomain(),
                            java.nio.charset.StandardCharsets.UTF_8));
            return Pages.page("wxpay_h5", scheme);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResultUnknownException("获取小程序 scheme 被中断", e);
        } catch (Exception e) {
            // 生成失败属结果未知（订单尚未建单）：预期异常原样上抛，代码缺陷记 ERROR
            if (!PluginLog.isExpected(e)) log.error("获取小程序 scheme 失败", e);
            throw e instanceof RuntimeException re ? re
                    : new ResultUnknownException("小程序跳转失败: " + e.getMessage(), e);
        }
    }

    /** lockCreate 的下单体：渠道客户端只抛受检异常（IOException/InterruptedException），统一转非受检。 */
    private static Sdk.FetchResult jsapiFetch(InvokeContext ctx, WxpayConfig cfg, OrderSnapshot order,
                                              String appId, String openid) {
        try {
            return jsapiPage(ctx, cfg, order, appId, openid);
        } catch (RuntimeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResultUnknownException(channelFailure(), e);
        } catch (Exception e) {
            throw new ResultUnknownException("下单请求失败: " + e.getMessage(), e);
        }
    }

    /** APIv3 JSAPI 下单 + 服务端 paySign（RSA），键名保持前端契约 wxpay_jspay；达阈值自动合单拆单 */
    private static Sdk.FetchResult jsapiPage(InvokeContext ctx, WxpayConfig cfg, OrderSnapshot order,
                                             String appId, String openid) throws Exception {
        return executeWithCombine(ctx, cfg, order, Kind.JSAPI, appId, openid);
    }

    // =========================================================================
    // lockCreate
    // =========================================================================

    /** 微信错误码中属系统/签名/权限/频率/验签，重试或修配置才有意义：结果未定（S_WAIT） */
    private static final Set<String> WAIT_CODES = Set.of(
            "SYSTEM_ERROR", "SYSTEMERROR", "SERVICE_UNAVAILABLE", "FREQUENCY_LIMITED",
            "RATELIMIT_EXCEEDED", "SIGN_ERROR", "NOAUTH", "OPENID_MISMATCH", "RULELIMIT",
            "VERIFY", "NOTIFY_DECRYPT");

    /**
     * 渠道客户端异常归类（依据 docs/llms文档/微信）：
     * <ul>
     *   <li>4xx 业务拒绝（PARAM_ERROR/ORDER_CLOSED/OUT_TRADE_NO_USED 等）→ {@link FailureException}（S_FAIL）</li>
     *   <li>签名/权限/频率/系统/网关/验签失败 → {@link ResultUnknownException}（S_WAIT）</li>
     * </ul>
     * 微信 v3 的非 2xx 业务错误带 JSON code/message，客户端已解析进异常；不按 HTTP 状态一刀切。
     */
    private PageOutcome lockCreate(InvokeContext ctx, Mode mode) {
        var cfg = WxpayConfig.from(ctx);
        return Sdk.lockCreate(ctx, () -> {
            try {
                return mode.execute(ctx, cfg, ctx.getOrder());
            } catch (WechatPayException e) {
                if (explicitBusinessFailure(e))
                    throw new FailureException(wechatErrMsg(e), e, e);
                throw new ResultUnknownException(e.httpStatus() > 0
                        ? channelFailure(e.httpStatus()) + "[" + wechatErrMsg(e) + "]"
                        : "微信响应校验失败[" + wechatErrMsg(e) + "]", e, e);
            } catch (IOException e) {
                throw new ResultUnknownException(channelFailure(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResultUnknownException(channelFailure(), e);
            }
        });
    }

    private static boolean explicitBusinessFailure(WechatPayException e) {
        var code = e.code();
        // 只按解析出的业务码分类；无 code（非 JSON/非业务报文）归结果未定，不看 HTTP 状态
        if (code == null || code.isBlank()) return false;
        return !WAIT_CODES.contains(code);
    }

    private static String wechatErrMsg(WechatPayException e) {
        var code = e.code();
        var msg = e.getMessage();
        return code == null || code.isBlank() || code.equals(msg) ? msg : "[" + code + "]" + msg;
    }

    // =========================================================================
    // 工具
    // =========================================================================

    private static String buildReturnUrl(InvokeContext ctx, WxpayConfig cfg) {
        return PaymentPaths.cashier(cfg.getSiteDomain(), ctx.getOrder().getTradeNo());
    }

    /** 渠道 H5 同步回跳统一收口：支付结果状态机页（/pay/result/{tradeNo}）。buildReturnUrl 专供 OAuth/中转，勿混用 */
    private static String resultPageUrl(WxpayConfig cfg, InvokeContext ctx) {
        return PaymentPaths.result(cfg.getSiteDomain(), ctx.getOrder().getTradeNo());
    }

    private static String uaOf(InvokeContext ctx) {
        return ctx.getRequest() != null ? ctx.getRequest().getUa() : null;
    }

    private static String queryParam(InvokeContext ctx, String key) {
        var q = ctx.getRequest() != null ? ctx.getRequest().getQuery() : null;
        return com.okpay.plugin.sdk.PaymentUtils.parseForm(q).getOrDefault(key, "");
    }

    /** 键值对 → application/x-www-form-urlencoded 查询串（值逐项 URL 编码） */
    private static String formUrlEncode(Map<String, Object> params) {
        var sb = new StringBuilder();
        for (var e : params.entrySet()) {
            if (sb.length() > 0) sb.append('&');
            sb.append(e.getKey()).append('=').append(urlEncode(String.valueOf(e.getValue())));
        }
        return sb.toString();
    }
}
