# okpay-plugins 插件开发指南

本文是通道插件的开发准则（支付成功判定铁律、支付流程、S_FAIL / S_WAIT、`lockCreate` 用法）。新增插件必须先读 §0。
仓库构建、目录结构、发布流程见仓库根 `README.md`。

核心结论：**pay_url 是入口，ext 是“渠道是否已经请求并拿到可缓存支付数据”的唯一判据；渠道成功数据必须经 `Sdk.lockCreate` 写入 ext，失败/本地错误不得伪造 ext。**

## 0. 铁律：支付成功判定（T_PAY，新增插件第一优先）

> 本节是资金安全的硬约束。详细判定分层见 §3，`S_OK` / `S_FAIL` / `S_WAIT` 边界见 §4，宿主处理见 §5。

### 0.1 异步通知（notify）

1. **验签先行**：渠道通知必须有签名/可验证证书；缺签名或验签失败 → 返回非 success（如 `Notify.fail`），不得解析业务字段、不得推进。
2. **解析成功**：通知报文缺失、不可解析、关键字段缺失 → 返回非 success。
3. **只认文档支付态**：只有渠道文档明确的支付成功态才进入下一步；未支付/处理中/关闭/撤销/未知/业务码缺失一律不推进。**禁止兜底判定。**
4. **订单号匹配**：通知里的商户订单号必须等于当前订单号；不一致 → 非 success。
5. **金额匹配**：通知金额必须存在、可解析、且等于本地订单金额；缺失/非法/不符 → 非 success。**不得条件化跳过。**
6. **完成顺序**：以上全部通过 → `Sdk.completeOrderOk` → 完成成功后才返回渠道成功应答（如 `success`）。完成异常/失败 → 返回非 success 让渠道重试；**禁止先 ack 成功再补单。**
7. **非成功状态**：支付订单没有失败终态；非成功状态不得调用完成接口，不得用 `S_FAIL`；按渠道语义 ack 或返回失败重试，但不得推进。

### 0.2 查单（query T_PAY）

1. 超时/断连/空响应/不可解析/渠道有响应签名时验签失败/业务错误/未知状态 → `S_WAIT`，**不得 `S_OK`**。
2. 只有文档支付态才 `S_OK`；HTTP 200、解析成功、业务码成功都不是支付成功；**禁止 default/兜底映射成功。**
3. 响应带订单号/金额时，应与本地订单比对；不一致 → `S_WAIT`（加强项，建议所有新插件实现）。
4. 支付查单不使用 `S_FAIL`；只有 `S_OK` 才允许宿主完成订单。
5. 异常在插件内统一转 `S_WAIT`；**禁止 catch 后返回 `S_OK`**。

### 0.3 宿主侧信号

- `NotifyResponse.Ok` 只是 HTTP 应答，不代表支付成功；只有 `completeBiz(S_OK)` 才推进订单。
- `S_OK` 必须带非空 `apiNo`；业务单号必须与当前调用上下文一致；插件/通道归属必须匹配。
- **插件完成订单的唯一入口是异步通知**：只能在 notify 入口调用 `completeBiz`；**不能在查单（query）入口里额外调用 `completeBiz` 来完成订单**。create/query/submit/page 等入口调用会被宿主拒绝。
- **查单与人工补单**：查单完成应返回 `BizResult(S_OK)`，由宿主推进；人工补单走运维接口。
- 插件不得直接改订单状态、不得手写 `pay_url` / `ext`。

## 1. 两个字段

| 字段 | 谁写 | 含义 |
|---|---|---|
| `pay_url` | 宿主 `OrderService` | 商户/用户可打开的支付入口。渠道直跳时是渠道收银台 URL；本地中转/HTML/JSON/QR 时是宿主 `/pay/cashier/{tradeNo}`（固定入口，不按支付方式拼） |
| `ext` | SDK `lockCreate`/`lockOrderExt` | 渠道成功响应后缓存的支付载荷（跳转地址、HTML/JSON 数据、二维码 URL 等） |

- `ext` **只在成功载荷时写入**；failed 载荷、异常、本地/配置/OAuth 失败都不写 ext（只写请求轨迹）。
- `ext` 非空 = 之前已有一次渠道请求成功并缓存了支付数据；收银台直接复用，不再请求渠道。
- `ext` 为空不等于“没有入口”——JSPay/JSAPI 等本地中转页在用户进入特定环境前，ext 本来就是空的。
- 订单已非待支付（如已 `-2`）时，成功回执也不再写 ext：宿主拒绝并记 WARN；`-2` 不可复活。
- 不要用 `pay_url` 反推渠道是否请求过；判断渠道交互看 ext。

## 2. 支付流程形态

| 形态 | 是否请求渠道 | ext | pay_url | create 返回 |
|---|---|---|---|---|
| 渠道收银台直跳（渠道说明可直接跳转） | 是（`lockCreate`） | `jump -> url` 等载荷 | 渠道 URL | `Redirect` |
| 渠道返回 HTML/JSON/二维码 URL，由我们页面展示 | 是（`lockCreate`） | 页面载荷 | 宿主 `/pay/cashier/{tradeNo}` | `Page/Html/Json` |
| 本地中转页，尚未请求渠道（JSPay/JSAPI 需先拿 openid/user_id） | 否 | 空 | 宿主 `/pay/cashier/{tradeNo}` | `Page/Html/Json` |
| 用户在目标环境进入中转页后才请求渠道 | 是（收银台重走 create，内部 `lockCreate`） | 页面载荷 | 已有本地 pay_url | 页面 |
| OAuth 跳转（只拿身份，不请求支付） | 否 | 空 | OAuth URL | `Redirect` 或页面 |
| 渠道有响应且可解析、业务码非成功（明确业务拒绝/失败） | 是 | 空（失败只写轨迹） | 可能已有本地 pay_url | `S_FAIL`（`Pages.fail`） |
| 渠道超时/网络/不可解析/同步验签失败/配置/OAuth 失败 | 尝试过但无可用数据 | 空 | 可能已有本地 pay_url | `S_WAIT`（抛预期异常） |

### 收银台重入（SDK 固定，不由插件实现）

`PaymentChannel.CASHIER_FUNC`（`/pay/cashier/{tradeNo}`）由 `AbstractPaymentChannel` 固定注册：

```
ext 非空 → Sdk.cachedPage(ctx)          // 渠道数据已固化，直接还原
ext 为空 → create(ctx)                  // 渠道尚未请求，按当前浏览器环境重走建单
```

插件只实现 `create`，**不要注册/实现 cashier**。`create` 必须对同一份上下文做到：

- 不在目标环境（如 PC 打开公众号支付）→ 返回二维码中转页；
- 在目标环境但无身份（微信内无 `code`/`auth_code`）→ 返回 OAuth 跳转；
- OAuth 回跳带上 `code`/`auth_code` → 兑换用户标识 → 请求渠道 → `lockCreate` 写 ext → 返回支付页；
- 渠道请求失败/超时 → `S_WAIT`（`ExpectedFailureException`/`ResultUnknownException`），不伪造页面。

以微信 JSPay 为例的完整链路：

1. 首次建单：`create` 返回二维码中转页，`ext` 为空，`pay_url=/pay/cashier/{tradeNo}`。
2. PC/非微信打开：出二维码，用户手机扫码。
3. 手机微信打开收银台（无 `code`）：`create` 返回 OAuth 授权跳转。
4. OAuth 回跳 `/pay/cashier/{tradeNo}?code=...`：基类看到 `ext` 为空，重走 `create`；插件兑换 openid、请求渠道、写 ext、返回 `wxpay_jspay` 页面。
5. 再次打开收银台：`ext` 非空，基类直接还原页面，不再请求渠道。

**这是中转支付页的主链路，不是兜底分支。** 任何“收银台只重建本地页、不继续建单”的实现都会让 OAuth 回跳停在半路（线上表现：`插件返回空结果` / `渠道处理暂时不可用`，`buyer_id` 已落库但 `ext` 为空、无渠道报文）。

### 身份门禁（可选）

渠道**不要求**用户身份也能下单的方式（如支付宝当面付扫码/订单码/手机H5），如果业务需要“付款前先风控”，可以在插件配置里提供一个开关（参照：alipay 的 `force_identity`）。开启后，在该方式的 `create` 里**先取身份、再请求渠道**：

0. **身份来源（硬前提）**：
   - **微信公众号**：平台统一公众号首层（系统配置时）只做 buyer 记录 + 风控，随后通道自己的公众号 OAuth 取支付 openid；通道有自己的公众号也要走首层。
   - **支付宝官方插件**：网页 `user_id` 流程优先平台统一网页应用（`payment.alipay.oauth_web`），由插件用 `ConfigSnapshot` 下发的全局应用凭证**直连支付宝 OAuth**（redirect_uri=收银台），未配置才回退通道自己的支付宝应用 OAuth；身份同时用于风控和 JSPAY 支付。
   - **三方支付宝插件**：通道配置是聚合商凭据，不是支付宝应用；强制身份使用**平台统一的支付宝网页应用/中转**（固定回调域）。未配置全局网页应用时，`force_identity` 忽略该功能、直接下单（不做身份获取），不调用 `/oauth/aliweb`。上游支付不要求二次 OAuth；上游接受 `buyer_id` 时可回传平台 `user_id`。
   - **小程序支付环境**：官方插件当前使用全局/通道应用直连（小程序端把 `auth_code` 交收银台）；平台统一小程序应用对三方后续小程序支付也可用（当前未接入）。强制获取用户标识/网页 buyer 一律走网页应用；不需要 buyer 的支付方式直接下单。与 epay 的差异仅商户自带小程序身份（`sub_openid`/`sub_appid`）未实现，暂不接入。
1. **商户 API 建单 / 桌面 / 普通浏览器**：返回本地中转页（二维码内容 = 身份授权地址：官方插件直连全局网页应用时为支付宝 `openauth.alipay.com/...`，三方插件为宿主 `/oauth/aliweb`，未配置全局时为通道应用支付宝授权地址），`ext` 保持空；不请求渠道。移动端页面可用 `alipays://` 直接拉起授权页。
2. **目标 App 内无身份**：返回 OAuth 授权跳转；官方直连/通道兜底路径回跳收银台带 `auth_code`，由 SDK 兑换身份；三方插件经宿主 `/oauth/aliweb` 时由宿主消费 `auth_code` 并回跳 `oauth_done=1`（SDK 的 `OAuthHelper` 内部已落 buyer + 黑名单）。
3. **门禁通过后才 `lockCreate` 请求渠道**；`pay_url` 始终是本地收银台，渠道地址只进 ext。
4. **失败关闭**：OAuth/配置失败按 `S_WAIT`，黑名单/拦截直接失败页；两者都不得调用渠道。
5. **不做门禁**：渠道 API 本身强制 buyer 的方式（当面付JS/JSAPI/微信 JSAPI）走正常身份流程、不设开关；不经我们页面的方式（APP 直开、商户直连）没有门禁入口。
6. **产品与展示分离**：不要为了给非目标环境出码而调用一个未启用的渠道产品。实例：只开当面付JS 的 PC 端应返回本地中转码，扫码进支付宝后再走 JSPAY，而不是调用未启用的 `precreate`（当面付扫码）。
7. **桌面 Page 不做门禁**：桌面浏览器 OAuth + 支付会两次扫码；需要桌面身份时用“当面付优先”（需已开启当面付扫码/订单码）把桌面降级成扫码入口。

#### 平台支付宝网页应用 OAuth 中转（三方 / 官方插件网页身份）

- **系统配置**：`payment.alipay.oauth_web`（JSON：`appid` / `private_key` / `is_prod`；不含 `identity`；固定 user_id 优先、缺失回退 open_id；user_id 账号级（2088）但新商户可能不返回；open_id 是应用级标识，需在支付宝开放平台启用 openid 配置。官方插件网页支付要求 `user_id`；网页应用的 `open_id` 仅适用于只做风控的门禁。小程序/JSAPI 的 `open_id` 由 `oauth_mini` 部分说明（需应用与小程序关联、`op_app_id` 同源））。管理后台「支付宝 OAuth」组；官方插件直连时授权回调域需覆盖各通道前端域（cashier）；三方插件仍用 `/oauth/aliweb`，回调域为 `payment.gateway`。官方插件的全局应用凭证随 `ConfigSnapshot` 下发到插件进程内（仅内存、不写日志、不下发浏览器）。
- **插件侧**：三方插件用 `OAuthHelper.buildAlipayWebBrokerAuthUrl(ctx, cashierUrl, tradeNo)` 生成宿主中转地址（`gatewayDomain/oauth/aliweb?redirect_uri=...&state=...`）；未配置全局网页应用时忽略 `force_identity`、直接下单，不调用本入口。官方插件用 `OAuthHelper.buildAlipayWebPayAuthUrl(ctx, channelAppId, channelIsProd, cashierUrl, tradeNo)` 直连（有全局用全局，否则通道应用）。
- **宿主链路**：
  1. 三方插件中转页 → `GET /oauth/aliweb?redirect_uri=<cashier>&state=<tradeNo>`；
  2. 无 `auth_code` → 302 到支付宝网页应用 `publicAppAuthorize`（`payment.alipay.oauth_web`，`auth_base`），回调回 `/oauth/aliweb` 并携带原 `redirect_uri`/`state`；
  3. 有 `auth_code` → 兑换身份（user_id 优先，缺失回退 open_id）→ `OrderRiskService` 落 buyer + 黑名单 → 302 回 cashier，追加 `oauth_done=1`；
  4. 插件门禁看到 buyer 已存在，继续渠道下单；黑名单命中停在 `/pay/result/{tradeNo}`。
- **官方 Alipay 插件网页/小程序 `user_id` 流程优先全局应用直连**（未配置才回退通道应用）；身份固定 user_id 优先、缺失回退 open_id，官方 JSPAY 最终必须 user_id（open_id 仅适用于只做风控的门禁）。`payment.alipay.oauth_mini` 服务 JSAPI 直连（官方当前使用；三方后续小程序支付可接入）；商户自带小程序身份（`sub_openid`/`sub_appid`）未实现。
- **上线顺序**：先在管理后台配置 `payment.alipay.oauth_web`，并在支付宝网页应用配置回调域 `payment.gateway`；再接入具体三方插件的门禁。

自检：

- 门禁前渠道调用为 0（mock 渠道客户端断言）；
- 关闭开关时与原行为一致；
- 重复扫码不重复建单（`lockCreate`/ext）；
- 中转页二维码不是渠道地址，渠道地址只在门禁通过后产生。

## 3. 术语与判定层级（必读）

> 为了避免把“HTTP 成功”“解析成功”当成“业务成功”，四层必须分开判断。

### 3.1 四个层级

| 层级 | 定义 | 说明 |
|---|---|---|
| 请求成功 | 我方已向渠道发出最终请求，并收到 HTTP 应答（无超时/连接失败/中断） | 只说明请求到达渠道且有应答，不代表业务受理/成功 |
| 响应成功 | HTTP 状态码 2xx | 只说明渠道网关正常返回；4xx/5xx 也可能带可解析业务报文，不能仅凭 HTTP 判业务失败 |
| 解析成功 | 响应体能解析为渠道业务报文，且验签通过 | 只说明报文可读、可信，可以进入业务分类 |
| 业务成功态 | 业务码/状态等于渠道文档定义的成功码/成功状态 | 只有这一层才是 `S_OK` |

**请求成功 + 响应成功 + 解析成功 = 拿到了“可分类的业务报文”，仍然不是成功态。**
必须再比对业务成功码/状态，才是真正成功。

### 3.2 判定顺序

1. 最终渠道请求之前的准备失败（配置/OAuth/openid/本地参数）→ `S_WAIT`（尚未请求渠道）。
2. 请求发出但传输失败/超时/中断 → `S_WAIT`（是否受理未知）。
3. 有响应但不可解析/验签失败 → `S_WAIT`（报文不可信）。
4. 可解析、业务码/状态明确非成功 → `S_FAIL`（支付订单的查单/回调除外，见 3.3）。
5. 可解析、业务码/状态=文档成功态 → `S_OK`。
   - 建单：直接信任支付数据，不再逐字段校验 `rc_Result`/`code_url`/`qr_code`/`prepay_id`/`pay_info`。
   - 查单/通知：按成功状态推进；成功态缺关键状态字段属于渠道违约，不能当成功推进。
6. 业务码缺失/无法识别时，按各渠道建单表处理，但绝不能当作成功态。

### 3.3 真正成功态（按订单类型）

#### 支付订单

| 阶段 | 成功态 | 非成功态 |
|---|---|---|
| 建单 | 渠道建单业务成功码（见 3.4） | 业务码非成功 → `S_FAIL`；请求前准备/传输/不可解析/验签失败 → `S_WAIT` |
| 支付结果（查单/回调） | 渠道支付成功状态（见 3.4） | 支付订单查单/回调不使用 `S_FAIL`；未支付/不存在/关闭/处理中/未知 → `S_WAIT` |

#### 退款订单

| 结果 | 状态 |
|---|---|
| 成功 | 渠道退款成功状态（见 3.4） |
| 失败 | 渠道文档明确失败状态（见 3.4） |
| 其他 | 处理中/未知/非明确失败 → `S_WAIT` |

#### 付款订单

| 结果 | 状态 |
|---|---|
| 成功 | 渠道付款成功状态（见 3.4） |
| 失败 | 渠道文档明确失败状态（见 3.4） |
| 其他 | 处理中/未知/非明确失败 → `S_WAIT` |

### 3.4 各渠道成功态速查

| 渠道 | 建单成功态 | 支付结果成功态 | 退款成功/失败 | 付款成功/失败 |
|---|---|---|---|---|
| joinpay | `ra_Code=100` | 通知 `r6_Status=100`；查单 `ra_Status=100` | 成功 `ra_Status=100`；失败 `101`；其他 `S_WAIT` | 成功 `status=205`；失败 `204/208/214`；其他 `S_WAIT` |
| alipay | `code=10000` | `trade_status=TRADE_SUCCESS/TRADE_FINISHED` | 成功 `refund_status=REFUND_SUCCESS`；文档无明确退款失败通知状态 → 非成功 `S_WAIT` | 成功 `status=SUCCESS`；失败 `FAIL/REFUND`；其他 `S_WAIT` |
| helipay | `rt2_retCode=0000` | 通知 `rt4_status=SUCCESS`；查单 `rt7_orderStatus=SUCCESS` | 成功 `rt5_status/rt8_orderStatus=SUCCESS`；失败 `FAIL/CLOSE`；其他 `S_WAIT` | 成功 `rt7_orderStatus=SUCCESS`；失败 `FAIL/REFUND`；其他 `S_WAIT` |
| sumapay | `result=00000` | 通知/查单 `status=2`；`status=3`/其他 `S_WAIT` | 成功 `refundResult=0`；失败 `1`；其他 `S_WAIT` | 当前无付款提交/查单实现（以能力声明为准） |
| epay | `code=1/200` | 查单 `code=1/200` | 以插件能力声明为准 | 以插件能力声明为准 |
| wxpay | HTTP 2xx + 可解析验签（v3 无业务码） | `trade_state=SUCCESS`；`REFUND` 及其他一律 `S_WAIT`（`REFUND` 不向 payment 传递支付成功信号） | 成功 `refund_status=SUCCESS`；失败 `CLOSED`；`PROCESSING/ABNORMAL` `S_WAIT` | 当前无付款提交/查单实现（以能力声明为准） |

> 表中只列当前实现已接入的状态；未列出的状态一律不推进：支付订单查单/回调 `S_WAIT`，退款/付款 `S_WAIT`（只有明确失败才 `S_FAIL`）。

### 3.5 常见误解（AI 容易犯）

1. **把 HTTP 200 / 解析成功当成功态**：错。它们只说明拿到了可读报文，业务码/状态才是成功态判据。
2. **把“请求成功且响应成功且解析成功”当 `S_OK`**：错。还必须业务码/状态=文档成功码。
3. **成功态下再逐字段核验支付数据**：错。建单业务成功码后，直接信任 `rc_Result`/`code_url`/`qr_code`/`prepay_id`/`pay_info` 可用；不要为“成功但缺支付数据”新增 `S_FAIL`/`S_WAIT` 分支。
4. **把业务码非成功当“响应成功”继续**：错。例如 joinpay `ra_Code=101` 是业务非成功 → `S_FAIL`，不是 `S_OK`，也不是 `S_WAIT`。
5. **把请求前准备失败当 `S_FAIL`**：错。配置/OAuth/openid/本地参数失败尚未请求渠道 → `S_WAIT`。
6. **把支付订单查单/回调的非成功当 `S_FAIL`**：错。支付订单没有失败终态；非成功一律 `S_WAIT`。
7. **把退款/付款的“处理中/未知”当 `S_FAIL`**：错。只有渠道文档明确失败才 `S_FAIL`，其余 `S_WAIT`。
8. **通知 success 应答过早**：成功态通知缺关键状态/金额/单号时，不得 ack 成功；应拒绝让渠道重试（具体字段以各渠道成功态契约和现有实现为准）。

> 本节是判定口径。若现有实现仍把“成功态后的支付数据缺失”当作业务分支，应按本节收敛；是否修改另开专项，不在本文档任务内改代码。

## 4. 什么时候用哪个状态

### S_OK

- 只有渠道明确成功：支付成功、退款成功、付款成功。
- 订单查单/回调：只有明确成功才返回 `S_OK`。
- “成功”的判定见 §3：HTTP 200 / 解析成功不等于成功态，必须业务码/状态=文档成功码。

### S_FAIL

只允许以下场景：

1. **建单/`lockCreate` 内**：渠道有响应且可正常解析，业务码明确非成功（明确业务拒绝/失败）。成功态下支付数据按渠道成功态信任，不作为本分支。
2. **退款/付款提交/查单/回调**：渠道业务上明确“退款失败/付款失败”；查单“订单不存在”只有在渠道文档明确其语义为失败时才可映射 `S_FAIL`，否则 `S_WAIT`。
3. **订单创建**：`PageOutcome.Failed`（建单阶段等价 `S_FAIL`）。建单失败看 ext：ext 为空 → `-2`；ext 非空则保持 `0` 并按已有入口返回。create 失败时 pay_url 尚未写入；成功建单必然有 pay_url（本地中转页也有），不能用 pay_url 反推渠道是否请求过。

**解析先行**：HTTP 状态不是业务成败判据。先解析响应体（含 4xx/5xx）；能解析且验签通过 → 按渠道业务码分类；无法解析才按 HTTP 状态归 `S_WAIT`；超时/断连无响应仍 `S_WAIT`。SDK 不提供 `HttpResponse.isSuccess` 包装；仅二进制（图片/证书下载）、空响应（如 204 DELETE）等无业务报文场景在调用点就地按状态码判断。

各渠道建单的 S_FAIL 口径：

| 渠道 | S_FAIL | S_WAIT（同一次响应） |
|---|---|---|
| joinpay | `ra_Code != 100`（明确业务码） | 空/坏 JSON、验签失败、超时/网络 |
| alipay | 可解析且 `!ok()`（明确业务码） | 空/坏 JSON、验签失败、超时/网络 |
| epay | 可解析且业务码非成功 | 空/坏 JSON、无业务码、超时/网络 |
| helipay | `rt2_retCode != 0000` | 空/坏 JSON、验签失败、超时/网络 |
| sumapay | 下单非 `00000`（含 `00001`/未知/空码） | 空/坏 JSON、验签失败、超时/网络 |
| wxpay | 解析出的业务码（如 `PARAM_ERROR`/`ORDER_CLOSED`/`OUT_TRADE_NO_USED`） | `SYSTEM_ERROR`/`SYSTEMERROR`/`SERVICE_UNAVAILABLE`/`FREQUENCY_LIMITED`/`RATELIMIT_EXCEEDED`/`SIGN_ERROR`/`NOAUTH`/`OPENID_MISMATCH`/`RULELIMIT`/无 code/验签失败 |

- 成功态下直接信任支付数据，不逐字段校验；上表 `S_FAIL` 只由“业务码非成功”触发，“成功但缺支付数据”不作为业务分支。

- JSAPI 参数 JSON 能解析即视为拿到预期数据，不校验字段完整性（按现有口径）。
- sumapay 退款/付款的 `00001` 仍按受理中 `S_WAIT`；只有下单不适用该语义。

禁止用 `S_FAIL` 表达：

- 网络超时、连接失败
- 响应无法解析、验签失败
- 通道/系统配置错误
- 公众号/小程序获取 openid 失败、OAuth 失败
- 本地前置校验失败（参数/字段缺失等）
- 订单查单/回调中的未支付、订单不存在、明确关闭/撤销
- 任何“不确定渠道到底有没有成功”的情况

以上一律 `S_WAIT`。

### S_WAIT

- 结果未知/不确定：超时、网络、解析、验签、配置、OAuth、本地错误、未知异常。
- 订单查单/回调：所有非成功情况（未支付、不存在、关闭、撤销、参数/验签失败）。
- 退款/付款：不满足 `S_FAIL` 明确业务失败条件的一切情况。
- `S_WAIT` 不推进任何终态；订单保持 `0`，退款/付款保持 `0`，等待回调/查单/人工。

### 异常与返回值映射

| 语义 | 建单（create/lockCreate） | 退款/付款提交/查单 |
|---|---|---|
| `S_FAIL` | `return Pages.fail(...)`（或抛 `FailureException`） | 返回 `BizResult(state=S_FAIL)`（或抛 `FailureException`） |
| `S_WAIT` | 抛 `ExpectedFailureException` / `ResultUnknownException` | 返回 `BizResult(state=S_WAIT)` / `Responses.wait(...)` |
| `S_OK` | 返回成功页面（`Page/Redirect/Html/Json`） | 返回 `BizResult(state=S_OK)` |

本地/配置/OAuth 失败**不得**构造 `Pages.fail`/`FailureException`；必须走 S_WAIT。

## 5. 宿主如何处理

### 建单（create）

| 插件返回 | 宿主处理 |
|---|---|
| `Redirect(url)` | `pay_url=url`，状态 `0` |
| `Page/Html/Json`（ext 空） | 本地中转页：`pay_url=/pay/cashier/{tradeNo}`，ext 保持空，状态 `0` |
| `Page/Html/Json`（ext 非空） | 本地展示页：`pay_url=/pay/cashier/{tradeNo}`，ext 保留，状态 `0` |
| `PageOutcome.Failed`，ext 为空 | `-2` 创建失败 + result，API 返回创建失败 |
| `PageOutcome.Failed`，ext 非空 | 保持 `0`；API 按已有入口返回，页面返回错误页；记录“明确失败但已有入口”冲突，不 `-2` |
| 异常 / 超时 / 不可解析 / 配置/OAuth 失败 | `S_WAIT`：保持 `0` + result；API 返回“订单正在创建/结果未知，请稍后重试”，页面返回错误/重试页 |

- 失败判定看 ext：ext 非空说明渠道已请求并拿到数据，绝不能折回 `-2`；ext 为空才允许 `-2`。
- 成功建单一定有 `pay_url`；`Page/Html/Json` 的本地 `pay_url` 由宿主写，不需要插件写。不能用 `pay_url` 反推渠道是否请求过。
- **页面路径同样按 ext 判定**：`PageOutcome.Failed` 一律调用 `failOrder`；`status=0 且 ext 为空` → `-2` 并跳结果页，ext 非空或并发已推进 → 保持状态并返回错误页。本地 `pay_url` 不豁免。
- **`-2` 不可复活**：成功建单回执晚于终态推进（并发窗口）时，宿主拒绝写 ext 并记 WARN；插件不要尝试重试/复活。
- 重复下单复用只认 `pay_url`；pay_url 为空就是“订单正在创建”，不能用 ext 补本地支付页。

### 收银台（cashier）

- 入口固定 `/pay/cashier/{tradeNo}`，由 SDK 基类统一处理；插件不实现。
- ext 非空：还原缓存页面，不再请求渠道。
- ext 为空：重走 `create`，由插件按当前 UA/query/配置出二维码、OAuth 跳转，或兑换身份后请求渠道并写 ext。
- 页面 `S_FAIL`：`failOrder`（ext 空 → `-2`，跳结果页）；`S_WAIT`/异常：保持 `0` + result，在当前路由输出错误/重试页，保留刷新重走支付的机会。

### 订单查单 / T_PAY 回调

- 只有 `S_OK → 1`。
- `S_FAIL` 在订单查单/回调中**禁止使用**；即使返回，宿主也按 `S_WAIT` 忽略，不改状态、不写 result。
- 非成功一律 `S_WAIT`；订单保持 `0`，等待 TTL、查单或迟到成功回调。
- `-1` 只由 TTL 超时关闭产生；`-2` 只由建单明确失败产生；`-3` 只由风控产生。

### 退款 / 付款

- 有失败终态：`S_OK → 1`、`S_FAIL → -1`、`S_WAIT → 0`。
- 提交/查单/回调都写 result（最后一次处理结果）。
- `S_FAIL` 只限明确业务失败（退款失败/付款失败，或文档明确“查单不存在=失败”）；解析先行：HTTP 状态不预筛，可解析的非成功业务码按文档语义分类。

### result 写入边界

- 建单 API 与收银台页面路径的 `S_WAIT` 都写 result（最后一次失败/未知原因）；建单成功不写。
- 查单/回调只写 `S_OK` 成功结果；`S_FAIL/S_WAIT` 不写。
- 退款/付款提交/查单/回调都写 result；超时关闭不写。
- 超时关闭、查单重试耗尽、协议异常挂起、商户通知重试耗尽都属于运营性状态，**不写/不覆盖**业务 result。
- 建单 `S_WAIT` 的 result 在 `/pay/result` 等待视图的「说明」处展示。
- 商户 API（`/api/**`）始终返回标准 `ApiResponse` 信封（`code/message/timestamp`），与页面渲染是两套协议。

## 6. 如何正确使用 lockCreate

**所有“可能请求渠道并产出支付数据”的 create 路径都必须走 `Sdk.lockCreate`；不要把渠道成功页直接返回。**

```java
return Sdk.lockCreate(ctx, () -> {
    var resp = 请求渠道(...);
    // 成功：返回页面 + 响应轨迹
    return Sdk.FetchResult.of(Pages.redirect(url), resp);
    // 可解析但业务拒绝/缺支付数据：返回失败页（SDK 只写轨迹，不写 ext）
    // return Sdk.FetchResult.of(Pages.fail("渠道明确拒绝"), resp);
    // 不可解析/超时/验签失败/配置：抛 ExpectedFailureException / ResultUnknownException（S_WAIT）
});
```

`lockCreate` 的行为：

1. **先探测 ext**：已存在则直接还原页面，**不再请求渠道**（复用/幂等）。
2. 执行 fetch；成功与失败均写请求轨迹。
3. 成功载荷 → 写 ext；返回页面。
4. failed 载荷 / `FailureException` → 只写轨迹，不写 ext，还原为 `PageOutcome.Failed`。
5. `ExpectedFailureException` / `ResultUnknownException` / 未预期异常 → 只写轨迹，异常上抛（宿主归 `S_WAIT`；未预期异常记 ERROR）。
6. 并发：失败方若发现另一请求已写入 ext，直接收敛为缓存页（先写者赢）；只有失败先到且订单已终态时才不写并 WARN。

插件禁止：

- 不要直接调用 `Sdk.lockOrderExt`（除非你在实现 SDK 级高级缓存，六插件均不需要）；不要手写 ext、不要手写 pay_url。
- 不要把“渠道请求成功后的页面”绕过 `lockCreate` 直接返回（ext 不会写入，收银台会重复请求渠道）。
- 不要把本地/配置/OAuth 失败包装成 `Pages.fail`/`FailureException`（那是 S_FAIL）；用预期异常走 S_WAIT。
- 不要根据 HTTP 状态判断业务成功；先解析报文并验签（如渠道有验签），按业务码分类。
- 不要在 catch 里吞掉渠道结果后另造页面；渠道成功数据必须原样进入 `FetchResult.of`。
- 渠道返回业务错误/缺支付数据时，不得包装成成功页面；必须按业务码返回 `Pages.fail`（S_FAIL）或抛预期异常（S_WAIT）。
- 应返回中转页的流程必须返回 `Page/Html/Json`；返回 `null`/异常宿主会归 `S_WAIT`，返回 `Redirect` 会被宿主当作支付入口。
- `lockCreate` 的返回值必须原样返回；成功后不要在外层再改写成 `Failed`/异常/另一页面。
- `Redirect` URL 必须 http(s) 且 ≤1024；HTML/JSON 数据必须走 `Html`/`Json`/`Page`，不得塞进 URL。

本地页面（二维码中转页、OAuth 跳转、小程序 scheme 等，**未请求支付渠道**）可以直接返回 `Page/Redirect`，ext 保持空；收银台重入时会重走 create。若本地页面是确定性产物且希望缓存（如部分渠道的本地 HTML），也可以放进 `lockCreate`，但**绝不能**把渠道成功数据放在 `lockCreate` 外面返回。

## 7. 插件实现自检

- [ ] 渠道成功数据只在 `Sdk.lockCreate` 内返回；不手写 ext/pay_url；不直接调用 `lockOrderExt`。
- [ ] failed 载荷用 `Pages.fail`（S_FAIL），并在 `lockCreate` 内返回；不要绕过 lockCreate。
- [ ] 本地/配置/OAuth/网络/解析/验签失败抛 `ExpectedFailureException`/`ResultUnknownException`（S_WAIT），不构造 `Pages.fail`。
- [ ] **不实现 `onCashier`**：收银台由 SDK 基类固定重入 `create`；插件只需保证 `create` 对 PC/微信内/OAuth 回跳三种环境分别产出二维码/OAuth 跳转/渠道下单页。
- [ ] JSPay/JSAPI 中转到渠道请求前：返回 `Page/Html/Json`，ext 保持空；OAuth 回跳后 `create` 必须继续请求渠道并写 ext。
- [ ] 订单查单/回调：只有明确成功 `S_OK`；其余全部 `S_WAIT`，不返回 `S_FAIL`。
- [ ] 支付通知：验签通过后必须校验订单号与金额；金额缺失/非法/不符一律拒收、不推进（不得条件化跳过）。
- [ ] 退款/付款：只有渠道业务明确失败才 `S_FAIL`；查单“不存在”按渠道文档语义决定，否则 `S_WAIT`；sumapay 下单非 `00000` 一律 `S_FAIL`，退款/付款 `00001` 仍 `S_WAIT`。
- [ ] 先解析响应再分类；HTTP 状态只在无法解析/二进制空响应时就地使用；不使用 `HttpResponse.isSuccess`（已删除）。
- [ ] `lockCreate` 返回值直接透出，不二次改写；`Redirect` URL 为 http(s) 且 ≤1024。
- [ ] JSAPI 参数 JSON 能解析即视为成功，不额外校验字段完整性。
- [ ] 不按 message 文本判断结果；只用 `BizResult.state` / `PageOutcome` 类型。
- [ ] 通知/查单测试覆盖验签失败、非支付态、未知态、解析失败、订单号/金额不符、完成失败；查单不得出现异常返回 `S_OK`。

## 8. 渠道文档与报文核对

每个插件目录必须自带渠道接口抄录（`api.txt` / `api.md`），随插件源码一起维护；本指南不集中维护渠道文档索引。

### 使用注意

**文档只是佐证，实发报文才是真源。** 汇聚文档各节修订不同步，同一件事的字段表可能有三张、字段名互相错位
（退款申请应答 / 退款异步通知 / 退款查询各一张，签名顺序各不相同）。2026-10 的退款通知 `sign_error`
即由此而来：代码照旧版文档抄的字段表，网关按新版报文签名。**接入或修改任何签名相关代码前，先以线上文档
核对字段表，再用真实报文验证。**

字段拼接规则各渠道不同，勿跨渠道套用（详见各自文档的「签名规则」节）：

- **joinpay**：按文档固定字段序拼值（空值跳过），末尾拼密钥做 MD5；各表签名顺序见「签名顺序」列
- **helipay**：`&` 分隔、按参数名排序拼值（**空值也拼 `&`**），末尾拼密钥；部分接口用国密 SM3
- **alipay**：RSA2（SHA256withRSA），非 MD5 摘要；见官方开放平台文档
