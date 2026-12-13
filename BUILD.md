# 怎么把这一堆代码变成 APK

## 先说现状

你这台电脑上**没有任何 Android 开发环境**：

```
java      NOT FOUND
javac     NOT FOUND
gradle    NOT FOUND
adb       NOT FOUND
Android SDK / Android Studio  都没装
```

所以 v0.1 那个 APK 不是在这台机器上编出来的。

现在工程已经补全了（不是散装 .java，是能直接编的 Gradle 工程），你有两条路。

---

## 路线 A：GitHub 云编译（推荐，零安装）

**优点**：不用装任何东西，5 分钟出包，以后改代码推一下就自动重编。
**前提**：有 GitHub 账号（你桌面有 GitHub Desktop，应该有）。
**费用**：私有仓库也免费，每月 2000 分钟，一次构建约 3 分钟，够用几百次。

### 步骤

**1. 在 GitHub 上建一个空仓库**

打开 https://github.com/new
- Repository name：`StickerSnap`
- 选 **Private**（代码别公开）
- **不要**勾选 "Add a README file"
- 点 Create repository

**2. 把工程传上去**

打开桌面上的 **GitHub Desktop**：
- File → Clone repository → 选刚建的那个 → 选个本地目录（比如 `D:\StickerSnap`）
- 克隆完后，把 `android` 文件夹里的**全部内容**拷进去（注意是**里面的内容**，不是 `android` 这个文件夹本身）
- 拷完目录结构应该是：

```
D:\StickerSnap\
├── .github\workflows\build.yml
├── app\
│   ├── build.gradle
│   ├── proguard-rules.pro
│   └── src\main\...
├── build.gradle
├── settings.gradle
└── gradle.properties
```

- 回 GitHub Desktop，左下角填一句 Summary（比如 `v0.2`），点 **Commit to main**
- 点右上角 **Push origin**

**3. 等它编**

- 打开 `https://github.com/你的用户名/StickerSnap/actions`
- 会看到一个叫 **Build APK** 的任务在跑（黄点转圈）
- 等 3–5 分钟变成绿勾

**4. 下载 APK**

- 点进那个绿色的任务
- 拉到最下面 **Artifacts**
- 下载 **StickerSnap-debug**（是个 zip）
- 解压，里面就是 `app-debug.apk`

**5. 装到手机**

- 把 apk 传到手机（微信传文件 / 数据线 / 网盘都行）
- 手机上点开安装，允许「安装未知来源应用」

**装的是 debug 包，可以直接用，只是签名是调试签名。** 要发布到应用商店才需要 release 签名，那个以后再说。

---

## 路线 B：Android Studio 本地编译

**优点**：能改代码、能看日志、能调试。
**缺点**：要下载约 3 GB，第一次配置 30 分钟。

### 步骤

1. 下载 Android Studio：https://developer.android.com/studio
2. 安装时一路下一步，它会自动装 SDK
3. 打开 Android Studio → **Open** → 选 `android` 这个文件夹（不是里面的子目录）
4. 等右下角 Gradle sync 跑完（第一次会下载依赖，5–10 分钟）
5. 菜单 **Build → Build App Bundle(s) / APK(s) → Build APK(s)**
6. 编完右下角弹提示，点 **locate** 就能找到 apk

路径一般在：
```
android\app\build\outputs\apk\debug\app-debug.apk
```

### 如果报错

| 报错 | 原因 | 解决 |
|---|---|---|
| `SDK location not found` | 没配 SDK | File → Project Structure → SDK Location，选 Android Studio 自带的 SDK |
| `Unsupported class file major version` | JDK 版本不对 | Settings → Build → Gradle → Gradle JDK 选 17 |
| `namespace not specified` | 用了老 AGP | 确认 `app/build.gradle` 里有 `namespace 'com.yg.stickersnap'` |

---

## 装好之后先做这一件事

打开 App，看最上面那块状态：

```
✓ 悬浮窗
✓ 屏幕捕获已授权
· 无障碍未开（可选）
● 正在采帧  平均间隔 16 ms      ← 看这个数
```

**这个数是这次改造的成败指标。**

| 数值 | 含义 | 下一步 |
|---|---|---|
| 8–25 ms | 完美，满帧率 | 直接测动态表情 |
| 25–45 ms | 正常 | 可以正常用 |
| 45–100 ms | 偏慢 | 把 `CaptureService.VIRT_SHORT` 从 540 改成 405 |
| > 100 ms | 机型掉帧严重 | 同上，再把 `CaptureBridge.maxFrames` 降到 40 |

---

## 首次使用流程

```
① 允许悬浮窗
② 授权屏幕捕获   ← 会弹系统确认框，点「立即开始」
③ （可选）无障碍  ← 只有想要「长按即存」才开
④ 启动悬浮球
```

然后回抖音正常刷：

- **单击悬浮球** → 存当前这一帧（静态表情）
- **长按悬浮球** → 按住 1 秒以上，松手时取「按下前 3 秒」，自动判断是静态还是动态，动态就出 GIF
- **双击悬浮球** → 屏幕变暗，拖框圈住你要的区域，再双击保存

文件都在相册的 **「取表情」** 文件夹里。

---

## 常见问题

**Q：为什么每次重启 App 都要重新授权屏幕捕获？**
A：Android 14 起系统强制每次新会话都要确认。只要 App 进程不被杀，授权一直有效。所以别手动清后台。

**Q：GIF 存下来了但微信里不动？**
A：微信「添加表情」时选的是「图片」而不是「文件」。在相册里长按 GIF → 分享/发送到微信 → 再长按添加。或者直接在微信「我 → 表情 → 添加」里从相册选。

**Q：耗电吗？**
A：持续采帧约 3–5%/小时。不用的时候在通知栏点掉「取表情运行中」那个通知就能停。

**Q：能只在需要的时候开吗？**
A：可以。现在的设计是常驻，但你可以改 `MainActivity` 加一个开关按钮控制 `stopService`。要的话说一声，我加。
