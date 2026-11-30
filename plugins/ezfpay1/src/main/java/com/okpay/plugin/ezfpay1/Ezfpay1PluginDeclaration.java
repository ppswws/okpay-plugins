package com.okpay.plugin.ezfpay1;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * 易支付1 插件声明。
 */
final class Ezfpay1PluginDeclaration {

    private Ezfpay1PluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("ezfpay1").name("易支付1").link("")
                .payinMethods(List.of("alipay", "wxpay"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("mid", InputField.builder().name("商户号").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("channelCode", InputField.builder().name("通道编码").type("input")
                                        .note("渠道提供的通道编码").required(true).build())
                        ))
                        .note("支持支付宝、微信。")
                        .build())
                .build();
    }
}
