package com.okpay.plugin.jczfpay.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import com.okpay.plugin.sdk.ExpectedFailureException;
import lombok.Data;

import java.net.URI;
import java.util.Locale;

/**
 * 金蟾通道配置 — 字段名与渠道协议一致。
 *
 * <p>{@code version} 只按下单路径命名：v1=pay_not_sign、v2=payzf_not_gin、custom=apiUrl 已含完整路径。</p>
 */
@Data
public class JczfpayConfig implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("mno") private String mno;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("code") private String code;
    @JsonProperty("version") private String version;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;
    private transient String createUrl;
    private transient String queryUrl;

    public static JczfpayConfig from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, JczfpayConfig.class,
                "通道配置不完整（缺少 apiUrl/mno/secretKey/code/version）",
                c -> blank(c.apiUrl) || blank(c.mno) || blank(c.secretKey)
                        || blank(c.code) || blank(c.version));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.mno = cfg.mno.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.code = cfg.code.trim();
        cfg.version = cfg.version.trim().toLowerCase(Locale.ROOT);
        cfg.buildUrls();
        return cfg;
    }

    private void buildUrls() {
        final URI uri;
        try {
            uri = URI.create(apiUrl);
        } catch (IllegalArgumentException e) {
            throw new ExpectedFailureException("接口地址格式无效", e);
        }
        if (uri.getScheme() == null || uri.getHost() == null) {
            throw new ExpectedFailureException("接口地址格式无效");
        }
        var origin = uri.getScheme() + "://" + uri.getHost()
                + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
        var path = uri.getPath();
        var hasPath = path != null && !path.isBlank() && !"/".equals(path);

        if ("custom".equals(version)) {
            if (!hasPath) throw new ExpectedFailureException("接口地址缺少完整下单路径");
            createUrl = apiUrl;
        } else {
            var suffix = switch (version) {
                case "v1" -> "/api/pay/pay_not_sign";
                case "v2" -> "/api/pay/payzf_not_gin";
                default -> throw new ExpectedFailureException("未知下单路径版本[" + version + "]");
            };
            createUrl = hasPath ? apiUrl : apiUrl + suffix;
        }
        queryUrl = origin + "/api/index/get_order_info";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
