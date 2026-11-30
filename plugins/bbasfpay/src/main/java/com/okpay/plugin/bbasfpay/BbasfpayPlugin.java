package com.okpay.plugin.bbasfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.bbasfpay.handler.BbasfpayHandler;
import org.pf4j.Extension;

/**
 * BBA 四方通道插件。
 */
@Extension
public class BbasfpayPlugin extends AbstractPaymentChannel {

    private final BbasfpayHandler handler = new BbasfpayHandler();

    public BbasfpayPlugin() {
        super(BbasfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}
