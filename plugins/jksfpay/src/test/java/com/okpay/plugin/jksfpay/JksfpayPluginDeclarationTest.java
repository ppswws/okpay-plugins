package com.okpay.plugin.jksfpay;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("jksfpay 插件声明契约")
class JksfpayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，能力与声明一致")
    void metadataPassesValidator() {
        var plugin = new JksfpayPlugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("jksfpay", descriptor)).isEmpty();
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay", "bank");
        assertThat(descriptor.getCapabilities().getQueryBizTypes()).contains(BizType.T_PAY);
    }
}
