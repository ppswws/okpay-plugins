package com.okpay.plugin.ezfpay2;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * 易支付2 插件声明。
 */
final class Ezfpay2PluginDeclaration {

    private Ezfpay2PluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("ezfpay2").name("易支付2").link("")
                .payinMethods(List.of("alipay", "wxpay"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("接口根地址，必须以 http:// 或 https:// 开头").required(true).build()),
                                Map.entry("pid", InputField.builder().name("商户ID").type("input")
                                        .note("即文档中的 Access ID").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("gatewayCode", InputField.builder().name("网关代码").type("input")
                                        .note("渠道提供的 type").required(true).build())
                        ))
                        .note("支持支付宝、微信。")
                        .build())
                .build();
    }
}
