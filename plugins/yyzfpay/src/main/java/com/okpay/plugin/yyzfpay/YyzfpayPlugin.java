package com.okpay.plugin.yyzfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.yyzfpay.handler.YyzfpayHandler;
import org.pf4j.Extension;

/**
 * 雨燕支付通道插件。
 */
@Extension
public class YyzfpayPlugin extends AbstractPaymentChannel {

    private final YyzfpayHandler handler = new YyzfpayHandler();

    public YyzfpayPlugin() {
        super(YyzfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}
