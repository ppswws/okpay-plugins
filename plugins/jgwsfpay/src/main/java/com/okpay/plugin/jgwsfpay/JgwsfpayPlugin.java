package com.okpay.plugin.jgwsfpay;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.jgwsfpay.handler.JgwsfpayHandler;
import org.pf4j.Extension;

/**
 * 甲骨文四方通道插件。
 */
@Extension
public class JgwsfpayPlugin extends AbstractPaymentChannel {

    private final JgwsfpayHandler handler = new JgwsfpayHandler();

    public JgwsfpayPlugin() {
        super(JgwsfpayPluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onCreate("bank", handler::bank);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}
