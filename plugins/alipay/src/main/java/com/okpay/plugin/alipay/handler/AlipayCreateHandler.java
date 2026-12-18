package com.okpay.plugin.alipay.handler;

import static com.okpay.plugin.sdk.PaymentUtils.*;

import com.okpay.plugin.alipay.util.AlipayConfig;
import com.okpay.plugin.alipay.util.AlipayModeResolver;
import com.okpay.plugin.model.*;
import com.okpay.plugin.sdk.*;
import org.slf4j.*;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 支付宝支付下单处理器（零第三方 SDK，走 AlipayOpenApiClient）。
 *
 * <p>支付方式按访问 UA 自动分配（{@link AlipayModeResolver} 优先级表）。
 * 当面付JS/JSAPI/身份门禁 需 OAuth 身份（buyer）：
 * <ul>
 *   <li>JSAPI（小程序入口）：小程序端 {@code my.getAuthCode} 后把 auth_code 交给收银台；
 *       SDK 统一选择全局/通道小程序应用兑换（全局凭证由快照下发，插件不直接读）</li>
 *   <li>当面付JS（网页入口）与 force_identity 扫码/H5 门禁：SDK 统一选择全局/通道网页应用
 *       直连支付宝 OAuth（有全局用全局，否则通道；redirect_uri=收银台），auth_code 回跳后
 *       由 SDK 用同一规则兑换；插件不读全局私钥</li>
 * </ul>
 * 通道路径身份经 {@link OAuthHelper} exchange 方法内部自动闭环风控（落库 buyer + 买家黑名单，
 * 命中黑名单直接构造失败页跳转终止支付）。</p>
 *
 * <p>{@link #localPage} 是渠道请求之前的本地页面判定（OAuth 授权跳转 / 全局 OAuth / 回调收
 * auth_code / 小程序 OAuth 失败）；收银台由 SDK 基类在 ext 为空时重走建单入口。</p>
 *
 * <p>身份门禁（{@code force_identity}）：只覆盖渠道不要求 buyer 的扫码/订单码/手机H5。
 * 商户 API/桌面/普通浏览器先返回本地中转页（二维码=支付宝授权地址），支付宝内无 buyer 时
 * 先 OAuth + 宿主风控，通过后才调用渠道；门禁前零渠道调用。电脑网站、APP 不做门禁。
 * 只开当面付JS 时非支付宝环境走 {@link AlipayModeResolver.Mode#JSPAY_RELAY}（本地中转码），
 * 不调用未启用的 precreate 产品。</p>
 *
 * <p>结果映射：渠道有响应且可解析但拿不到预期支付数据 → 明确拒绝；配置/OAuth/网络/超时/
 * 响应不可解析 → 明确失败（create 路径渠道未受理），见 {@link #call}。</p>
 */
public class AlipayCreateHandler {

    private static final Logger log = LoggerFactory.getLogger(AlipayCreateHandler.class);

    /** 经营收款单 trade.create 的 op_app_id / 页面 bizContext.tinyAppId（必须是小程序应用 APPID） */
    private static final String RECEIPT_OP_APP_ID = "2021004134675067";

    public PageOutcome alipay(InvokeContext ctx) {
        var cfg = AlipayConfig.from(ctx);
        var mode = resolveMode(ctx, cfg);
        if (mode == null)
            throw new ExpectedFailureException("当前环境无可用支付宝支付方式（请检查已开启方式与访问设备）");
        ensureSellerIdSupported(cfg, mode);
        var order = ctx.getOrder();
        // 只开当面付JS 时，非支付宝环境先出本地中转码（扫码进支付宝后再走 JSPAY），
        // 绝不因“PC 不能调 JSAPI”而回退去调用未启用的 precreate 产品
        if (mode == AlipayModeResolver.Mode.JSPAY_RELAY) return jspayRelay(ctx, cfg, order);
        // 身份门禁：仅覆盖渠道不要求 buyer 的扫码/H5；当面付JS/JSAPI 走下面的 needsOAuth
        if (cfg.forceIdentity() && isGateable(mode)) {
            var gate = identityGate(ctx, cfg, order, mode);
            if (gate != null) return gate;
        }
        if (needsOAuth(mode, order)) return localPage(ctx);
        // APP 支付：sdkExecute 纯字符串构建（无 HTTP），唤起页可直接返回；
        // 合单 APP 有 merge.precreate HTTP + 落库，须走 lockCreate 持久化（重入短路不重发）
        if (mode == AlipayModeResolver.Mode.APP && combinePlan(ctx, cfg, order).isEmpty())
            return appDirect(ctx, cfg, order);
        if (mode == AlipayModeResolver.Mode.APP)
            return Sdk.lockCreate(ctx, () -> appCombine(ctx, cfg, order, combinePlan(ctx, cfg, order)));
        return Sdk.lockCreate(ctx, () -> switch (mode) {
            case JSPAY -> jsPay(ctx, cfg, order, order.getBuyer(), false);
            case JSAPI -> jsApi(ctx, cfg, order, order.getBuyer());
            case RECEIPT -> jsReceipt(ctx, cfg, order, order.getBuyer());
            case QRCODE -> Precreate.execute(ctx, cfg, order);
            case WAP -> Wap.execute(ctx, cfg, order);
            case PAGE -> Page.execute(ctx, cfg, order);
            default -> throw new IllegalStateException("unreachable");
        });
    }

    // =========================================================================
    // 本地页面判定（OAuth 中转）
    // =========================================================================

    /**
     * 建单在渠道请求之前的本地页面（只依赖通道配置与请求参数，不随时间变化）：
     * 当面付JS/JSAPI 无 buyer 时返回 OAuth 跳转/全局 OAuth/回调收 auth_code/小程序 OAuth 失败页；
     * 小程序 OAuth 回跳后 buyer 仍空 → 预期失败（结果未知，不构造明确拒绝）。
     * 建单在拿到 OAuth 身份后继续渠道下单，其余模式直接建单。
     */
    public PageOutcome localPage(InvokeContext ctx) {
        var cfg = AlipayConfig.from(ctx);
        var mode = resolveMode(ctx, cfg);
        if (mode == null)
            throw new ExpectedFailureException("当前环境无可用支付宝支付方式（请检查已开启方式与访问设备）");
        ensureSellerIdSupported(cfg, mode);
        var order = ctx.getOrder();
        if (needsOAuth(mode, order)) return oauth(ctx, cfg, order, mode);
        throw new ExpectedFailureException("订单支付页面数据尚未生成");
    }

    /**
     * 小程序原生支付入口（/pay/minipay/{tradeNo}）：小程序端 my.getAuthCode 后把 auth_code
     * 以 query 传入；身份兑换/风控/建单与收银台 JSAPI 同源，只把页面载荷转换成原生支付参数。
     */
    public PageOutcome miniPay(InvokeContext ctx) {
        var cfg = AlipayConfig.from(ctx);
        // 小程序支付走 JSAPI 产品；未开启时明确失败，不猜渠道能力
        if (!cfg.modeSet().contains("6"))
            throw new ExpectedFailureException("当前通道未开启支付宝小程序支付方式");
        var order = ctx.getOrder();
        if (order == null) throw new ExpectedFailureException("订单为空");
        return OAuthHelper.exchangeAlipayMiniIdentity(ctx, cfg.getAppId(), cfg.getAppPrivateKey(),
                isProd(cfg), cfg.getAlipayPublicKey(), queryParam(ctx, "auth_code"),
                buyer -> {
                    var outcome = Sdk.lockCreate(ctx, () -> jsApi(ctx, cfg, order, buyer));
                    if (outcome instanceof PageOutcome.Page page
                            && page.data() instanceof Map<?, ?> data) {
                        var tradeNo = data.get("alipay_trade_no");
                        if (tradeNo != null && !tradeNo.toString().isBlank()) {
                            var view = new LinkedHashMap<String, Object>();
                            view.put("platform", "alipay");
                            view.put("orderNo", order.getTradeNo());
                            view.put("tradeNo", tradeNo.toString());
                            view.put("money", order.getReal());
                            view.put("subject", order.getSubject());
                            return Pages.json(view);
                        }
                    }
                    if (outcome instanceof PageOutcome.Failed) return outcome;
                    return Pages.fail("当前订单支付方式不支持小程序，请重新下单");
                });
    }

    // =========================================================================
    // 支付模式
    // =========================================================================

    @FunctionalInterface
    private interface Mode { Sdk.FetchResult execute(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order) throws Exception; }

    /** 请求 UA + 通道配置解析支付模式；未开启任何支付宝方式 → null */
    private static AlipayModeResolver.Mode resolveMode(InvokeContext ctx, AlipayConfig cfg) {
        var ua = ctx.getRequest() != null ? ctx.getRequest().getUa() : null;
        return AlipayModeResolver.resolve(ua, cfg.modeSet(), cfg.paymode());
    }

    /** 当面付JS/JSAPI 且无 OAuth 身份 → 需先走 OAuth 本地页 */
    private static boolean needsOAuth(AlipayModeResolver.Mode mode, OrderSnapshot order) {
        return (mode == AlipayModeResolver.Mode.JSPAY || mode == AlipayModeResolver.Mode.JSAPI
                || mode == AlipayModeResolver.Mode.RECEIPT)
                && (order.getBuyer() == null || order.getBuyer().isBlank());
    }

    /** 本地收银台地址：OAuth 回跳 / 本地中转码的固定落点 */
    private static String cashierUrl(AlipayConfig cfg, OrderSnapshot order) {
        return PaymentPaths.cashier(cfg.getSiteDomain(), order.getTradeNo());
    }

    /** 本地二维码中转页（内容由调用方决定：渠道码 / 授权地址 / 收银台） */
    private static PageOutcome alipayQrPage(String url) {
        return Pages.page("alipay_qrcode", url);
    }

    /** 身份门禁覆盖的方式：渠道不要求 buyer 的当面付扫码/订单码与手机H5 */
    private static boolean isGateable(AlipayModeResolver.Mode mode) {
        return mode == AlipayModeResolver.Mode.QRCODE
                || mode == AlipayModeResolver.Mode.WAP;
    }

    /**
     * 只开当面付JS（4）时，非支付宝环境（PC/普通手机浏览器/微信）不能直接调 JSAPI，也不能
     * 调用未启用的 precreate；返回本地中转码，扫码进入支付宝后由 JSPAY 完成 OAuth + 下单。
     *
     * <p>本地中转码：未开手机网站支付时直接编授权地址（省一次跳转）；开了 Wap 时编收银台
     * 地址，让扫码落地按 UA 走 Wap（授权/门禁由 Wap 分支处理），避免 OAuth 回调落进 Wap
     * 后 auth_code 无人消费。</p>
     */
    private static PageOutcome jspayRelay(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order) {
        // 未开手机网站支付：SDK 统一选择全局/通道网页应用生成授权地址；
        // 开了手机网站支付则中转码固定收银台，由 Wap 分支按 UA/门禁决定身份
        var qr = cfg.modeSet().contains("2") ? cashierUrl(cfg, order)
                : OAuthHelper.buildAlipayWebPayAuthUrl(ctx, cfg.getAppId(), isProd(cfg),
                        cashierUrl(cfg, order), order.getTradeNo());
        return alipayQrPage(qr);
    }

    /**
     * 扫码/H5 身份门禁（开关开启时）：
     * <ul>
     *   <li>商户 API 建单 / 桌面 / 普通浏览器：只返回本地中转页（二维码=授权地址，
     *       redirect_uri=收银台），不请求渠道；移动端页面可自动拉起支付宝授权页</li>
     *   <li>已有 buyer：返回 null，继续正常下单</li>
     *   <li>无 buyer：SDK 统一选择全局/通道网页应用生成授权地址（redirect_uri=收银台），
     *       auth_code 回跳后 SDK 用同一规则兑换；兑换 + 宿主风控通过后才调用渠道
     *       （QRCODE → precreate / WAP → wap.pay）并写 ext；无 auth_code 时，
     *       支付宝内跳授权页、非支付宝环境返回中转页</li>
     * </ul>
     * 门禁前零渠道调用；OAuth 失败/黑名单命中不构造渠道请求。
     */
    private static PageOutcome identityGate(InvokeContext ctx, AlipayConfig cfg,
                                            OrderSnapshot order, AlipayModeResolver.Mode mode) {
        var oauthUrl = OAuthHelper.buildAlipayWebPayAuthUrl(ctx, cfg.getAppId(), isProd(cfg),
                cashierUrl(cfg, order), order.getTradeNo());
        var ua = ctx.getRequest() != null ? ctx.getRequest().getUa() : null;
        // 商户 API：二维码就是授权地址，扫码/拉起后进支付宝
        if (ctx.getRequest() == null) return alipayQrPage(oauthUrl);
        // buyer 非空 = 此前 OAuth 已通过宿主风控，无需重复兑换
        if (order.getBuyer() != null && !order.getBuyer().isBlank()) return null;
        var authCode = queryParam(ctx, "auth_code");
        if (!authCode.isBlank()) {
            // 兑换 + 风控（SDK 内置），通过后才向渠道下单。
            // 不按 UA 拦截：桌面浏览器打开授权页（扫码登录）后回跳的 auth_code 同样要消费
            return OAuthHelper.exchangeAlipayWebIdentity(ctx, cfg.getAppId(), cfg.getAppPrivateKey(),
                    isProd(cfg), cfg.getAlipayPublicKey(), authCode, false,
                    buyer -> Sdk.lockCreate(ctx, () -> switch (mode) {
                        case QRCODE -> Precreate.execute(ctx, cfg, order);
                        case WAP -> Wap.execute(ctx, cfg, order);
                        default -> throw new IllegalStateException("unreachable");
                    }));
        }
        // 非支付宝环境：二维码就是授权地址，扫码/拉起后进支付宝
        if (!HttpHelper.isAlipay(ua)) return alipayQrPage(oauthUrl);
        return Pages.redirect(oauthUrl);
    }

    private static String notifyUrl(AlipayConfig cfg, String tradeNo) {
        return PaymentPaths.notify(cfg.getNotifyDomain(), tradeNo);
    }

    /** 渠道同步回跳地址：支付结果页 /pay/result/{tradeNo}，不直回商户 return_url */
    private static String resultPageUrl(AlipayConfig cfg, String tradeNo) {
        return PaymentPaths.result(cfg.getSiteDomain(), tradeNo);
    }

    /** 直付通单笔：SMID 非空时注入 sub_merchant + settle_info（结算到该子商户进件默认账号，settle_period_time=1d） */
    private static void applyDirectPaySettle(AlipayConfig cfg, Map<String, Object> biz) {
        var smids = cfg.smidList();
        if (smids.isEmpty()) return;
        var smid = smids.get(ThreadLocalRandom.current().nextInt(smids.size()));
        biz.put("sub_merchant", Map.of("merchant_id", smid));
        biz.put("settle_info", Map.of(
                "settle_period_time", "1d",
                "settle_detail_infos", List.of(Map.of(
                        "trans_in_type", "defaultSettle",
                        "amount", biz.get("total_amount")))));
    }

    /**
     * 指定收款账号 UID 仅在当面付扫码/JS（含 JSAPI）生效；其余方式明确失败，
     * 避免静默按签约主账号收款。直付通/ISV 由 {@link AlipayConfig#sellerIdForPay()} 互斥为空。
     */
    private static void ensureSellerIdSupported(AlipayConfig cfg, AlipayModeResolver.Mode mode) {
        var sellerId = cfg.sellerIdForPay();
        if (sellerId == null) return;
        if (sellerId.contains(",")) {
            throw new ExpectedFailureException("收款账号 UID 仅支持单个；多个子号请分别创建通道");
        }
        if (mode == AlipayModeResolver.Mode.QRCODE
                || mode == AlipayModeResolver.Mode.JSPAY
                || mode == AlipayModeResolver.Mode.JSPAY_RELAY
                || mode == AlipayModeResolver.Mode.JSAPI
                || mode == AlipayModeResolver.Mode.RECEIPT) return;
        throw new ExpectedFailureException("该通道已配置收款账号 UID，仅支持当面付扫码/当面付JS；请在通道配置中只勾选这两种支付方式");
    }

    /** 直连形态的指定收款账号；直付通/ISV 已由 sellerIdForPay 互斥为空。 */
    private static void applySellerId(AlipayConfig cfg, Map<String, Object> biz) {
        var sellerId = cfg.sellerIdForPay();
        if (sellerId != null) biz.put("seller_id", sellerId);
    }

    /** 客户端 IP 风控：business_params={"mc_create_trade_ip":ip}（BusinessParams 对象，不能二次字符串化）；
     *  取订单买家 IP（浏览器优先，商户提交兜底），全 pay 方法（含合单子单）都带。 */
    private static void putClientIpBusinessParams(InvokeContext ctx, Map<String, Object> biz) {
        var ip = ctx.getOrder().getIp();
        if (ip == null || ip.isBlank()) return;
        biz.put("business_params", Map.of("mc_create_trade_ip", ip));
    }

    /** 电脑网站支付 → 返回 HTML 表单 */
    private static final Mode Page = (ctx, cfg, order) -> {
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        biz.put("product_code", "FAST_INSTANT_TRADE_PAY");
        applyDirectPaySettle(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        var extras = new LinkedHashMap<String, String>();
        extras.put("notify_url", notifyUrl(cfg, order.getTradeNo()));
        extras.put("return_url", resultPageUrl(cfg, order.getTradeNo()));
        return Sdk.FetchResult.of(
                Pages.html(cfg.client().pageExecute("alipay.trade.page.pay", biz, cfg.extras(extras))), null);
    };

    /** 手机网站支付 → 返回 HTML 表单；达合单阈值 → 两段式（merge.precreate → wap.merge.pay） */
    private static final Mode Wap = (ctx, cfg, order) -> {
        var combine = combinePlan(ctx, cfg, order);
        if (!combine.isEmpty()) return wapCombine(ctx, cfg, order, combine);
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        biz.put("product_code", "QUICK_WAP_WAY");
        // quit_url 是 alipay.trade.wap.pay 的业务字段（商户退出后的返回地址），须放 biz_content
        biz.put("quit_url", order.getReturnUrl());
        applyDirectPaySettle(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        var extras = new LinkedHashMap<String, String>();
        extras.put("notify_url", notifyUrl(cfg, order.getTradeNo()));
        extras.put("return_url", resultPageUrl(cfg, order.getTradeNo()));
        return Sdk.FetchResult.of(
                Pages.html(cfg.client().pageExecute("alipay.trade.wap.pay", biz, cfg.extras(extras))), null);
    };

    /** 扫码（当面付扫码 3 / 订单码 7）→ 返回二维码 URL */
    private static final Mode Precreate = (ctx, cfg, order) -> {
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        // 只有订单码支付传 QR_CODE_OFFLINE；当面付扫码不传，走默认 FACE_TO_FACE_PAYMENT。
        // 只签约当面付却传 QR_CODE_OFFLINE 会被判参数无效。
        var modes = cfg.modeSet();
        if (!modes.contains("3") && modes.contains("7")) biz.put("product_code", "QR_CODE_OFFLINE");
        applyDirectPaySettle(cfg, biz);
        applySellerId(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        var resp = call(ctx, "alipay.trade.precreate", biz,
                cfg.extras(Map.of("notify_url", notifyUrl(cfg, order.getTradeNo()))), cfg);
        // 渠道已受理但未返回二维码 → 拿不到预期支付数据，明确拒绝
        var qr = resp.text("qr_code");
        if (qr.isBlank()) return Sdk.FetchResult.of(Pages.fail("下单成功但未返回二维码"), resp);
        return Sdk.FetchResult.of(alipayQrPage(qr), resp);
    };

    // =========================================================================
    // 渠道调用与结果映射
    // =========================================================================

    /**
     * 执行 OpenAPI 下单调用（建单语义）：
     * <ul>
     *   <li>渠道有响应且可解析、业务成功 → 返回响应（由调用方映射支付页；缺预期支付数据由调用方
     *       返回 {@code Pages.fail}，请求轨迹随 lockOrderExt 正常落库）</li>
     *   <li>渠道有响应且可解析、业务拒绝 → {@link FailureException}（建单明确拒绝）</li>
     *   <li>超时/网络不可达、响应不可解析、同步验签失败 → {@link FailureException}（create 路径渠道未受理，明确失败）；
     *       HTTP 状态不预先过滤，可解析的 4xx/5xx 业务报文同样按业务码分类</li>
     * </ul>
     */
    private static AlipayOpenApiClient.ApiResponse call(InvokeContext ctx, String method,
                                                       Map<String, Object> biz,
                                                       Map<String, String> extras, AlipayConfig cfg) {
        final AlipayOpenApiClient.ApiResponse resp;
        try {
            resp = cfg.client().execute(ctx, method, biz, extras);
        } catch (ResultUnknownException e) {
            // 传输层失败（超时/连接失败）或响应不可解析：渠道未受理 → 明确失败
            log.debug("支付宝下单渠道不可用, method={}, error={}", method, PluginLog.summary(e));
            throw new FailureException(e.getMessage(), (Throwable) e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new FailureException("支付宝下单被中断", e);
        } catch (IOException e) {
            // 响应体不可解析 / 响应验签失败：渠道未受理 → 明确失败
            log.debug("支付宝下单响应不可用, method={}, error={}", method, PluginLog.summary(e));
            throw new FailureException("支付宝下单响应不可用: " + e.getMessage(), e);
        }
        if (!resp.ok()) throw new FailureException(alipayErrMsg(resp));
        return resp;
    }

    // =========================================================================
    // 合单（大单拆小单，直付通 merge 协议）
    // =========================================================================

    /** 直付通合单上限（merge 协议）；起始单数 = SMID 数（clamp 到 [1,6]） */
    private static final int MAX_COMBINE_SUBS = 6;

    /** 合单拆单判定：通道开关开启 + 直付通（SMID 非空）+ 全局金额达阈值 → 拆单金额列表；否则空（走单笔路径） */
    private static List<Long> combinePlan(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order) {
        if (!cfg.combineOpen()) return List.of();
        var smidCount = cfg.smidList().size();
        if (smidCount == 0) return List.of(); // 非直付通不可合单（合单仅直付通形态）
        var c = ctx.getConfig();
        return CombinePlanner.split(order.getReal(),
                c == null ? 0 : c.getCombineAlipayMinMoneyCents(),
                c == null ? 0 : c.getCombineAlipaySubMoneyCents(),
                Math.min(smidCount, MAX_COMBINE_SUBS),
                MAX_COMBINE_SUBS);
    }

    /** WAP 合单：merge.precreate（建子单拿预订单号 + 落库）→ wap.merge.pay 只凭 pre_order_no 出表单 */
    private static Sdk.FetchResult wapCombine(InvokeContext ctx, AlipayConfig cfg,
                                              OrderSnapshot order, List<Long> plan) throws Exception {
        var preOrderNo = mergePrecreate(ctx, cfg, order, plan, "QUICK_WAP_WAY");
        var extras = new LinkedHashMap<String, String>();
        extras.put("notify_url", notifyUrl(cfg, order.getTradeNo()));
        extras.put("return_url", resultPageUrl(cfg, order.getTradeNo()));
        var html = cfg.client().pageExecute("alipay.trade.wap.merge.pay",
                Map.of("pre_order_no", preOrderNo), cfg.extras(extras));
        return Sdk.FetchResult.of(Pages.html(html), null);
    }

    /** APP 合单：merge.precreate → app.merge.pay 只凭 pre_order_no → 唤起字符串（在 lockCreate 内执行） */
    private static Sdk.FetchResult appCombine(InvokeContext ctx, AlipayConfig cfg,
                                              OrderSnapshot order, List<Long> plan) throws Exception {
        var preOrderNo = mergePrecreate(ctx, cfg, order, plan, "QUICK_MSECURITY_PAY");
        var extras = new LinkedHashMap<String, String>();
        extras.put("notify_url", notifyUrl(cfg, order.getTradeNo()));
        var orderStr = cfg.client().sdkExecute("alipay.trade.app.merge.pay",
                Map.of("pre_order_no", preOrderNo), cfg.extras(extras));
        return Sdk.FetchResult.of(Pages.page("alipay_h5", null,
                Map.of("url", alipayScheme(orderStr), "outTradeNo", order.getTradeNo())), null);
    }

    /** 合单创建公共步骤：merge.precreate 成功 → saveSubOrders（报文与落库共用同一份子单号/金额）→ 返回预订单号 */
    private static String mergePrecreate(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order,
                                         List<Long> plan, String productCode) throws Exception {
        var biz = mergeBiz(ctx, cfg, order, plan, productCode);
        var resp = call(ctx, "alipay.trade.merge.precreate", biz,
                cfg.extras(Map.of("notify_url", notifyUrl(cfg, order.getTradeNo()))), cfg);
        var preOrderNo = resp.text("pre_order_no");
        if (preOrderNo.isBlank()) throw new FailureException("合单预创建未返回 pre_order_no", resp);
        var items = new ArrayList<SaveSubOrdersRequest.SubOrderItem>(plan.size());
        for (int i = 0; i < plan.size(); i++) {
            items.add(SaveSubOrdersRequest.SubOrderItem.builder()
                    .subTradeNo(Sdk.subTradeNo(order.getTradeNo(), i + 1))
                    .money(plan.get(i)).build());
        }
        Sdk.saveSubOrders(ctx, order.getTradeNo(), items);
        return preOrderNo;
    }

    /** 合单 biz_content：out_merge_no + order_details（app_id/子单号/金额/商品/客户端IP；
     *  直付通轮询 sub_merchant + settle_info 结算到进件默认账号） */
    private static Map<String, Object> mergeBiz(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order,
                                                List<Long> plan, String productCode) {
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_merge_no", order.getTradeNo());
        var smids = cfg.smidList();
        var details = new ArrayList<Map<String, Object>>(plan.size());
        for (int i = 0; i < plan.size(); i++) {
            var d = new LinkedHashMap<String, Object>();
            d.put("app_id", cfg.getAppId());
            putClientIpBusinessParams(ctx, d);
            d.put("out_trade_no", Sdk.subTradeNo(order.getTradeNo(), i + 1));
            d.put("product_code", productCode);
            d.put("total_amount", toYuan(plan.get(i)));
            d.put("subject", cfg.getGoodsName());
            if (!smids.isEmpty()) {
                d.put("sub_merchant", Map.of("merchant_id", smids.get(i % smids.size())));
                // 结算到商户进件默认账号（trans_in_type=defaultSettle，trans_in 留空）：
                // amount 须与交易金额一致，settle_period_time=1d 账期最短自动确认结算
                d.put("settle_info", Map.of(
                        "settle_period_time", "1d",
                        "settle_detail_infos", List.of(Map.of(
                                "trans_in_type", "defaultSettle",
                                "amount", toYuan(plan.get(i))))));
            }
            details.add(d);
        }
        biz.put("order_details", details);
        return biz;
    }

    // =========================================================================
    // APP / 当面付 / JSAPI
    // =========================================================================

    /**
     * APP 支付（方式 5，单笔）→ 唤起字符串 → 支付宝 scheme → alipay_h5 页面。
     * sdkExecute 纯本地签名构建（无 HTTP），唤起页载荷不写 ext，可直接返回。
     */
    private static PageOutcome appDirect(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order) {
        try {
            var fr = App.execute(ctx, cfg, order);
            return PageCache.fromMap(fr.payload());
        } catch (Exception e) {
            throw new FailureException("拉起支付宝失败: " + e.getMessage(), e);
        }
    }

    /** APP 支付（方式 5）→ 唤起字符串 → 支付宝 scheme → alipay_h5 页面 */
    private static final Mode App = (ctx, cfg, order) -> {
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        biz.put("product_code", "QUICK_MSECURITY_PAY");
        applyDirectPaySettle(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        var orderStr = cfg.client().sdkExecute("alipay.trade.app.pay", biz,
                cfg.extras(Map.of("notify_url", notifyUrl(cfg, order.getTradeNo()))));
        return Sdk.FetchResult.of(Pages.page("alipay_h5", null,
                Map.of("url", alipayScheme(orderStr), "outTradeNo", order.getTradeNo())), null);
    };

    /** 当面付JS（方式 4）：支付宝 App 内 AlipayJSBridge 调起。
     *
     * <p>需 OAuth 身份（buyer 空时在 {@link #alipay} 中先走 {@link #localPage}）。
     * 2088 → buyer_id；本次 OAuth 兑换的 open_id（allowOpenId=true；SDK 已拒绝全局跨应用
     * open_id）与本应用同源，可用 buyer_open_id；已存储 buyer 非 2088 时 fail-closed。</p>
     */
    private static Sdk.FetchResult jsPay(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order,
                                         String buyer, boolean allowOpenId) throws Exception {
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        applyDirectPaySettle(cfg, biz);
        applySellerId(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        if (buyer.startsWith("2088")) {
            biz.put("buyer_id", buyer);
        } else if (allowOpenId) {
            biz.put("buyer_open_id", buyer);
        } else {
            throw new ExpectedFailureException("支付宝网页身份类型不匹配：当面付JS 需要 user_id");
        }
        var resp = call(ctx, "alipay.trade.create", biz,
                cfg.extras(Map.of("notify_url", notifyUrl(cfg, order.getTradeNo()))), cfg);
        // 渠道已受理但未返回交易号 → 拿不到预期支付数据，明确拒绝
        var tradeNo = resp.text("trade_no");
        if (tradeNo.isBlank()) return Sdk.FetchResult.of(Pages.fail("下单成功但未返回交易号"), resp);
        return Sdk.FetchResult.of(Pages.page("alipay_jspay", null,
                Map.of("alipay_trade_no", tradeNo)), resp);
    }

    /**
     * JSAPI（方式 7）：生活号/小程序 H5 内 JSAPI 调起。
     *
     * <p>与当面付JS 同走统一 OAuth。身份类型按值推断（与 JSPAY 一致）：2088 开头 → buyer_id
     * （账号级 user_id）；否则按官方规则：op_app_id 与调用应用 appid 不一致时用 op_buyer_open_id，
     * 一致时用 buyer_open_id（open_id 是应用级标识，必须与 op_app_id 同源）。全局小程序路径的
     * 来源应用即全局小程序 AppID（插件从配置读取），通道兜底路径身份即通道应用 open_id → op_app_id=通道应用。</p>
     */
    private static Sdk.FetchResult jsApi(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order,
                                         String buyer) throws Exception {
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        applyDirectPaySettle(cfg, biz);
        applySellerId(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        biz.put("product_code", "JSAPI_PAY");
        var opAppId = opAppIdOf(ctx, cfg);
        biz.put("op_app_id", opAppId);
        if (buyer.startsWith("2088")) biz.put("buyer_id", buyer);
        else if (!opAppId.equals(cfg.getAppId())) biz.put("op_buyer_open_id", buyer);
        else biz.put("buyer_open_id", buyer);
        var resp = call(ctx, "alipay.trade.create", biz,
                cfg.extras(Map.of("notify_url", notifyUrl(cfg, order.getTradeNo()))), cfg);
        var tradeNo = resp.text("trade_no");
        if (tradeNo.isBlank()) return Sdk.FetchResult.of(Pages.fail("下单成功但未返回交易号"), resp);
        return Sdk.FetchResult.of(Pages.page("alipay_jspay", null,
                Map.of("alipay_trade_no", tradeNo)), resp);
    }

    /** JSAPI 的 op_app_id：全局小程序应用优先，未配置用通道应用（同源） */
    private static String opAppIdOf(InvokeContext ctx, AlipayConfig cfg) {
        var c = ctx.getConfig();
        return c != null && c.isOauthAlipayMiniConfigured() ? c.getOauthAlipayMiniAppId() : cfg.getAppId();
    }

    /** 经营收款单（方式 8）：product_code=JSAPI_PAY + 固定小程序 op_app_id + buyer_id，页面带 bizContext */
    private static Sdk.FetchResult jsReceipt(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order,
                                             String buyer) throws Exception {
        if (!buyer.startsWith("2088"))
            throw new ExpectedFailureException("支付宝网页身份类型不匹配：经营收款单需要 user_id");
        var biz = new LinkedHashMap<String, Object>();
        biz.put("out_trade_no", order.getTradeNo());
        biz.put("total_amount", toYuan(order.getReal()));
        biz.put("subject", cfg.getGoodsName());
        applyDirectPaySettle(cfg, biz);
        applySellerId(cfg, biz);
        putClientIpBusinessParams(ctx, biz);
        biz.put("product_code", "JSAPI_PAY");
        biz.put("op_app_id", RECEIPT_OP_APP_ID);
        biz.put("buyer_id", buyer);
        var resp = call(ctx, "alipay.trade.create", biz,
                cfg.extras(Map.of("notify_url", notifyUrl(cfg, order.getTradeNo()))), cfg);
        var tradeNo = resp.text("trade_no");
        if (tradeNo.isBlank()) return Sdk.FetchResult.of(Pages.fail("下单成功但未返回交易号"), resp);
        var bizContext = "{\"sc\":\"tinyapp\",\"tinyAppId\":\"" + RECEIPT_OP_APP_ID + "\"}";
        return Sdk.FetchResult.of(Pages.page("alipay_jspay", null,
                Map.of("alipay_trade_no", tradeNo, "alipay_biz_context", bizContext)), resp);
    }

    /**
     * 统一 OAuth（当面付JS/JSAPI 共用，渠道请求之前执行）：
     * <ul>
     *   <li>JSAPI：小程序端 my.getAuthCode 后把 auth_code 交给收银台；SDK 统一选择全局/通道
     *       小程序应用兑换；插件只传通道凭证</li>
     *   <li>当面付JS：SDK 统一选择全局/通道网页应用直连支付宝 OAuth（有全局用全局，否则通道；
     *       redirect_uri=收银台）；auth_code 回跳后 SDK 用同一规则兑换。JSPAY 最终只接受 user_id
     *       （全局 open_id 跨应用，SDK fail-closed）；通道应用自己的 open_id 同源可用</li>
     *   <li>JSAPI 通道应用 OAuth——直调 SDK 用通道本身的应用（channel.config 的 appid/私钥）
     *       完成兑换；身份 user_id 优先，缺失时在同一 token 响应内回退 open_id</li>
     * </ul>
     * 兑换经 {@link OAuthHelper} exchange 方法内部自动闭环风控（落库 buyer + 黑名单，
     * 命中构造失败页跳转终止），插件无跳过路径。返回页面载荷，不写 ext 不记轨迹。
     * 回跳地址恒为宿主本地收银台 /pay/cashier/{tradeNo}（不按支付方式拼路径）。
     */
    private static PageOutcome oauth(InvokeContext ctx, AlipayConfig cfg, OrderSnapshot order,
                                     AlipayModeResolver.Mode mode) {
        var returnUrl = cashierUrl(cfg, order);
        if (mode == AlipayModeResolver.Mode.JSPAY) {
            var webAuthCode = queryParam(ctx, "auth_code");
            if (webAuthCode.isBlank()) {
                return Pages.redirect(OAuthHelper.buildAlipayWebPayAuthUrl(ctx, cfg.getAppId(), isProd(cfg),
                        returnUrl, order.getTradeNo()));
            }
            return OAuthHelper.exchangeAlipayWebIdentity(ctx, cfg.getAppId(), cfg.getAppPrivateKey(),
                    isProd(cfg), cfg.getAlipayPublicKey(), webAuthCode, true,
                    buyer -> Sdk.lockCreate(ctx, () -> jsPay(ctx, cfg, order, buyer, true)));
        }
        if (mode == AlipayModeResolver.Mode.RECEIPT) {
            var authCode = queryParam(ctx, "auth_code");
            if (authCode.isBlank()) {
                var oauthUrl = OAuthHelper.buildAlipayWebPayAuthUrl(ctx, cfg.getAppId(), isProd(cfg),
                        returnUrl, order.getTradeNo());
                var ua = ctx.getRequest() != null ? ctx.getRequest().getUa() : null;
                return HttpHelper.isAlipay(ua) ? Pages.redirect(oauthUrl) : alipayQrPage(oauthUrl);
            }
            return OAuthHelper.exchangeAlipayWebIdentity(ctx, cfg.getAppId(), cfg.getAppPrivateKey(),
                    isProd(cfg), cfg.getAlipayPublicKey(), authCode, false,
                    buyer -> Sdk.lockCreate(ctx, () -> jsReceipt(ctx, cfg, order, buyer)));
        }
        // JSAPI：小程序端把 auth_code 交给收银台，SDK 选全局/通道小程序应用兑换；插件只传通道凭证。
        var authCode = queryParam(ctx, "auth_code");
        return OAuthHelper.exchangeAlipayMiniIdentity(ctx, cfg.getAppId(), cfg.getAppPrivateKey(),
                isProd(cfg), cfg.getAlipayPublicKey(), authCode,
                buyer -> Sdk.lockCreate(ctx, () -> jsApi(ctx, cfg, order, buyer)));
    }

    /** 渠道业务失败文案：sub_msg → msg → sub_code → code 逐级兜底，全缺 → 统一文案 */
    private static String alipayErrMsg(AlipayOpenApiClient.ApiResponse resp) {
        for (var v : List.of(resp.subMsg(), resp.msg(), resp.subCode(), resp.code())) {
            if (v != null && !v.isBlank()) return v;
        }
        return channelFailure(200);
    }

    /** is_prod 是 String 配置字段（"true"/"false"），缺省视为正式环境 */
    private static boolean isProd(AlipayConfig cfg) {
        return !"false".equals(cfg.getIsProd());
    }

    // =========================================================================
    // 内部
    // =========================================================================

    /** 读取请求 query 参数（auth_code） */
    private static String queryParam(InvokeContext ctx, String key) {
        var q = ctx.getRequest() != null ? ctx.getRequest().getQuery() : null;
        return PaymentUtils.parseForm(q).getOrDefault(key, "");
    }

    /** 支付宝 App 唤起 scheme（orderSuffix 为 urlencode 的唤起字符串；APP/合单 APP 共用） */
    private static String alipayScheme(String orderStr) {
        return "alipays://platformapi/startApp?appId=20000125&orderSuffix="
                + URLEncoder.encode(orderStr, StandardCharsets.UTF_8)
                + "#Intent;scheme=alipays;package=com.eg.android.AlipayGphone;end";
    }

}
