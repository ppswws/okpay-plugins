package com.okpay.plugin.ezfpay2.util;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.okpay.plugin.model.InvokeContext;
import com.okpay.plugin.sdk.ChannelConfig;
import com.okpay.plugin.sdk.ChannelConfigSupport;
import lombok.Data;

/**
 * 易支付2 通道配置 — 字段名与渠道协议一致。
 */
@Data
public class Ezfpay2Config implements ChannelConfig {

    @JsonProperty("apiUrl") private String apiUrl;
    @JsonProperty("pid") private String pid;
    @JsonProperty("secretKey") private String secretKey;
    @JsonProperty("gatewayCode") private String gatewayCode;

    private transient String siteDomain;
    private transient String notifyDomain;
    private transient String goodsName;

    public static Ezfpay2Config from(InvokeContext ctx) {
        var cfg = ChannelConfigSupport.from(ctx, Ezfpay2Config.class,
                "通道配置不完整（缺少 apiUrl/pid/secretKey/gatewayCode）",
                c -> blank(c.apiUrl) || blank(c.pid) || blank(c.secretKey) || blank(c.gatewayCode));
        cfg.apiUrl = cfg.apiUrl.trim().replaceAll("/+$", "");
        cfg.pid = cfg.pid.trim();
        cfg.secretKey = cfg.secretKey.trim();
        cfg.gatewayCode = cfg.gatewayCode.trim();
        return cfg;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
