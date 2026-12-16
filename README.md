# StarlumineTransfer 0.3.0-dev

在 Velocity 上用 Minecraft 原生 Transfer 跨节点连接。主入口复用 LimboAuth 的登录结果，远端只保存公钥、受信任身份配置和本地防重放库。认证过程无需跨区数据库或常驻连接。普通 /server 保持在当前代理内。

## 构建与验证

使用 JDK 25、PowerShell 7.3+。在 lib/ 放置以下构建依赖，或沿用本机 ../lab 的目录布局。仓库不含第三方服务端、插件、生产配置或凭据。

| 本地文件 | 测试版本 |
|---|---|
| Velocity.jar | 4.4.1-SNAPSHOT 5fd5a650-b1 |
| limboapi-1.2.0.jar | 1.2.0 |
| limboauth-1.1.14.jar | 1.1.14 |
| sqlite-jdbc-3.49.1.0.jar | Xerial 3.49.1.0 |

运行 ./test.ps1 构建 dist/StarlumineTransfer.jar 并测试配置、签名、SQLite 锁和并发消费。./build.ps1 仅构建。插件使用该 Velocity 构建提供的 SnakeYAML 和 Adventure，随插件打包 SQLite 驱动。发行前请核对依赖许可。

## 部署

1. 先备份旧配置、密钥和 used.db。升级已有安装时保留这些文件，先升级接收端，再升级主入口。只在全新安装时执行下方初始化。不要用空库覆盖已有库。
2. 主入口使用已有 Velocity 服务器列表、LimboAuth 和 LimboAPI。远端是专用 Velocity，静态 [servers] 为空且 try = []，不加载 LimboAuth。两端安装本插件及权限提供者，启用 [advanced] 下的 accepts-transfers。远端不允许其他插件添加业务路由。
3. 每台代理使用独立的 Modern Forwarding 密钥。Leaf 只监听本机，开启 Velocity 支持，online-mode 与本地代理一致。只给玩家公开代理地址。
4. 将 source-init 内 private.der 放到主入口 plugins/starluminetransfer/。将 trusted.der 和该接收端独立初始化的 used.db 放到接收端同名目录。限制私钥读取权限。启动后按下表编辑生成的文件，核对后重启。
5. 授权并测试。主入口控制台执行 lpv group default permission set starluminetransfer.target.east true，远端执行 lpv group default permission set starluminetransfer.target.main true。管理权限不附带玩家转移权。

~~~powershell
# 从本仓库运行，仅限全新节点。已有目录会拒绝覆盖。非 Windows 将分号替换为冒号。
java -cp "dist/StarlumineTransfer.jar;lib/Velocity.jar" star.Provision source source-init
java --enable-native-access=ALL-UNNAMED -cp "dist/StarlumineTransfer.jar;lib/Velocity.jar" star.Provision receiver receiver-init
~~~

## 配置与迁移

首次启动读取旧 node.properties 并生成 config.yml。已有 config.yml 不会被覆盖。首次生成 servers.yml、backends.yml 时会采用旧的 outbound、inbound.backend-port 和去程权限，此后请编辑专用文件。缺失的翻译键回退到内置语言，原文件不自动合并。模板中的 @变量@ 在首次启动时替换，不要直接复制未展开的模板。

| 文件 | 用途 | 生效方式 |
|---|---|---|
| config.yml | 角色、签发者、密钥编号、回程、等待超时 | 语言与权限可重载，其余重启 |
| servers.yml | 去程节点、权限、别名、TCP 检查、冷却与维护状态 | reload |
| routes.yml | 主入口 JOIN / FIRST_JOIN，正反权限条件、优先级与延迟 | reload |
| backends.yml | 远端本地 Leaf 列表和默认后端 | 重启 |
| security.yml | 特权账号策略、精确 UUID 映射、菜单消息来源白名单 | 重启 |
| lang/*.yml | UTF-8 MiniMessage，内置 zh_CN 和 en_US | reload |

新增目标时在主入口 servers.yml 的 servers 下追加条目。ID 对应接收端 node.target，issuer 和 key-id 两端一致。每个目标必须使用唯一 ID，不能让独立库共享同一目标身份。

~~~yaml
servers:
  ningbo:
    host: nb.example.com
    port: 25565
    aliases: 'nb,nb1'
    permission: starluminetransfer.target.ningbo
    display: '<aqua>宁波</aqua>'
    enabled: true
    maintenance: false
    backend: survival
    cooldown: 5
    check-ms: 0
~~~

backend 是签名绑定的首次落点。留空时使用远端默认后端。后续 /server 的访问权限仍由代理管理。check-ms 默认关闭，开启时只探测 TCP 连接，不检查代理后端、身份或剩余容量，DNS 解析不计入连接超时。自动路由只在普通握手后首次连接业务服时触发，跳过 Transfer 回程和本地切服。首次访问从启用 FIRST_JOIN 规则开始在 first-joins/ 下按 UUID 记录。

## 命令和接口

- /stransfer list、info <节点>、help、<节点或别名>。列表和补全按权限过滤。远端使用 /stransfer main，回程无签名，由主入口重新认证。
- /stransfer status、reload、debug、send <玩家> <节点>、sendall <节点> 分别使用 starluminetransfer.admin.<子命令>。status 与 reload 可在 config.yml 改名。批量执行分组排队，每位目标玩家必须独立满足权限和认证要求。
- Velocity 插件通过插件容器实例取得 star.TransferApi，作为可选或必需依赖声明 starluminetransfer。destinations 查询可用节点，transfer 提交请求，registerPolicy 注册同步拦截器并返回可关闭句柄。监听 TransferApi.Event 观察 REQUESTED、ISSUED、VERIFIED 和 FAILED。发送请求不代表远端已成功到达。
- 可选菜单接口默认关闭。security.yml 的 message-sources 写入可信本地后端名，重启后由当前玩家所在的后端向 starlumine:request 发送纯 ASCII 节点名，1–48 字节，无长度前缀。禁止客户端提供身份、地址或签名。请求与命令使用相同检查。

## 身份与安全边界

- 源端区分密码、注册、缓存与 Velocity 正版认证。标准离线 UUID 自动匹配。对非标准 UUID，先从主入口确认规范名称和 UUID，再在两端 security.yml 的 identities 配置相同映射。远端在 GameProfile 阶段使用映射，登录阶段仍需校验签名、名称、UUID、用途、目标、时间和一次性编号。未配置的非标准 UUID 会拒绝签发。历史存档迁移需单独核对。
- 权限和档案插件可能在 LoginEvent 前读取身份。接收端只安装经过验证的插件，避免认证完成前产生业务副作用。不能保证全网唯一在线、即时跨区撤销、背包同步或防止明文连接上的票据被抢先使用。使用同步时钟，管理员谨慎启用。
- 票据 60 秒，时钟容差 3 秒。缺失或损坏消费库时停止接收。恢复时先停止签发，等待所有旧票据失效，恢复备份或轮换密钥后再重新开放。每个新接收端独立初始化，私钥只留在主入口。

## 本地集成测试

start.ps1 和 smoke.ps1 针对独立 ../lab/{proxy,remote,lobby,normal,target} 布局。不要在生产环境运行 Probe.java 或 Flow.java。测试使用本机端口 25565/25566、协议 777、临时账号和测试私钥。Flow 假定有 lobby 和 Normal-21，主入口测试配置强制离线且认证数据隔离，已授予双向权限。运行 ./smoke.ps1 -Nodes lobby,normal,target,proxy,remote -Flow -Probe。测试结束自动关闭该脚本启动的进程。此测试不覆盖真实正版会话、1.16.5 lobby、跨地域网络或生产业务插件。
