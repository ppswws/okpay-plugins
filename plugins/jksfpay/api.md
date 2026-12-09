# 金科四方接口（源 jinkepay）

来源：`epay-fork/plugins/jinkepay`。

插件配置字段：`apiUrl`（接口根地址）、`mchId`（商户号）、`secretKey`（商户密钥）、`productId`（通道类型/产品编码，按配置原样下发）。

## 1. 协议

- 请求：JSON，POST，`Content-Type: application/json`
- 响应：JSON，UTF-8
- 签名：参数名升序、空值跳过，拼 `k=v&...&key=商户密钥`，MD5 小写
- 响应签名位于 `data.sign`，按统一策略本插件响应不验签；异步通知必须验签

## 2. 下单

`POST {apiUrl}/api/v1/pay/unifiedOrder`

请求：`mchId/productId(按配置原样下发)/outTradeNo/amount(分)/reqTime(13位毫秒)/notifyUrl/returnUrl/userIp/sign`。

响应：`code=0` 成功；`data.payUrl` 支付地址；`data.sign` 存在时不参与判定（统一策略响应不验签）。

## 3. 查单

`POST {apiUrl}/api/v1/pay/queryOrder`

请求：`mchId/outTradeNo/reqTime/sign`。

响应：`code=0` 且 `data.state=1` 为支付成功；`data.tradeNo` 平台单号、`data.outTradeNo` 商户单号、`data.amount`（分）。`state`：0 待支付、1 支付成功、2 支付失败、3 未出码、4 异常。

## 4. 异步通知

POST JSON：`mchId/productId/tradeNo/outTradeNo/amount(分)/payAmount/state=1/.../sign`。

处理：验签 → `state=1` → 单号匹配 → 金额（分）匹配 → 服务器二次查单 → 完成订单 → 应答 `SUCCESS`。

## 5. 与源实现的差异

- `productId` 不做数字转换（源实现为 `intval`），字母数字编码按配置原样下发。
- 强制二次查单。
- 本批新增插件统一策略：响应一律不验签（无论是否返回 sign）；异步通知必须验签。
- JSON 数字按 PHP 规则参与验签（`100.0 → 100`）。
- 业务成功但缺支付地址按结果未知（S_WAIT）处理。
