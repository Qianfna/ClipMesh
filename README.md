# ClipMesh

Windows / Android 剪贴板同步工具，提供本机历史、局域网配对与可选云端中转。作者：**Qianfna**。

- Windows 当前预览版：**0.5.5**，原生 WPF，需 .NET 8 Desktop Runtime。
- Android 当前源码版本：**0.5.2**，Kotlin，Android 12 及以上；本次未更新 Android 安装包或手机界面。
- 官方仓库：https://github.com/Qianfna/ClipMesh
- 隐私联系：qianfan_work@outlook.com。请勿在公开 Issue 提交凭据、配对材料或真实剪贴板。

## 安装与使用

从 GitHub Releases 下载 Windows 预览包，完整解压并保留并列的 `windows`、`relay`、`工具` 目录，运行包内 `启动ClipMesh.cmd`。本地工程也可使用根目录同名入口。已有旧版在托盘运行时，请先正常退出，再启动新版。

首次启用前阅读隐私告知并自行选择。本机记录与局域网配对无需云端账号；在首页“局域网连接”完成设备配对，核对两端校验码后再批准。

云端为可选功能，使用邀请码注册并登录，首次设备须由原设备核对后批准。默认服务器由 Instabox 托管，位于**美国**。Windows 0.5.4 使用云端前另行取得数据出境单独同意；拒绝仍可使用局域网。Android旧版本未增加此新界面，不应视为已经完成同样的告知流程。

Android受系统后台剪贴板读取限制，可使用系统分享、前台发送，或自主选择 Shizuku / 电脑ADB授权。非Root授权的有效期和重启行为受系统限制，不能保证所有机型长期后台同步。电脑授权工具可通过 `-Adb` 指定自己的ADB路径，本机示例路径不要求其他用户照搬。

## 界面与数据

0.5.5将首页调整为对齐的两列四卡片，常用操作位置一致；历史的“全部”和“图片”分类显示等比缩略图，后台按需加载，不另写缩略图缓存。损坏或失效图片显示回退提示。保留关于页署名、仓库、隐私政策、许可证和撤回入口。

历史最多最近100条、正文预算32 MiB；待发送队列最多128条、正文预算32 MiB，超限淘汰旧项。Windows默认目录为 `%LOCALAPPDATA%\ClipMesh`。本机正文与预览没有应用层加密，传输正文加密不能替代设备本地保护。复制敏感内容前请暂停或退出，不能依赖自动过滤。

清空本机记录不会删除系统剪贴板、其他设备副本或整个云端账号。退出登录不等于注销；删除或注销请求请使用私人邮箱。完整说明见 [隐私政策](PRIVACY.md)。

## 源码与构建

- `windows/`：.NET 8 WPF客户端。
- `android/`：Android原生客户端。
- `relay/`：Go局域网中继及独立云中转。
- `admin-web/`：Django管理后台。
- `protocol/`：协议描述；`tests/windows/`：合成数据回归检查。

```powershell
dotnet build windows/ClipMesh.Windows.csproj -c Release
dotnet run --project tests/windows/ClipMesh.Checks.csproj
dotnet publish windows/ClipMesh.Windows.csproj -c Release --self-contained false -o 发布/v0.5.5/windows
```

在 `relay` 目录运行 `go test ./...`。管理后台依赖见其 `requirements.txt`。Android使用JDK17、SDK35、Gradle8.7；Windows开发环境可用 `工具/构建安卓.ps1`，或按CI中的命令构建。源码不含账号、私钥、运行数据及安卓签名密钥。

云端部署需自行准备HTTPS入口、环境变量、密钥和数据卷。部署模板不是公开运行中的服务器配置。部署前应明确运营者、托管地区、实际保存期限、删除机制和依法需要的出境手续，不能以发布源码或勾选同意替代。

## 使用许可

原创部分采用与 Pulse 相同授权范围的个人非商业使用许可证，见 [LICENSE](LICENSE)；这是源代码可查看的限制性授权，不称为OSI开源许可证。第三方组件继续适用各自许可，见 [第三方声明](THIRD-PARTY-NOTICES.md) 和 `licenses/`。
