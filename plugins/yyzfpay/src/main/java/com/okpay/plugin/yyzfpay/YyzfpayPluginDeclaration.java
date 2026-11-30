package com.okpay.plugin.yyzfpay;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * 雨燕支付插件声明。
 */
final class YyzfpayPluginDeclaration {

    private YyzfpayPluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("yyzfpay").name("雨燕支付").link("")
                .payinMethods(List.of("alipay", "wxpay"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("mchId", InputField.builder().name("商户ID").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("channelCode", InputField.builder().name("通道编码").type("input")
                                        .note("渠道提供的 channel_code").required(true).build())
                        ))
                        .note("支持支付宝、微信。")
                        .build())
                .build();
    }
}
