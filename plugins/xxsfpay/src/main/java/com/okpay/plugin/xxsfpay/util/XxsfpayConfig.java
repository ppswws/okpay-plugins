package com.okpay.plugin.xxsfpay.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * XXPay 通道配置 — 字段名与渠道协议一致。
 */
@Data
public class XxsfpayConfig implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("mchId") private String mchId;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("productId") private String productId;
    /** 可选应用 ID：旧版不传，新版/二开需要时填写。 */
    @JsonProperty("appId") private String appId;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static XxsfpayConfig from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, XxsfpayConfig.class,
                "通道配置不完整（缺少 apiUrl/mchId/secretKey/productId）",
                c -> blank(c.apiUrl) || blank(c.mchId) || blank(c.secretKey) || blank(c.productId));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.mchId = cfg.mchId.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.productId = cfg.productId.trim();
        cfg.appId = cfg.appId == null ? "" : cfg.appId.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
