# v0.2 改造说明：从「单帧截屏」到「连续采帧 + GIF」

## 一句话

v0.1 用 `AccessibilityService.takeScreenshot()`，平台硬节流 333ms → 最多 3fps，动图必抖动。
v0.2 换成 `MediaProjection → VirtualDisplay → ImageReader`，持续回调满帧率，再配环形缓冲做到「点之前 3 秒也能拿到」。

---

## 新增文件（4 个）

```
app/src/main/java/com/yg/stickersnap/
  CaptureBridge.java     采集中枢，跨线程共享状态
  RingFrameBuffer.java   环形缓冲，只留最近 N 帧
  CaptureService.java    MediaProjection + ImageReader 持续采帧
  GifBuilder.java        静动判定 / 循环检测 / GIF 编码
```

## 改写文件（2 个）

```
  FloatBallService.java  三态交互：单击抓帧 / 长按取 3 秒 / 双击调选区
  StickerStore.java      增加 saveGif()，并统一 PNG / GIF 落盘
```

## 保留文件（不动）

```
  StickerA11yService.java   降级为「可选精准模式」，主链路不再依赖
  StickerLocator.java       保留，给精准模式用
  BgRemover.java            保留，去背景
  MainActivity.java         改写为授权引导页（见下）
```

---

## 数据流

```
MediaProjection（授权一次，VirtualDisplay 常驻）
        │  60fps 裸帧
        ▼
   ImageReader.onImageAvailable
        │  裁选区 → 缩到 ≤400px
        ▼
   RingFrameBuffer（默认 60 帧 / 4 秒 / 15fps 入库）
        │
        ├─ 单击 ──────────► 取最后一帧 ──► PNG
        │
        └─ 长按(松手) ────► 取前 3 秒 ──► 静动判定
                                            ├─ 静 ──► PNG
                                            └─ 动 ──► 循环检测 ──► 抽 15fps ──► GIF
```

---

## 关键参数（都在 CaptureService / CaptureBridge 里）

| 参数 | 默认 | 位置 | 说明 |
|---|---|---|---|
| `VIRT_SHORT` | 540 | CaptureService | 虚拟显示短边，越小越省电，540 够抖音表情用 |
| `MAX_SIDE` | 400 | CaptureService | 选区裁出来最大边，超过自动缩，防 OOM |
| `maxFrames` | 60 | CaptureBridge | 环形缓冲帧数上限 |
| `minIntervalMs` | 66 | CaptureBridge | 入库抽帧间隔，66ms ≈ 15fps |
| `CAPTURE_SPAN_MS` | 3000 | FloatBallService | 长按回溯时长 |
| `ANIM_THRESHOLD` | 0.008 | GifBuilder | 变化像素超过 0.8% 判为动图 |

**内存估算（300×300 选区、60 帧）：约 21 MB**，中低端机可跑。
如果爆内存，先把 `maxFrames` 降到 40，再把 `MAX_SIDE` 降到 320。

---

## 集成步骤

1. 把 4 个新文件放进 `com/yg/stickersnap/`
2. 用本目录下的 `FloatBallService.java`、`StickerStore.java`、`MainActivity.java` 覆盖旧的
3. 用本目录下的 `AndroidManifest.xml` 替换（重点是 `CaptureService` 的 `foregroundServiceType="mediaProjection"`）
4. `minSdk` 保持 30，`targetSdk` 34+
5. 编译

---

## 首启流程

```
① 允许悬浮窗
② 授权屏幕捕获  → 自动拉起 CaptureService，开始采帧
③ （可选）无障碍
④ 启动悬浮球
```

页面顶部有实时状态，会显示「平均帧间隔 xx ms」——**这就是你要的帧率诊断**。

正常值参考：
- 骁龙 7 系以上：8–20 ms（50–120fps 回调，入库被抽到 15fps）
- 中端机：20–35 ms
- 如果显示 > 100 ms，说明机型上 VirtualDisplay 掉帧严重，把 `VIRT_SHORT` 降到 405 再试

---

## 已知限制

| 限制 | 说明 | 缓解 |
|---|---|---|
| Android 14+ 每次新会话要重新授权 | 系统强制的 | VirtualDisplay 常驻不销毁，一次授权管到进程结束 |
| 持续采帧耗电 | 540×1188 约 3–5%/小时 | 设置里给「用完关掉」的开关；或降低 VIRT_SHORT |
| GIF 调色板只有 216 色 | 固定 6×6×6，编译码快、体积小 | 对表情包够用；要更好画质换成中位切分量化 |
| 长按最多回溯 3 秒 | 受缓冲大小限制 | 要更长就加 `maxFrames`，注意内存 |
| 视频画面要声音 | 本版没做 | 加 `AudioPlaybackCapture`（Android 10+） |

---

## 下一步可选

1. **视频片段导出 MP4**：`MediaCodec`(H.264) + `MediaMuxer`，约 150 行，给「视频画面」场景用
2. **Shizuku 无损档**：读抖音缓存拿原始 WebP/GIF，100% 无损
3. **选区记忆**：按包名记住不同 App 的选区
4. **GIF 画质档**：中位切分量化，体积大 30% 但颜色准
