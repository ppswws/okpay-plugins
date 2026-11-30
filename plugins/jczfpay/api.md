# 金蟾支付接口（源 jinchan / jinchan2）

来源：`epay-fork/plugins/jinchan`（路径版本1）与 `epay-fork/plugins/jinchan2`（路径版本2）。
两版仅下单路径不同，协议一致；本插件不猜新旧，配置按下单路径选择。

插件配置字段：`apiUrl`（接口地址，可填域名或完整路径）、`mno`（商户号）、`secretKey`（商户密钥）、`code`（支付方式编码）、`version`（下单路径版本 v1/v2/custom）。

## 1. 协议

- 下单/查单：GET
- 通知：POST JSON（兼容表单）
- 签名：去 `sign`、过滤空值与 `"0"`、参数名升序、URL 编码拼接后整体 URL 解码，追加 `&key=密钥`，MD5 小写

## 2. 下单

下单路径按配置选择：

- 版本1：`/api/pay/pay_not_sign`
- 版本2：`/api/pay/payzf_not_gin`
- 自定义：`appurl` 已含完整下单路径

参数：`mno`（商户号）、`orderno`（平台订单号）、`amount`（元，两位小数）、`code`（支付方式编码）、`async_notify_url`、`sign`。

响应：`code` 松散等于 `1` 且 `data.payurl` 非空为成功；否则 `msg` 为失败原因。

## 3. 查单

`GET {origin}/api/index/get_order_info`

参数：`mno`、`orderno`、`sign`。

响应：`code=1` 表示请求成功，`data.status` 才是支付状态：

| status | 含义 |
|---|---|
| 0 | 未支付 |
| 1 | 已支付 |

支付成功还需 `data.orderno` 与本地订单一致、`data.money`（元）与本地实付一致。`data.c_order_sn` 为平台单号。
查单响应无签名，依赖请求签名 + HTTPS + 单号/金额核对。

## 4. 异步通知

POST JSON（兼容表单），字段：`status`、`orderno`、`amount`（元）、`c_orderno`（平台单号）、`sign` 等。

处理：验签 → `status=1` → `orderno` 匹配 → `amount` 匹配 → 二次查单 → 完成订单 → 应答 `success`。

**渠道字段名不一致**：查单返回 `c_order_sn`，异步回调返回 `c_orderno`，不能互读；完成订单时 apiNo 优先取查单 `c_order_sn`，缺失才回退通知 `c_orderno`。

## 5. 与源实现的差异

- 合并 jinchan/jinchan2 为一个插件，按下单路径选择版本。
- 补齐源插件缺失的查单接口与通知二次查单。
- 不支持 bank（仅 alipay/wxpay）。
