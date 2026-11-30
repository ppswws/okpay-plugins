package com.okpay.plugin.yzsfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.yzsfpay.handler.YzsfpayHandler;
import org.pf4j.Extension;

/**
 * 亚洲四方通道插件。
 */
@Extension
public class YzsfpayPlugin extends AbstractPaymentChannel {

    private final YzsfpayHandler handler = new YzsfpayHandler();

    public YzsfpayPlugin() {
        super(YzsfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}
