# SilverPalace Coffee Android

《白银之城》咖啡工坊安卓端自动脚本（在手机上直接运行，不依赖电脑 ADB / scrcpy）。
由 [SilverPalace-Coffee-Mobile](https://github.com/HaotianZhu296/SilverPalace-Coffee-Mobile)（Python + scrcpy 版）移植为 Kotlin + OpenCV 的原生 App。

## 功能

- **一键速刷**：自动导航（大世界/主菜单 → 城中动向 → 万能事务 → 咖啡工坊 → 快速移动 → 交互）并速刷 1 轮（5 杯 + 领奖）
- **峰值营业**：自动导航后进入峰值营业，跑完 1 轮并领奖
- 根（su）截图 + `input` 触控：需要 **root**（Magisk 等，首次运行会弹授权）
- 屏幕适配：荣耀 NTH-AN00（2340×1080），profile 内嵌为 `honor_nthan00`
- 所有模板通过 OpenCV `TM_CCOEFF_NORMED` 在 1386×638 的缩放帧上匹配

## 构建

推送到 GitHub 后由 GitHub Actions 自动构建：**Actions → Build APK → 最新 run 的 artifact `silverpalace-coffee-debug`** 即 `app-debug.apk`。

工作流在构建前会下载上游仓库的 24 个 UI 模板，并把本仓库 `extra_templates/*.b64`（峰值营业 / 营业完成 新增的 4 个模板，4-bit 量化 PNG）解成 PNG 放进 `app/src/main/assets/templates/`。

## 安装 / 使用

1. 安装 `app-debug.apk`
2. 打开 App（授予 root 权限：Magisk 弹窗点允许）
3. 确保游戏在“大世界/主菜单/城中动向”等可识别界面（或已在咖啡工坊营业菜单内）
4. 点「一键速刷」或「峰值营业」；日志会实时显示阶段

## 目录

```
app/src/main/java/com/silverpalace/coffee/
  MainActivity.kt   界面与运行线程
  Backend.kt        root 截图 / input 触控
  Profile.kt        归一化坐标 profile
  Templates.kt      模板加载 + matchTemplate 缓存
  Detectors.kt      配料/订单/每日列表/火候/奶泡检测
  Minigames.kt      火候定时按住 + 奶泡箭头追踪
  Navigator.kt      自动导航状态机
  StateMachine.kt   quick / peak 营业主循环
app/src/main/assets/  profile.json（合并后的 honor_nthan00）、rois.json
etxra_templates/      新增模板 base64（peak/peakstart/done/rating，4-bit 量化）
.github/workflows/android.yml
```
