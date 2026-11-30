# 甲骨文四方接口（源 jgwsfpay）

来源：`epay-fork/plugins/jgwpay`。

插件配置字段：`apiUrl`（接口根地址）、`mchId`（商户号）、`secretKey`（商户密钥）、`wayCode`（通道编码）。

## 1. 协议

- 请求：JSON，POST，`Content-Type: application/json`
- 响应：JSON，UTF-8
- 签名：参数名升序、空值跳过，拼 `k=v&...&key=商户密钥`，MD5 小写

## 2. 下单

`POST {apiUrl}/api/pay/unifiedorder`

请求：`mchId/wayCode/subject/body/outTradeNo/amount(分)/extParam/clientIp/notifyUrl/returnUrl/reqTime(13位毫秒)/sign`。

响应：`code=0` 成功；`data.payUrl` 支付地址；`sign` 为响应顶层字段（按统一策略，本插件响应不验签）。

## 3. 查单

`POST {apiUrl}/api/pay/query`

请求：`mchId/outTradeNo/reqTime/sign`。

响应：`code=0` 且 `data.state=1` 为支付成功；`data.tradeNo` 平台单号、`data.outTradeNo` 商户单号、`data.amount`（分）。`state`：0 待支付、1 支付成功、2 支付失败、3 未出码、4 异常。

## 4. 异步通知

POST JSON：`mchId/tradeNo/outTradeNo/amount(分)/state=1/.../sign`。

处理：验签 → `state=1` → 单号匹配 → 金额（分）匹配 → 服务器二次查单 → 完成订单 → 应答 `SUCCESS`。

## 5. 与源实现的差异

- 强制二次查单。
- 本批新增插件统一策略：响应一律不验签（无论是否返回 sign）；异步通知必须验签。
- JSON 数字按 PHP 规则参与通知验签（`100.0 → 100`）。
- 业务成功但缺支付地址按结果未知（S_WAIT）处理。
