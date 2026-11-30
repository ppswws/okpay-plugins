# 亚洲四方接口（源 yzsfpay）

来源：`epay-fork/plugins/yzpay` 与渠道接口文档。

插件配置字段：`apiUrl`（接口根地址）、`mchNo`（商户号）、`secretKey`（商户密钥）、`productId`（产品 ID）。

## 1. 协议

- 下单/查单：POST JSON，`Content-Type: application/json`
- 通知：POST `application/x-www-form-urlencoded`
- 签名：参数名升序、空值跳过，拼 `k=v&...&key=商户密钥`，MD5 大写

## 2. 下单

`POST {apiUrl}/api/pay/unifiedOrder`

请求：`mchNo/mchOrderNo/productId/amount(分)/clientIp/notifyUrl/returnUrl/extParam/reqTime(13位毫秒)/sign`。

响应：`code=0` 成功；`data.payData` 支付地址。文档未说明响应是否必有 `sign`，本插件响应不验签；异步通知必须验签。

## 3. 查单

`POST {apiUrl}/api/pay/query`

请求：`mchNo/mchOrderNo/amount(分)/reqTime[/payOrderId]/sign`。

响应：`code=0` 且 `data.state=2` 为支付成功；`data.payOrderId` 平台单号、`data.mchOrderNo` 商户单号、`data.amount`（分）。

> 源 PHP 不校验查单响应 `data.sign`，本插件保持一致，避免渠道签名口径不一致导致正常查单被拒。

`state`：1 支付中、2 支付成功、3 支付失败、5 测试冲正、6 订单关闭、7 出码失败。
**本插件仅以 `state=2` 作为支付成功**：`state=5` 是测试冲正，不作为实收推进（与源 PHP 一致）。

## 4. 异步通知

POST 表单：`ifCode/createdAt/amount(分)/payOrderId/mchOrderNo/clientIp/successTime/sign/state/reqTime/mchNo/extParam`。

处理：验签 → `state=2` → 单号匹配 → 金额（分）匹配 → 服务器二次查单 → 完成订单 → 应答 `success`（小写）。

## 5. 与源实现的差异

- 通知按文档为 form-urlencoded（源 PHP 只读 `$_POST`，本实现保持）。
- 强制二次查单；查单响应签名不参与判定（与源 PHP 一致）。
- 通知必须验签；查单/下单响应签名不参与判定（文档未说明响应是否必有签名）。
- 业务成功但缺支付地址按结果未知（S_WAIT）处理。
