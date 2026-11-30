package com.okpay.plugin.jgwsfpay.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * 甲骨文四方通道配置 — 字段名与渠道协议一致。
 */
@Data
public class JgwsfpayConfig implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("mchId") private String mchId;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("wayCode") private String wayCode;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static JgwsfpayConfig from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, JgwsfpayConfig.class,
                "通道配置不完整（缺少 apiUrl/mchId/secretKey/wayCode）",
                c -> blank(c.apiUrl) || blank(c.mchId) || blank(c.secretKey) || blank(c.wayCode));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.mchId = cfg.mchId.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.wayCode = cfg.wayCode.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
