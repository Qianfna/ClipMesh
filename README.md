# ClipMesh

Windows / Android 剪贴板同步工具，提供本机历史、局域网配对与可选云端中转。作者：**Qianfan**。

- Windows **0.6.5**：原生 WPF，提供按当前用户安装的 x64 安装程序，包含 .NET 运行时。
- Android **0.6.4**（versionCode 20）：Android 12 及以上。可选开机恢复、系统回收恢复和最近任务隐藏，新选项默认关闭。
- [下载预览版](https://github.com/Qianfna/ClipMesh/releases/tag/v0.6.5)。旧版本保留在 Releases。
- 官方仓库：https://github.com/Qianfna/ClipMesh
- 隐私联系：qianfan_work@outlook.com。请勿在公开 Issue 提交凭据、配对材料或真实剪贴板。

## 安装与使用

电脑下载 `ClipMesh-0.6.5-Windows-x64-Setup.exe` 并按向导安装，无需另装 .NET。默认安装到当前用户的程序目录，提供开始菜单和卸载入口，桌面快捷方式可选，不自动修改开机启动。升级前请从系统托盘正常退出旧版。卸载只移除程序，保留 `%LOCALAPPDATA%\ClipMesh` 中的账号、配对和历史。安装包未进行代码签名，可用同一 Release 的 SHA256SUMS.txt 核对完整性。

手机安装 `ClipMesh-0.6.4-android-preview.apk`。沿用原预览签名，可覆盖升级；不要卸载或清数据。本地旧版压缩包及其启动入口保留，源码目录里的根启动脚本只在相应旧发布目录存在时适用。

首次启用前阅读隐私告知并自行选择。本机记录与局域网配对无需云端账号；在首页“局域网连接”完成设备配对，核对两端校验码后再批准。

云端为可选功能，使用邀请码注册并登录，首次设备须由原设备核对后批准。服务提供方、处理地点及数据处理说明集中在[隐私政策](PRIVACY.md)。启用云端前另行取得单独同意；拒绝仍可使用局域网。两端首次同意与云端单独同意均默认不勾选，拒绝云端仍保留本机和局域网功能。

Android受系统后台剪贴板读取限制，可使用系统分享、前台发送，或自主选择 Shizuku / 电脑ADB授权。非Root授权的有效期和重启行为受系统限制，不能保证所有机型长期后台同步。电脑授权工具可通过 `-Adb` 指定自己的ADB路径，本机示例路径不要求其他用户照搬。

普通手机从“分享 → ClipMesh”，或复制后回到首页点“发送当前剪贴板”开始；不要求 root、Shizuku 或电脑调试。配对失败保留原配置，状态区分别显示中继、安全会话、待发送和安全回执。后台设置返回时重新检查，增强捕获明确可选。详细步骤见[普通手机使用与系统限制](docs/ordinary-android.md)，可选保活见[开机恢复与最近任务隐藏](docs/background-recovery.md)。

## 0.6.0 安全升级

两端须一起升级；不与旧协议自动降级互通。旧历史与队列将迁移为本机密文，原有身份和配对材料保留并加密。升级后不要直接用旧版本读取同一数据目录；存储密钥丢失时不会静默重建或清空记录。

同步采用 Noise_XX_25519_ChaChaPoly_SHA256 独立设备会话，固定设备身份并逐条换钥；接收端验签、认证分片、防重放，在收到接收方安全回执后才移除待发送项。它不是 Signal Double Ratchet，不声称具有持续失陷情况下的安全恢复能力或第三方审计认证。

Android 锁屏后断开局域网和云端、暂停捕获及解密并销毁临时会话；确认系统解锁后自动重新握手。不另设软件密码。其他设备保留尚未确认的待发送内容；已经交付的历史或系统剪贴板不会因锁屏自动清空。

首次升级连接请在“设备安全与身份校验”核对两端身份码；可在此禁止设备。本机禁止会阻止本机与该设备的两条同步路径。云端账号退出/设备撤销和局域网配对的作用范围不同，不能将退出登录当作删除账号或远程擦除历史。

## 界面与数据

0.6.1统一手机与电脑的品牌图标和首页：依次为“局域网连接”“账号登录”两个折叠入口。账号登录点击后展开，账号、密码和邀请码采用独立悬浮标签；聚焦或填入内容后标签移到框内上方，收起账号入口时清空密码。两端保留首页、历史、设置导航。电脑历史以及 Android 0.6.2 的“全部”和“图片”分类支持等比图片预览；保留关于页署名、仓库、隐私政策、许可证和撤回入口。

历史最多最近100条、正文预算32 MiB；待发送队列最多128条、正文预算32 MiB，超限淘汰旧项。Windows默认目录为 `%LOCALAPPDATA%\ClipMesh`。本机历史、预览、队列和身份材料采用认证加密，主密钥分别由 Windows 当前用户 DPAPI 和 Android Keystore 封装；这不抵御系统或应用进程已经失陷的情形。复制敏感内容前请暂停或退出，不能依赖自动过滤。

清空本机记录不会删除系统剪贴板、其他设备副本或整个云端账号。退出登录不等于注销；删除或注销请求请使用私人邮箱。完整说明见 [隐私政策](PRIVACY.md)。

0.6.4 的保活验证来自专用 SDK 37 模拟器：实际进程死亡恢复、系统重启、任务划掉与停止边界通过；允许本应用后台时观察 183.2 秒，熄屏观察 20.36 秒。受限后台仍会被系统停止，强行停止不会被绕过。这些结果不是所有真机或整夜保活的保证，也不会增加剪贴板权限。公开验证摘要见 [docs/validation/v0.6.4.json](docs/validation/v0.6.4.json)。旧版增强权限真机的历史结果不作为本版本的真机验证。

## 源码与构建

- `windows/`：.NET 8 WPF客户端。
- `android/`：Android原生客户端。
- `relay/`：Go局域网中继及独立云中转。
- `admin-web/`：Django管理后台。
- `protocol/`：协议描述；`tests/windows/`：合成数据回归检查。

Windows 上运行以下命令（先构建隔离检查使用的中继）：

```powershell
Push-Location relay
go build -trimpath -o ../build/qa/security-060/clipmesh-relay.exe ./cmd/clipmesh-relay
Pop-Location
dotnet build windows/ClipMesh.Windows.csproj -c Release
dotnet run --project tests/windows/ClipMesh.Checks.csproj
dotnet run --project tests/startup/StartupChecks.csproj -c Release
dotnet run --project tests/security/ClipMesh.SecurityChecks.csproj -c Release
dotnet publish windows/ClipMesh.Windows.csproj -c Release -r win-x64 --self-contained true -p:DebugType=None -o 发布/v0.6.5/windows
python 工具/构建Windows自启安装包.py
```

在 `relay` 目录运行 `go test ./...`。管理后台依赖见其 `requirements.txt`。Android使用JDK17、SDK35、Gradle8.7；Windows开发环境可用 `工具/构建安卓.ps1`，或按CI中的命令构建。Windows 安装器源码在 `windows/installer/ClipMesh.nsi`，使用 NSIS 3.13；项目内的构建脚本见 `工具/构建Windows自启安装包.py`。源码不含账号、私钥、运行数据及安卓签名密钥。

云端部署需自行准备HTTPS入口、环境变量、密钥和数据卷。部署模板不是公开运行中的服务器配置。部署前应明确运营者、托管地区、实际保存期限、删除机制和依法需要的出境手续，不能以发布源码或勾选同意替代。

## 使用许可

原创部分采用个人非商业使用许可证，见 [LICENSE](LICENSE)；这是源代码可查看的限制性授权，不称为OSI开源许可证。第三方组件继续适用各自许可，见 [第三方声明](THIRD-PARTY-NOTICES.md) 和 `licenses/`。
