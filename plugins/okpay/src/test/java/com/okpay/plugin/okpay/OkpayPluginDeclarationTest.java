package com.okpay.plugin.okpay;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("okpay 插件声明契约")
class OkpayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，能力齐全")
    void metadataPassesValidator() {
        var plugin = new OkpayPlugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("okpay", descriptor)).isEmpty();
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay", "bank");
        assertThat(descriptor.getCapabilities().getSubmitBizTypes()).contains(BizType.T_REF);
        assertThat(descriptor.getCapabilities().getQueryBizTypes())
                .contains(BizType.T_PAY, BizType.T_REF);
        assertThat(descriptor.getCapabilities().getNotifyFuncs())
                .contains("notify", "refundnotify");
    }
}
