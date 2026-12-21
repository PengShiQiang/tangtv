# 橙影TV

橙影TV 是基于 FongMi TV / WebHomeTV 二次开发的 Android 影视应用，支持点播、直播、本地视频、下载管理、WebHome 自定义首页、WebTheme、TMDB 匹配、投屏与本地 HTTP 服务等功能。

## 下载与自动发布

- 最新安装包：[GitHub Releases](https://github.com/PengShiQiang/tangtv/releases/latest)
- 推送代码到 `main` 后，GitHub Actions 自动运行回归测试、构建 `mobileArm64_v8a` APK，并发布正式 Release。
- `update-channel` 预发布保存应用内更新清单，应用内检查更新和下载更新均直接走本仓库的 GitHub Releases。
- 发布包固定使用项目原有的 debug 签名 keystore（由仓库 Secret `ANDROID_DEBUG_KEYSTORE_BASE64` 恢复），可直接覆盖安装旧版本。

## 本地构建

环境要求：

- JDK 21
- Android SDK Platform 37、Build Tools 37.0.0
- Python 3.10（Chaquo Python 运行时使用）
- Gradle Wrapper 9.5.1 / Android Gradle Plugin 9.2.1

在仓库根目录创建不提交的 `local.properties`：

```properties
sdk.dir=/path/to/android-sdk
```

构建手机端 APK：

```bash
./gradlew :app:assembleMobileArm64_v8aDebug
```

输出位置：

```text
app/build/outputs/apk/mobileArm64_v8a/debug/app-mobile-arm64_v8a-debug.apk
```

也可以直接在 GitHub Actions 页面手动运行 `Android Release` 工作流。工作流会自动完成测试、构建、发布 Release 和更新清单。

## 目录说明

- `app/`：Android 应用源码、资源与测试
- `catvod/`、`chaquo/`、`nodejs/`、`quickjs/`：应用依赖的本地模块源码
- `third_party/`：本地 Maven 依赖、Media3 等定制产物及 Native 覆盖源码
- `gradle/`、`gradlew*`、`*.gradle`：Gradle 构建配置
- `scripts/`：Native 依赖重建、图标生成与资源校验脚本
- `docs/webtheme-compatibility-matrix.md`：WebTheme 运行时兼容矩阵（单元测试夹具）
- `webhome-devkit/schemas/webtheme-v2.schema.json`：WebTheme V2 Manifest 校验 Schema（单元测试夹具）
- `.github/workflows/android-release.yml`：GitHub Actions 自动构建与发布配置

## 上游与许可

项目基于 [FongMi TV](https://github.com/FongMi/TV) / WebHomeTV 生态二次开发，上游基线记录见 `third_party/fongmi-repositories-lock.json`。项目遵循仓库内 `LICENSE.md`（GPLv3）许可协议。

本软件仅供技术学习、研究和个人测试使用，不内置、不提供任何影视内容或接口源；用户自行添加的接口、脚本与资源由使用者自行承担相应责任。