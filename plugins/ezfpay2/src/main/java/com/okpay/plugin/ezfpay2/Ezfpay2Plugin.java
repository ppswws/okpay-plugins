package com.okpay.plugin.ezfpay2;

import com.okpay.plugin.AbstractPaymentChannel;
import com.okpay.plugin.enums.BizType;
import com.okpay.plugin.ezfpay2.handler.Ezfpay2Handler;
import org.pf4j.Extension;

/**
 * 易支付2 通道插件。
 */
@Extension
public class Ezfpay2Plugin extends AbstractPaymentChannel {

    private final Ezfpay2Handler handler = new Ezfpay2Handler();

    public Ezfpay2Plugin() {
        super(Ezfpay2PluginDeclaration.declaration());
        onCreate("alipay", handler::alipay);
        onCreate("wxpay", handler::wxpay);
        onNotify("notify", handler::notify);
        onQuery(BizType.T_PAY, handler::query);
    }
}
