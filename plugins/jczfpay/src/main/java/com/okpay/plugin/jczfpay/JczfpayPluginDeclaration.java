package com.okpay.plugin.jczfpay;

import com.okpay.plugin.model.InputField;
import com.okpay.plugin.model.PluginDeclaration;

import java.util.List;
import java.util.Map;

/**
 * 金蟾插件声明。
 */
final class JczfpayPluginDeclaration {

    private JczfpayPluginDeclaration() {}

    static PluginDeclaration declaration() {
        return PluginDeclaration.builder()
                .id("jczfpay").name("金蟾支付").link("")
                .payinMethods(List.of("alipay", "wxpay"))
                .config(PluginDeclaration.Config.builder()
                        .fields(Map.ofEntries(
                                Map.entry("apiUrl", InputField.builder().name("接口地址").type("input")
                                        .note("只填域名时按版本补全下单路径；也可直接填写完整下单地址").required(true).build()),
                                Map.entry("mno", InputField.builder().name("商户号").type("input").required(true).build()),
                                Map.entry("secretKey", InputField.builder().name("商户密钥").type("input").required(true).build()),
                                Map.entry("code", InputField.builder().name("支付方式编码").type("input")
                                        .note("渠道提供的 code").required(true).build()),
                                Map.entry("version", InputField.builder().name("下单路径版本").type("select")
                                        .options(Map.of(
                                                "v1", "版本1（/api/pay/pay_not_sign）",
                                                "v2", "版本2（/api/pay/payzf_not_gin）",
                                                "custom", "接口地址已含完整路径（忽略版本）"))
                                        .note("按下单路径选择；接口地址填完整路径时选最后一项").required(true).build())
                        ))
                        .note("支持支付宝、微信。")
                        .build())
                .build();
    }
}
