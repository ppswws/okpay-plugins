# OK支付接口（源 okpay）

来源：`epay-fork/plugins/okpay` 与 OKPay 商户接口文档（本地 `docs/api.html`）。

插件配置字段：`apiUrl`（接口根地址）、`merchantId`（商户号）、`secretKey`（商户密钥）、`productId`（支付产品 ID）。

## 1. 协议

- 请求/通知：JSON，UTF-8
- 签名：参数名升序、空值跳过，拼 `k=v&...&key=商户密钥`，MD5 小写
- 响应信封：`{code, message, data, timestamp}`；`code=0` 为业务成功
- 响应 `data.sign` 覆盖 data 内除 sign 外全部字段

## 2. 支付

### 下单

`POST {apiUrl}/api/pay/unifiedorder`

请求：`merchantId/productId/subject(≤64字符)/outTradeNo/amount(分)/clientIp/notifyUrl/returnUrl/reqTime(秒)/sign`。

响应：`code=0`，`data.payUrl` 收银台地址；`data.sign` 必须验签（缺失/失败按 S_WAIT）。

### 查单

`POST {apiUrl}/api/pay/query`，请求 `merchantId/outTradeNo/reqTime/sign`。响应 `code=0` 时 `data.sign` 必须验签。

`data.status`：`1` 支付成功；其余（0/-1/-2/-3/2/3）一律 `S_WAIT`。

### 支付通知

JSON：`merchantId/tradeNo/outTradeNo/apiTradeNo/amount(分)/param/status=1/buyer/successTime/sign`。

处理：验签 → `status=1` → 单号匹配 → 金额（分）匹配 → 二次查单 → 完成订单（apiNo=`tradeNo`）→ 应答 `success`（仅 success/Success/SUCCESS 有效，用 `success`）。

## 3. 退款

### 退款申请

`POST {apiUrl}/api/refund/apply`

请求：`merchantId/outTradeNo(原支付平台单号)/outRefundNo(退款单号)/amount(分)/notifyUrl/reqTime/sign`。
`notifyUrl` 使用宿主 `/pay/refundnotify/{refundNo}`（R 前缀），确保宿主能带退款快照进插件。

响应：`code=0`；`data.status`：1 成功、0 处理中、-1 失败；`data.sign` 必须验签；`data.outRefundNo`/`data.amount` 存在时与本地核对。
业务码 9999/11/5007 → `S_FAIL`；10/12/未知 → `S_WAIT`。

### 退款查询

`POST {apiUrl}/api/refund/query`，请求 `merchantId/outRefundNo/reqTime/sign`。
`data.status`：1 → `S_OK`、-1 → `S_FAIL`、0/其他 → `S_WAIT`；`data.sign` 必须验签。

### 退款通知

JSON：`merchantId/refundNo/outRefundNo/tradeNo/outTradeNo/amount(分)/status(1/-1)/apiRefundNo/finishedTime/sign`。

处理：验签 → 退款单号/金额/原订单号校验 → `status=1` 成功、`-1` 失败、其他处理中 → 推进退款 → 应答 `success`。

## 4. 与源实现的差异

- 支付通知补二次查单。
- 退款通知地址改用退款单号路由（源 PHP 用订单号，宿主无法带退款快照）。
- 退款状态映射收敛到 `S_OK/S_FAIL/S_WAIT` 三态；业务码 9999/11/5007 为明确失败。
