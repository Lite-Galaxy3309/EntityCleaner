# EntityCleaner — 实体清理与性能优化（Paper 1.20.1）

`/cleaner` 按分类清理生物与掉落物，支持范围、物品白名单、循环清理，
另外附带 `/cleaner optimize`（性能优化）与 `/cleaner memory`（内存释放）。

- **服务端**：Paper 1.20.1（`api-version: 1.20`）
- **构建**：Maven，产物 `target/EntityCleaner-1.0.0.jar`
- **前置**：无

---

## 指令

| 指令 | 说明 |
|---|---|
| `/cleaner` / `/cleaner clean` | 清理生物 + 掉落物（`hostile` / `neutral` / `passive` / `drop`） |
| `/cleaner hostile` | 只清敌对生物 |
| `/cleaner neutral` | 只清中立生物 |
| `/cleaner passive` | 只清被动生物（动物） |
| `/cleaner drops` | 只清掉落物 |
| `/cleaner vehicle` | 清船 / 矿车 |
| `/cleaner decor` | 清物品展示框 / 画 / 拴绳结 / 盔甲架 |
| `/cleaner other` | 清掉落方块 / TNT / 展示实体 |
| `/cleaner timer on\|off` | 开关循环清理 |
| `/cleaner optimize` | 释放区块/光照缓存等运行时开销 |
| `/cleaner memory` | 触发 GC 并回报堆占用 |
| `/cleaner status` | 查看当前配置与下次清理倒计时 |
| `/cleaner reload` | 重载配置 |

别名：`/ec`、`/clearlag`、`/ecleaner`、`/清理`。

> **默认行为只清生物和掉落物。** 船、矿车、展示框、盔甲架、掉落方块都属于玩家财物或插件挂件，
> 必须显式指定分类（或写进 `auto.categories`）才会被清理。

---

## 权限

| 节点 | 说明 |
|---|---|
| `cleaner.use` | 总权限，默认给予所有子权限 |
| `cleaner.clean` | 默认清理 |
| `cleaner.mobs` | 按分类清理生物 |
| `cleaner.items` | 按白名单清理掉落物 |
| `cleaner.timer` | 循环清理开关与参数 |
| `cleaner.optimize` | 性能优化与内存释放 |
| `cleaner.admin` | 重载与全部管理操作 |

除 `cleaner.use` 默认 op 外，各子节点默认 op。

---

## 配置

`plugins/EntityCleaner/config.yml`：

| 段 | 键 | 说明 |
|---|---|---|
| `defaults` | `radius` | 默认半径；`0` = 全图，`>0` = 以执行者为中心 |
| | `world` | 默认世界，留空 = 执行者所在世界 |
| `limits` | `max-radius` | 半径上限，超过自动收窄 |
| | `min-interval-seconds` | 循环清理的最小间隔，防止刷爆服务器 |
| | `max-entities-per-run` | 单次清理上限，`0` = 不限 |
| `auto` | `schedule` | 启动时是否自动开始循环清理 |
| | `interval-seconds` | 循环间隔 |
| | `categories` | 循环清理的分类列表，支持 `all` |
| `items` | 白名单 / 黑名单 | 掉落物清理时的物品过滤 |

---

## 实现要点

- `EntityClassifier` 把 Bukkit 实体映射到七个分类，`MobCategory` 保存分类元数据。
- `CleanerEngine` 负责按半径/世界筛选并批量 `remove()`，清理前统计每种类型的数量回报给执行者。
- `PerformanceMonitor` 采样 TPS/MSPT，`ResourceOptimizer` 做区块与光照缓存整理，
  `MemoryReleaser` 在执行 `/cleaner memory` 时计算前后堆占用差值回报。
- 循环清理用 Bukkit 调度器按 `auto.interval-seconds` 重复执行，`/cleaner timer` 即时生效。

---

## 参考项目

本插件为原创实现；机制上参考了下列成熟清理插件的行为约定：

- [LagAssist](https://www.spigotmc.org/resources/lagassist-optimize-your-server.56399/) —
  按分类清理与环境优化的功能划分。
- [Clearlag](https://www.spigotmc.org/resources/clearlag.10117/) — 循环清理与物品白名单的语义。
- [EntityLimiter](https://www.spigotmc.org/resources/entitylimiter.94737/) — 按半径限制/清理实体的做法。

工作区内配套项目：

- [Guide](https://github.com/Lite-Galaxy3309/Guide) — `CleanerHook` 把清理菜单挂进 `/guide`。
- [ServerInfo](https://github.com/Lite-Galaxy3309/ServerInfo) — 提供 TPS/硬件数据的展示方式参考。
