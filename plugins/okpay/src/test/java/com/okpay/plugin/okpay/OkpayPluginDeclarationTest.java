package com.okpay.plugin.okpay;

import com.okpay.plugin.PluginDescriptorValidator;
import com.okpay.plugin.enums.BizType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("okpay 插件声明契约")
class OkpayPluginDeclarationTest {

    @Test
    @DisplayName("descriptor 通过统一校验器，仅保留支付能力")
    void metadataPassesValidator() {
        var plugin = new OkpayPlugin();
        var descriptor = plugin.descriptor();

        assertThat(PluginDescriptorValidator.validate("okpay", descriptor)).isEmpty();
        assertThat(descriptor.getCapabilities().getCreateMethods())
                .containsExactlyInAnyOrder("alipay", "wxpay", "bank");
        assertThat(descriptor.getCapabilities().getSubmitBizTypes()).isEmpty();
        assertThat(descriptor.getCapabilities().getQueryBizTypes()).containsExactly(BizType.T_PAY);
        assertThat(descriptor.getCapabilities().getNotifyFuncs()).containsExactly("notify");
    }
}
