# XXPay 四方接口（okpay 插件抄录）

来源：`epay-fork/plugins/xxpay`（旧版）与 `epay-fork/plugins/xxpay2`（新版/二开）源码。
两版协议一致，差异仅：新版下单多传 `appId`（源 `appsecret`），回调金额字段由 `income` 改为 `amount`。
本插件合并两版：`appId` 可空，填了才传；通知金额兼容 `income`/`amount`。

插件配置字段：`apiUrl`（接口根地址）、`mchId`（商户号）、`secretKey`（商户密钥）、`productId`（支付产品ID）、`appId`（应用ID，可选）。

## 1. 协议

- 请求：`application/x-www-form-urlencoded`，POST
- 响应：JSON，UTF-8
- 签名：参数名 ASCII 升序，跳过空值，拼 `k=v&...&key=商户密钥`，MD5 大写

## 2. 下单

`POST {appurl}/api/pay/create_order`

| 字段 | 必填 | 说明 |
|---|---|---|
| mchId | 是 | 商户号 |
| appId | 否 | 应用 ID（源新版 `appsecret`，留空不传） |
| productId | 是 | 支付产品 ID（源 `appmchid`） |
| mchOrderNo | 是 | 平台订单号 |
| amount | 是 | 金额，单位分 |
| currency | 是 | 固定 `cny` |
| notifyUrl | 是 | 异步通知地址 |
| returnUrl | 是 | 同步跳转地址 |
| subject/body | 是 | 商品名 |
| reqTime | 是 | `yyyyMMddHHmmss` |
| version | 是 | 固定 `1.0` |
| sign | 是 | 见 §1 |

响应：`retCode=0` 成功，`payUrl` 支付地址；其他 `retMsg` 为失败原因。

## 3. 查单

`POST {appurl}/api/pay/query_order`

请求：`mchId/mchOrderNo/reqTime/version/sign`。

响应：`retCode=0` 为查询成功；`status=2/3` 为已支付；`mchOrderNo`、`amount`（分）、`payOrderId`、`channelUser`。

支付成功判定：`retCode=0 && status∈{2,3}`；本插件还要求 `mchOrderNo` 与本地订单一致、`amount` 等于本地实付。

## 4. 异步通知

POST 或 GET，字段：

| 字段 | 说明 |
|---|---|
| mchId | 商户号 |
| mchOrderNo | 平台订单号 |
| status | `2`/`3` 支付成功 |
| payOrderId | 渠道订单号 |
| income | 旧版实付金额（分） |
| amount | 新版订单金额（分） |
| channelUser | 买家标识 |
| sign | 签名 |

处理：验签 → `status∈{2,3}` → 单号匹配 → 金额匹配（`income`/`amount` 同时存在时必须一致）→ 服务器二次查单 → 完成订单 → 应答 `success`。

## 5. 与源实现的差异

- 不区分新旧版本，`appId` 可空。
- 二次查单为强制步骤；查单不通过不落单。
- 业务成功但未返回 `payUrl` 按结果未知（S_WAIT）处理，不判创建失败。
