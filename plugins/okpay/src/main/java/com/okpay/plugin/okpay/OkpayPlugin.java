package com.okpay.plugin.okpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.okpay.handler.OkpayHandler;
import org.pf4j.Extension;

/**
 * OK支付通道插件。
 */
@Extension
public class OkpayPlugin extends AbstractPaymentChannel {

    private final OkpayHandler handler = new OkpayHandler();

    public OkpayPlugin() {
        super(OkpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}
