package com.okpay.plugin.jczfpay;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("jczfpay 插件声明契约")
class JczfpayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，只支持支付宝/微信")
    void metadataPassesValidator() {
        var plugin = new JczfpayPlugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("jczfpay", descriptor)).isEmpty();
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay");
        assertThat(descriptor.getCapabilities().getQueryBizTypes()).contains(BizType.T_PAY);
        assertThat(descriptor.getDeclaration().getPayinMethods()).doesNotContain("bank");
    }
}
