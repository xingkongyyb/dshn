# DSHN 0.4.0-rc.1 真机性能基准测试报告（2026-12-02 · vivo V2352A / Android 16）

> **测试对象**：`DSHN` RC 正式签名版（`dev.dshn.app`，`versionName = 0.4.0-rc.1`，`versionCode = 40001`，v3 签名 `e01b80ce`，提交基线 `feat/rust-perf-engine` @ `dc3b450`）  
> **内置运行时**：Ubuntu `24.04.5` (`libbxroot`) · Node.js `v24.22.3` (`arm64`) · `@deepseek-ai/dsh@0.2.2-rc.5` (ACP Slim) · `pnpm@10.34.9`  
> **测试设备**：vivo V2352A（高通骁龙 8s Gen 3 / `SM8635`，8 核）· 16 GB RAM (`MemTotal: 15,653,208 kB`) · Android 16 (API 36)  
> **共存环境**：同机并装并运行 `DSHN Alpha`（`dev.dshn.app.alpha`，`0.5.0-alpha.1` / `50001`，v3 签名 `e9527f39`，`dshn-alpha://`），双包零冲突共存。  
> **测试方法**：全程经由官方 Release APK、内置终端（O2 Rust POSIX PTY）与标准 ADB 指标工具（`am start -W`、`dumpsys meminfo`、`dumpsys gfxinfo`、`logcat`）实测；临时文件均位于容器 `/tmp` 与宿主 `/data/local/tmp`，测试完成后全部清除，未修改用户数据。

---

## 1. 应用冷热启动与全链路 ACP 就绪

| 指标 | 实测结果 | 明细 / 备注 |
|---|---|---|
| **热启动（HOT × 3）** | **76.3 ms**（均值） | `78 ms` / `79 ms` / `72 ms`（桌面切回前台） |
| **冷启动（COLD × 3）** | **266.0 ms**（均值） | `277 ms` / `275 ms` / `246 ms`（`am force-stop` 后重拉至首帧） |
| **冷启 → 容器启动命令** | **+270 ms** | Run 3 `logcat`：`14:16:56.456` 主进程启动 → `+147 ms` `:runtime` 启动 → `+246 ms` UI 首帧 `Displayed` → `+270 ms` 开始执行 `dsh --profile acp`（O4 `apkFingerprint` 快速路径生效） |
| **冷启 → ACP 监听首连** | **~1.44 s**（全链路） | `14:16:56.726` 容器拉起 → `14:16:57.892` 首连端口 `:34507`，后端 Node/DSH 就绪耗时 **`1.166 s`** |
| **终端 Shell 启动（O2 Rust PTY）** | **374 ms** | 直接派生 `libbxroot-ulx.so ... /bin/bash -il`（直挂主进程子进程，无旧版 `node dshn-pty-runner.mjs` 包装进程） |

---

## 2. 进程内存占用实测

| 运行状态 | 进程 | 实测内存 | 备注 |
|---|---|---|---|
| **后台静置驻留态** | `dev.dshn.app` | **TOTAL PSS 36.1 MB**（`36,955 kB`） / RSS `183.9 MB` | Swap PSS `23.0 MB` |
| **后台静置驻留态** | `dev.dshn.app:runtime` | **TOTAL PSS 10.1 MB**（`10,386 kB`） / RSS `114.8 MB` | Swap PSS `5.8 MB` |
| **后台静置驻留态** | `libbxroot-ulx.so ... dsh --profile acp` | **VmRSS 63.0 MB**（`64,488 kB`）· 11 线程 | 系统自动压缩匿名页 |
| **冷启后前台活跃态** | `dev.dshn.app` | **TOTAL PSS 75.9 MB**（`77,744 kB`） / RSS `233.0 MB` | Graphics `43.5 MB`、Native `12.0 MB`、Dalvik `6.2 MB` |
| **冷启后前台活跃态** | `dev.dshn.app:runtime` | **TOTAL PSS 11.0 MB**（`11,229 kB`） / RSS `121.2 MB` | 极低常驻内存 |
| **冷启后前台活跃态** | `libbxroot-ulx.so ... dsh --profile acp` | **VmRSS 225.2 MB**（`230,644 kB`）· 11 线程 | `RssAnon 174.8 MB` + `RssFile 50.4 MB` |
| **O2 终端 Shell 活跃态** | `libbxroot-ulx.so ... /bin/bash -il` | **VmRSS 5.43 MB**（`5,556 kB`）· **1 线程** | `RssAnon 1.25 MB` + `RssFile 4.18 MB`（较旧版 Node PTY 包装器省 ~29 MB 与 8 线程） |

---

## 3. 容器内命令执行速度

在 RC 版终端容器内使用 Node.js 24 `process.hrtime.bigint()` 纳秒计时器连续执行外部进程（经过 `libbxroot` 路径虚拟化与动态链接器引导）：

| 命令 / 工作负载 | 样本数 | 平均耗时 | P50 | P95 | 吞吐 |
|---|---:|---:|---:|---:|---:|
| `/bin/true`（最小进程启动+退出） | 30 | **7.05 ms** | 6.06 ms | 12.18 ms | **141.9 次/s** |
| `/bin/sh -c 'exit 0'` | 20 | **10.70 ms** | 9.87 ms | 19.28 ms | **93.5 次/s** |
| `/bin/ls /opt/node24/bin` | 20 | **11.25 ms** | 10.33 ms | 21.71 ms | **88.9 次/s** |
| `/bin/echo ok` | 30 | **12.45 ms** | 11.40 ms | 24.43 ms | **80.4 次/s** |
| `/opt/node24/bin/node -e '1+1'` | 8 | **45.75 ms** | 44.75 ms | 56.05 ms | **21.9 次/s** |
| `/opt/node24/bin/dsh --version`（`0.2.2-rc.5`） | 3 | **127.62 ms** | 129.41 ms | 135.77 ms | **7.8 次/s** |
| `/opt/node24/bin/pnpm --version`（`10.34.9`） | 3 | **384.54 ms** | 323.42 ms | 522.31 ms | **2.6 次/s** |
| `/usr/bin/find` 扫描 `@deepseek-ai/dsh`（12,748 文件） | 1 | **312.9 ms** | — | — | **40,738.5 文件/s** |
| `/usr/bin/grep -rl "deepseek"` 扫全部 `.js/.mjs`（命中 533 文件） | 1 | **361.0 ms** | — | — | — |

### Node 24 V8 持久编译缓存开关对比（`NODE_COMPILE_CACHE=/root/.cache/dshn-v8`）

当前缓存目录命中 1 个非空有效缓存文件（`56.0 KB`，无 0 字节损坏）：

| CLI 命令（各跑 3 次均值） | 开启编译缓存 | 关闭编译缓存（`NODE_DISABLE_COMPILE_CACHE=1`） | 实测提速 |
|---|---:|---:|---:|
| `dsh --version` | **132.9 ms** | 139.1 ms | **+4.5%** |
| `pnpm --version` | **422.9 ms** | 488.2 ms | **+13.4%** |

---

## 4. 容器内文件读写与元数据速度

### 4.1 大文件顺序 / 随机 I/O 与真实二进制读取

| 测试项 | 耗时 | 吞吐 / IOPS | 说明 |
|---|---:|---:|---|
| 顺序写 32 MB（1 MB 块，Page Cache） | 18.4 ms | **1,740.4 MB/s** | Node `fs.writeSync` |
| 顺序写 16 MB + `fsyncSync`（同步落盘） | 26.6 ms | **602.2 MB/s** | 真实 UFS 闪存同步落盘 |
| 顺序读 32 MB（1 MB 块，热缓存） | 9.9 ms | **3,232.2 MB/s** | 容器内大块读极限 |
| 顺序读 32 MB（64 KB 块，热缓存） | 11.9 ms | **2,678.5 MB/s** | 中块顺序读 |
| 顺序读 32 MB（4 KB 块，热缓存） | 16.8 ms | **1,905.1 MB/s** | 8,192 次 `read` syscall |
| 随机读 4 KB × 2,000 次（`pread`） | 4.1 ms | **492,876 IOPS**（2.0 μs/次） | 热缓存随机读延迟 |
| 真实大二进制 `/opt/node24/bin/node`（117.7 MB）首读 / 二读 | **134.9 ms** / **68.3 ms** | **872.5 MB/s** → **1,722.5 MB/s** | 真实程序文件冷/热读 |
| 纯 CPU 参考：`crypto.createHash('sha256')` 32 MB | 17.0 ms | **1,882.5 MB/s** | ARM64 原生指令零翻译损耗 |

### 4.2 小文件批量与真实代码树遍历读取

| 测试项 | 耗时 | 速度 / 单次延迟 |
|---|---:|---:|
| 500 × 4 KB 批量创建写入（`writeFileSync`） | 15.9 ms | **31,452 files/s** |
| 500 文件批量元数据查询（`statSync`） | 8.7 ms | **57,633 ops/s**（17.4 μs/次） |
| 500 × 4 KB 批量同步读取（`readFileSync`） | 10.5 ms | **47,644 files/s**（186.1 MB/s） |
| 500 × 4 KB 批量异步并发读（`Promise.all`） | 44.1 ms | **11,330 files/s**（受 libuv 默认 4 线程池调度开销影响） |
| 500 文件批量删除（`unlinkSync`） | 9.3 ms | **53,778 files/s** |
| **真实代码树：`@deepseek-ai/dsh`（12,748 文件 · 117.97 MB）Node `readdir+stat`** | **1,763.8 ms** | **7,227 files/s**（原生 `find` 为 312.9 ms，快 5.6×） |
| **真实代码树：`@deepseek-ai/dsh`（12,748 文件 · 117.97 MB）全量 `readFileSync`** | **2,283.5 ms** | **51.7 MB/s**（平均 **0.18 ms/文件**，真实冷盘海量小文件） |

---

## 5. 容器 vs Android 宿主机原生大核对照（同口径 `sh` / `dd`）

为消除骁龙 8s Gen 3 大小核异构调度偏差（前台 `dev.dshn.app` 处于 `top-app` 大核 cgroup，而默认 `adb shell` 易落入小核），宿主机原生对照组通过 `taskset 80` 绑定 CPU7 大核进行同口径对比：

| 同口径基准项 | DSHN RC 容器内（`libbxroot`） | Android 宿主机大核原生（`taskset 80`） | 容器性能保持率 |
|---|---:|---:|---:|
| `sh` 循环执行 `true` × 30 | **170 ms**（5.67 ms/次） | **175 ms**（5.83 ms/次） | **~100%** |
| `dd` 顺序写 32 MB（1 MB 块，缓存） | **34 ms**（941 MB/s） | **29 ms**（1,103 MB/s） | **85.3%** |
| `dd` 顺序写 16 MB + `conv=fsync` | **31 ms**（516 MB/s） | **31 ms**（516 MB/s） | **100.0%** |
| `dd` 顺序读 32 MB（1 MB 块） | **20 ms**（1,600 MB/s） | **19 ms**（1,684 MB/s） | **95.0%** |
| `dd` 顺序读 32 MB（4 KB 块，8,192 次 syscall） | **25 ms**（1,280 MB/s） | **26 ms**（1,231 MB/s） | **~100%** |

> 参考：宿主机不绑大核（默认 `adb shell` 调度）时，同套 `true × 30` 耗时 `747 ms`、`dd` 32 MB 1M 读 `58 ms`、`dd` 16 MB `fsync` `82 ms`。实测证实 `libbxroot` 用户态 `LD_PRELOAD` + `ulx` 架构避免了传统 PRoot `ptrace` 每次系统调用的双重上下文切换，高频 `exec`/`read`/`fsync` 实机几乎零损耗。

---

## 6. 终端高频输出吞吐与 UI 渲染帧率（O2 Rust PTY + O3 虚拟化视口）

重置 `dumpsys gfxinfo dev.dshn.app reset` 后，在 RC 终端一次性刷出 **3,000 行**（每行 48 字节 + 换行 ≈ 147 KB 实时日志洪峰）并同步采集帧时间：

| 指标 | 实测值 | 说明 |
|---|---:|---|
| **3,000 行 PTY 输出完成耗时** | **30 ms** | **100,000 行/秒**（~4.9 MB/s 实时 PTY 流写 + ANSI 清洗 + 自动滚底） |
| **Total frames rendered** | **40 帧** | 全程流畅滚屏 |
| **Janky frames** | **1 帧（2.50%）** | `Number Missed Vsync: 0` |
| **帧耗时分位（CPU+渲染）** | P50 **8 ms** · P90 **13 ms** · P95 **15 ms** · P99 **27 ms** | P95 稳压 60 fps（16.6 ms）红线，P50 达 120 Hz 档位 |
| **GPU 帧耗时分位** | P50 **2 ms** · P90 **3 ms** · P95 **3 ms** · P99 **6 ms** | 无位图上传与绘制指令瓶颈 |

---

## 7. 结论与实测识别出的优化方向

1. **容器层已逼近原生极限**：`libbxroot` 容器内进程拉起、大块读写、4 KB 高频 syscall 及真实 `fsync` 落盘均达到宿主机大核原生的 **85%–100%**；O2 Rust 原生 POSIX PTY 与 O3 虚拟化视口在 3,000 行洪峰输出下仅 2.50% 掉帧、0 次 Vsync 丢失、终端 bash 仅占 `5.43 MB` 内存与 1 线程。
2. **后续仍有价值的优化方向**：
   - **冷盘海量小文件打开与读取**：12,748 个离散小文件全量读取为 `51.7 MB/s`（`2.28 s`），显著低于大文件冷读（`872.5 MB/s`）；Agent 侧扫描大仓库时应优先调用原生 `find` / `grep` / `rg`（比 Node 递归快 5× 以上）。
   - **重型 JS CLI 与 ACP 首启**：`dsh --profile acp` 完整冷启就绪约 `1.17 s`、活跃期 VmRSS 峰值约 `225 MB`，`pnpm` 单次冷启 `~323–423 ms`；后续可结合 `docs/reviews/2026-12-02-rc-0.4.0-rc.1.md` 中的审查项持续优化安全校验与模型清单刷新频次。
