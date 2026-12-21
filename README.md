# BadgeForAndroid

「电子吧唧」配套 Android 应用，由鸿蒙版「碰个头」1:1 移植，使用 Kotlin + Jetpack Compose 实现。

- 包名：`com.pengtou.badgelite`
- 最低系统：Android 8.0（API 26）
- 目标系统：Android 16（API 36）

## 功能概览

- 蓝牙扫描、配对与设备通信（传图、切图、轮播、亮度、静音、测速、设备图库、设备配网）
- 万人同频（局域网 UDP 广播 + TCP 拉图）
- 内置主题图库、本地作品收藏/搜索/重命名/批量发送
- 相册圆框裁剪、AI 生图、本地安全存储
- 应用内检查更新：启动时和「我的 → 检查更新」查询 GitHub Releases 最新版本，提供下载并调起系统安装

## 本地开发

环境要求：JDK 17+（推荐 Android Studio 自带 JBR 21）、Android SDK（`platforms/android-36.1`、`build-tools/36.1.0`）。

```bash
# 运行全部 JVM 单元测试
./gradlew testDebugUnitTest

# 构建 Debug 包
./gradlew assembleDebug
```

产物位于 `app/build/outputs/apk/debug/app-debug.apk`。

## 版本号管理

版本号唯一来源为仓库根目录的 [`version.properties`](version.properties)：

```properties
VERSION_NAME=0.1.0
VERSION_CODE=1
```

- `VERSION_NAME`：用户可见的语义化版本号（界面「我的」页底部展示）。
- `VERSION_CODE`：系统用于判断升级的整数，**只能递增**，每次发布必须 +1。
- 建议：新功能把第二位 +1（`0.1.0 -> 0.2.0`），缺陷修复把第三位 +1（`0.1.0 -> 0.1.1`）。

## 发布流程（GitHub Actions）

CI 位于 `.github/workflows/`：

- `android-release.yml`：推送 `v*` 标签（或手动触发）时自动运行单元测试、构建正式签名 Release 包、上传产物，并创建 GitHub Release 附带 APK 与 SHA-256 校验文件。常规推送 `main` 不触发构建；需要只验证不发布时，可在 Actions 页面手动触发 `Android Release` 并将 `release_tag` 留空。

### 一次性准备：签名密钥

覆盖安装要求新旧包签名一致，因此需要一个固定的发布密钥（**生成后务必妥善备份，丢失后已安装用户无法覆盖升级**）。

```bash
# 1. 生成密钥库（按提示设置密码，并记下 alias 与密码）
keytool -genkeypair -v -keystore release.jks -alias badge -keyalg RSA -keysize 2048 -validity 10000

# 2. 转为 Base64（用于填入 GitHub Secret）
base64 -w 0 release.jks
```

在 GitHub 仓库 `Settings -> Secrets and variables -> Actions` 中新增以下 Secrets：

| Secret 名称 | 内容 |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | `release.jks` 的 Base64 文本 |
| `RELEASE_KEYSTORE_PASSWORD` | 密钥库密码 |
| `RELEASE_KEY_ALIAS` | 密钥别名（如 `badge`） |
| `RELEASE_KEY_PASSWORD` | 密钥密码（与密钥库密码相同即可） |

### 每次发版

```bash
# 1. 修改 version.properties：VERSION_NAME 递增，VERSION_CODE +1
# 2. 提交版本变更
git add version.properties
git commit -m "chore: 发布 v0.1.1"
git push

# 3. 打标签并推送（标签必须与 VERSION_NAME 一致，否则 CI 会失败）
git tag -a v0.1.1 -m "修复若干问题"
git push origin v0.1.1
```

推送标签后，GitHub Actions 会自动构建并生成 Release，测试同学直接到仓库的 [Releases](../../releases) 页面下载最新 APK 覆盖安装即可。也可以在 Actions 页面手动触发 `Android Release`：

- 填写 `release_tag`（如 `v0.1.1`）时，会同时创建 Release；
- 留空则只构建并上传 Actions 产物，不创建 Release。

> 首次从之前手动安装的 Debug 包切换到正式签名包时，需要卸载旧包后重新安装一次；之后所有版本签名一致，可直接覆盖升级。

### 应用内更新

已安装应用会在启动时静默检查 `GitHub Releases` 最新版本（也可在「我的 → 检查更新」手动检查），发现 `VERSION_NAME` 更大的版本且 Release 中附有 `.apk` 资产时弹窗提示，确认后下载并调起系统安装器：

- 首次使用需在系统设置中允许本应用「安装未知应用」（`REQUEST_INSTALL_PACKAGES`），之后更新只需在安装器里确认；
- Release 资产需为 `.apk` 文件（本仓库 `Android Release` workflow 会自动上传 `BadgeForAndroid-v<版本>.apk`，并优先选择该文件）；
- 更新源地址是 `protocol/UpdateProtocol.kt` 中的 `LATEST_RELEASE_API`（当前指向 `Alzeros/BadgeForAndroid` 的 GitHub Releases）。

### 本地构建正式包（可选）

在仓库根目录创建 `keystore.properties`（已被 `.gitignore` 忽略，不会入库）：

```properties
storeFile=release.jks
storePassword=你的密钥库密码
keyAlias=badge
keyPassword=你的密钥密码
```

然后执行 `./gradlew assembleRelease`，产物位于 `app/build/outputs/apk/release/app-release.apk`。也可以通过环境变量 `RELEASE_KEYSTORE_PATH`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 注入签名信息（环境变量优先级高于 `keystore.properties`）。
