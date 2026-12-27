# SilverPalace Coffee Android

《白银之城》咖啡工坊安卓端自动脚本（在手机上直接运行，不依赖电脑 ADB / scrcpy）。
移植自 [SilverPalace-Coffee-Mobile](https://github.com/HaotianZhu296/SilverPalace-Coffee-Mobile)（Python + scrcpy 版），Kotlin + OpenCV 原生 App。

## 功能

- **一键速刷**：自动导航（大世界 → 主菜单 → 城中动向 → 万能事务 → 咖啡工坊 → 快速移动 → 交互）并速刷 1 轮（5 杯 + 领奖）
- **峰值营业**：自动导航后进入峰值营业，跑完 1 轮并领奖
- root（su）截图 + `input` 触控：需要 **root**（Magisk 等，首次运行会弹授权）
- 屏幕适配：荣耀 NTH-AN00（2340×1080），profile 内嵌为 `honor_nthan00`
- 所有模板用 OpenCV `TM_CCOEFF_NORMED` 在 1386×638 缩放帧上匹配

## 构建

推送到 GitHub 后由 GitHub Actions 自动构建：**Actions → Build APK → 最新 run 的 artifact `silverpalace-coffee-debug`**，里面就是 `app-debug.apk`。

工作流在构建前会：
1. 下载上游仓库的 24 个 UI 模板到 `app/src/main/assets/templates/` 并复制 `rois.json`
2. 把本仓库 `extra_templates/*.b64`（`rating` / `done` / `peakstart`，帧尺度 1386×638 的 4-bit 量化 PNG）解成 PNG
3. 把 `extra_templates/peak_parts/peak_part0..3` 四段 base64 拼接后解码成 `peak.png`

## 安装 / 使用

1. 安装 `app-debug.apk`
2. 打开 App，授予 root 权限（Magisk 弹窗点允许）
3. 确保游戏停在“大世界 / 主菜单 / 城中动向”等可识别界面（或已在咖啡工坊营业菜单内）
4. 点「一键速刷」或「峰值营业」；日志区实时显示阶段、匹配分与杯数

## 目录

```
app/src/main/java/com/silverpalace/coffee/
  MainActivity.kt   界面与运行线程
  Backend.kt        root 截图 / input 触控
  Profile.kt        归一化坐标 profile
  Templates.kt      模板加载 + matchTemplate 缓存（peak 系列模板为帧尺度，不做缩放）
  Detectors.kt      配料/订单/每日列表/火候/奶泡检测
  Minigames.kt      火候定时按住 + 奶泡箭头追踪
  Navigator.kt      自动导航状态机
  StateMachine.kt   quick / peak 营业主循环
app/src/main/assets/  profile.json（合并后的 honor_nthan00）、rois.json
extra_templates/      新增模板 base64（peakstart/done/rating，帧尺度 4-bit 量化）
extra_templates/peak_parts/  peak 模板的分段 base64（0..3）
.github/workflows/android.yml
```

## 注意

- `profile.json` 里 `match_threshold=0.75`、`mix_step_match=0.70`、`daily_list.active_bar_x=[0.07,0.08]`、`engine.quick_auto_level=true` 是针对 NTH-AN00 和该账号（可见 5 关）做的适配；换手机/账号时按 Python 版 `--fast-level` 的思路调 `fastLevel`。
- 本 App 只做屏幕识别 + 触摸，不改游戏数据；结算页检测到红色“消耗”会直接停手，不会购买体力。
