# ash

客户端侧的自动战斗（killaura）mod，Fabric 1.20.1。

## 构建与运行

- 用 IDEA 以 Gradle 项目打开本目录，等待 sync 完成。
- 运行 Gradle 任务 `build`，产物在 `build/libs/ash-1.0.0.jar`。
- 直接跑 `Minecraft Client` 运行配置也可以（Loom 已生成）。
- 本 mod **不依赖 Fabric API**，只需要 Fabric Loader。

## 使用

- 默认**按一下句号 `.` 开启，再按一下关闭**（`toggleMode=true`）。想改回长按生效就设 `toggleMode=false`。
- 改键在 `config/ash-client.properties` 里改 `keyCode`（GLFW key code，句号=46）。
- ⚠ 已经存在的配置文件里如果留着旧的 `keyCode=82`（R），它会覆盖新默认值——想换成句号就
  把这行改成 `keyCode=46`，或直接删掉这行再重启。
- 配置文件在首次启动时自动生成，之后游戏内不会热更新，**改完要重启客户端**。
- `debug=true` 时会在动作栏打印锁定/丢失目标的信息，用来验证目标筛选是否按预期工作。

## 行为设计（为什么要这样写）

| 项 | 做法 |
| --- | --- |
| 频率 | 每 tick 最多一次决策、最多一个攻击包；攻击间隔在 `attackGapMinMs~MaxMs` 间随机，再叠加 `attackGapJitterMs`，**毫秒级随机、不与 tick 对齐** |
| 武器冷却 | `waitForWeaponCooldown=true` 时等攻击条到 98% 才挥，避免"手速快但伤害低"的机器特征 |
| 转向 | `rotateToTarget=true` 时每 tick 限幅（`maxYawStepDeg`/`maxPitchStepDeg`）平滑转到目标上身，叠加缓慢漂移的手抖（±`aimJitterDeg`）；准星进入 `aimToleranceDeg` 容差才挥。当前默认值已同步为 `false` |
| **视角锁定：开还是关** | 见下方专节。当前默认 `false`（本 mod **完全不动你的相机**）；设成 `true` 是最保守的写法 |
| **击退后冻结视角** | 仅 `rotateToTarget=true` 时有效。每次挥完视角**完全不动** `aimFreezeMinMs~MaxMs`（默认 150~300ms），让怪物自己飞出准星，之后再重新获取。不做这条视角就会跟着击退轨迹走，等于锁头 |
| 包的先后顺序 | 转向写在 `Minecraft#tick` HEAD，被本 tick 的原版位置包带走；攻击包在**下一 tick** 才发，服务端永远先看到朝向再看到攻击 |
| 距离 | 从**眼睛**到目标 hitbox 最近点计算，上限硬钳死在 3.0（原版生存交互上限） |
| 视线 | 从眼睛到目标中心做 `ClipContext.Block.COLLIDER` 射线，被方块挡住就不打 |
| 目标 | 一 tick 只锁一个；丢失目标后等 `retargetDelayMs` 才重新锁；首次锁定后有 `reactionMin~MaxMs` 的人类反应延迟 |
| 换目标 | 锁定 `targetLockMs` 之后，只有当另一个目标**明显更近**（近 0.75 格以上）才切换，避免来回抖 |
| 过滤 | **只看名字白名单**；另外排除死亡/旁观/无敌/隐身/盔甲架/自己的坐骑/跨世界 |
| 状态 | 死亡、旁观、正在使用物品（吃东西/举盾）时完全不动作；开界面由 `combatWhileScreenOpen` 决定（默认 true = 照打） |
| brand | `BrandMixin` 把 `minecraft:brand` 恢复为 `vanilla`（Fabric Loader 默认改成 `fabric`） |

## 视角：转还是不转（`rotateToTarget`）

一个开关二选一，写在 `config/ash-client.properties`：

| `rotateToTarget` | 行为 | 代价 |
| --- | --- | --- |
| `true` | 攻击前把准星转到目标身上，攻击包永远有一条已经上报的朝向数据能解释它 | **和 `#goto` / `autoApproach` 抢 yaw**：移动每 tick 把视角掰向路径点，战斗每 tick 掰向怪，同一 tick 里互相覆盖，走位和输出都很难受 |
| `false`（当前默认） | **一次 `setYRot`/`setXRot` 都不写**。没人跟你抢视角，边走边打不再冲突 | 打不到不在视野方向上的东西。背后的怪够不着——这正是 `attackFovDeg` 要保证的边界 |

**为什么 `false` 也不会被原版/Paper 判死**：服务端校验 `ServerboundInteractPacket(ATTACK)` 只查**距离**（vanilla 的兜底是「离得太远」的异常处理），**不查命中射线**。所以头没转过去身位够得着的攻击，原版和 Paper 是放行的。

**替代防护：`attackFovDeg`**（当前默认 `360`，表示完整锥形角；`120` 才是前方 ±60°）。只有落在锥内的实体才能成为目标：

- 判据是**你当前真实的朝向**（vanilla 已经在位置包里上报的那条视线向量）到目标上身的夹角，跟转不转视角无关
- 目标绕到你背后 → 夹角超界 → **丢弃目标不再挥**，而不是一拳打向背后
- 当前默认就是 `360` = 取消限制，背后的怪也打；要恢复"只打身前"设成 `120`。按下开关键（默认句号 `.`）时会先警告你一句

`rotateToTarget=false` 时，`#near` 会额外输出每个实体的偏角，标 `OUT` 的就是被锥形挡掉的：

```
[ash] HIT   "僵尸" len=2  minecraft:zombie  2.1m  Zombie  off= 18deg
[ash] HIT   "僵尸" len=2  minecraft:zombie  2.6m  Zombie  off= 94deg OUT
```

**和距离/频率的关系**：关掉转视角**不影响**任何节奏上的防护——每 tick 至多一包、240~480ms 随机间隔、武器冷却、单目标锁定 `targetLockMs`、眼到 hitbox 3.0 上限、`ClipContext` 墙壁射线全部照常生效。丢弃的只有「朝向解释」这一条。

> 配套建议：逛 RPG 副本时把 `autoApproach=true` 和 `rotateToTarget=false` 一起开。这个组合里 yaw 只有一个主人（移动），战斗完全不碰它，两者不可能打架。

### `ignoreViewConstraints`：把上面这整套全都丢掉（默认 `false`）

```properties
ignoreViewConstraints=false
```

适用场景：**怪卡在方块里只露个头**。这时候 `hasLineOfSight` 打向目标中心的射线被石头挡住、`withinViewCone` 也可能判偏，引擎就认定够不着——实际上只是视角稍微抬一点就能打到，而挂机时没有人给你抬这一下。

设成 `true` 之后，**以下三项同时失效**：

| 被跳过的 | 原本做什么 |
| --- | --- |
| 瞄准写入（`aim.aimAt` / `aim.isAligned`） | 不再驱动相机，也不再要求先对准才挥 |
| 视野锥（`attackFovDeg` 与那条"绕到背后就丢目标"的判断） | 背后的怪照样选为目标 |
| 视线射线（`requireLineOfSight`） | 隔着墙的怪照样选为目标 |

**`maxReach` 不受影响**，仍是唯一的距离闸门；攻击间隔、武器冷却、单目标锁定这些节奏参数一个不动。

代价要认清楚：**人类不会隔着墙挥刀**，这是服务端最容易察觉的一档行为。所以默认 `false`。真要常驻，按你说的做法——开一整段挂机时间观察有没有被踢，稳了再留着。

开启后**按下开锁键会提示一句** `view released: swinging at anything in reach, cover included`，免得忘了它开着。`#near` 里的 `off=` 偏角列此时不再打印（反正已经不参与筛选了）。

## 聊天栏命令（# 开头）

在原版聊天栏里输入 `#` 开头的命令，**会被 `ClientPacketListener#sendChat` 的 HEAD 拦截并取消**，一个包都不会发到服务端。以 `/` 开头的是原版命令，走 `sendCommand`，完全不受影响。

| 命令 | 作用 |
| --- | --- |
| `#reload` | 重读配置 **并重置一切**（见下） |
| `#goto x y z` | 寻路走到目标点，支持 `~` 和 `~n`（如 `#goto ~10 ~ ~-5`） |
| `#goto` / `#stop` | 停止移动、清空脚本队列 |
| `#debug` | 切换 debug 开关并写回配置文件 |
| `#run D:\script.txt` | 逐行执行脚本文件；空行和 `//` 注释跳过 |
| `#wait 3000` | 脚本内延时（毫秒），配合 `#run` 用 |
| `#see <yaw> [pitch]` | **不看鼠标把视角转到指定角度**（按 `maxYawStepDeg` 限速逼近，见下方专节）；不带参数则打印当前角度 |
| `#eat` | 立刻从食物槽吃一次（不等饿，用来验证整条链路）；`#eat on\|off\|status` 是自动进食的开关与状态 |
| `#where` | 打印当前坐标和维度 |
| `#fish [on\|off]` | 开关自动钓鱼（详见下方专节） |
| `#filters` | 显示当前过滤模式与名单（用来确认配置真的读进来了） |
| `#near [半径]` | **列出周围的活体实体、它们的真实名字、以及是否命中名单**（默认 8 格） |
| `#scan clear` | 清空 `ash-entity-scan.txt` |
| `#hunt [x y z]` | **定点刷怪循环**：站着等刷新 → 爆发秒杀 → 捡掉落 → 走回原位（详见下方专节） |
| `#skill cast <1-6>` | 手动往 `hskill:cast` 发一次技能槽，回显三字节 hex；`#skill keys` / `#skill status` 看绑定 |
| `#cp` | 云拾功能键：开关、键位、手动发包、raw hex（详见下方专节） |
| `#help` | 列出命令 |

脚本示例（`D:\script.txt`）：

```
#goto 100 64 200
#wait 4000
#goto 120 64 200
```

脚本按**队列**执行，每 tick 取一行，`#wait` 期间挂起，所以能真正串起一段路线。

**反馈信息是纯客户端的。** `LocalPlayer#displayClientMessage` 的字节码只有一句 `Minecraft#getChatListener().handleSystemMessage(component, actionBar)`——走本地 `ChatListener`，没有任何 `send(Packet)`，服务端收不到 debug 输出。`#debug` 的动作栏提示、`[ash] locked XXX` 全部同理。

## 配置只在启动时读一次

**没有热重载，也没有文件轮询。** 配置在 Fabric 加载 mod 时读一次，之后唯一的触发方式是手动输入 `#reload`。原来那两个键（`configHotReload`、`configPollMs`）已经删掉。

`#reload` 不只是重读文件，而是**全量重置**。中途还在跑的东西都是按旧参数规划的，全部丢掉：

| 被重置的 | 原因 |
| --- | --- |
| 移动目标 + A* 路径 + 按住的移动键 | 旧路径是按旧参数算的 |
| `#run` 脚本队列 | 后续行假设还能移动 |
| 锁定的战斗目标 + 瞄准状态 + 所有计时器 | 旧目标是按旧 reach/冷却锁的 |
| **自动攻击开关**（回到关闭） | 重载后引擎处于确定状态，不会用半套新参数继续挥刀 |
| **自动钓鱼**（回到关闭） | 同上；正在水里的线也一并放弃 |
| **`#hunt` 循环**（回到停止） | 锚点坐标属于旧世界，新世界无家可归 |

所以流程是：改配置 → `#reload` → 按句号重新开启（钓鱼则重新 `#fish`，蹲点则重新 `#hunt`）。

## 自动钓鱼（`#fish`）

聊天栏打 `#fish` 开关（`#fish on` / `#fish off` 也能显式指定）。**开启条件是主手必须是钓竿**——只查主手，不去翻快捷栏，因为真人也只按手上的那一根。

循环是 4 个状态：

```
IDLE ──抛竿──> CASTING ──浮漂实体出现──> WAITING ──咬钩──> REELING ──收杆──> IDLE
                  │                        │
                  └─ 4s 没等到浮漂 → 退避 ─┘   └─ 线自己没了 → 重抛
```

| 环节 | 实现 |
| --- | --- |
| 抛竿 / 收杆 | 走 `MultiPlayerGameMode#useItem(player, MAIN_HAND)`，就是原版右键那条路径，发的是玩家的包 |
| 有没有线在水里 | 直接读 `Player#fishing`（public 字段）。客户端侧由 `FishingHook#setOwner → updateOwnerInfo` 赋值，可靠 |
| **咬钩判定** | 读浮漂的同步数据 `FishingHook#DATA_BITING`。服务端 `catchingFish()` 写它，客户端 `onSyncedDataUpdated()` 把它镜像进私有 `biting` 字段——所以这是服务端权威信号，不是靠浮漂运动猜的。该字段是私有的，用 `mixin/FishingHookAccessor` 的 `@Accessor` 读（已确认 remap 成 `field_23234`） |
| 反应延迟 | 咬钩后等 `fishReactionMinMs~MaxMs`（默认 180~450ms）再收杆 |
| 走神 | `fishSlowReactionChance`（默认 8%）用 `fishSlowReactionMin~MaxMs`（900~1600ms）的**迟钝反应**替代。有这个长尾分布比"永远同一个反应时间"重要得多 |
| 重抛间隔 | `fishRecastMinMs~MaxMs`（默认 800~1800ms） |
| 长歇 | `fishPauseEvery`（默认 25 条）之后停 `fishPauseMinMs~MaxMs`（4~10s）。连拉几百条不中断本身就是特征 |
| 死等 | `fishGiveUpMs`（默认 120s）没咬钩也收竿重抛 |

**会自动停下来的情况**（动作栏会给原因）：

- 主手不再是钓竿（换武器/背包整理/耐久耗尽）
- 移动控制触发了硬停（服务端传送、路径不可达、掉进水里等）
- 切换世界/退出存档、以及 `#reload`

打开任何界面、死亡、旁观只是**暂停**，回到游戏会自动续上，不算停。

抛竿时如果 4 秒内没等到浮漂实体（多半是没对着水，或者服务端拒了这次 use item），会退避 1.5 秒再试，而不是疯狂右键。

**和战斗不冲突**：钓鱼用右键，战斗用左键，两者可以同时开着。但注意 R 键开着时如果怪靠得近，你手里是钓竿，伤害会很低——建议钓鱼时把 R 关掉。

### 配置文件编码

`Properties.load(InputStream)` 是按 **ISO-8859-1** 解码的，任何中文都会变成乱码并且**静默失效**（白名单匹配不上、日志里全是 `å` 之类的方块字）。这已经修掉：

- **读**：先按 UTF-8 严格解码，失败则回退 GBK。所以文件存成 UTF-8 或 Windows ANSI 都能正确读。
- **写**：`Properties.store(Writer)` 会把所有非 ASCII 字符转义成 `\uXXXX`，落盘文件是**纯 ASCII**。任何编辑器、任何区域设置都改不坏它。
- 想确认名单在游戏里的真实内容，用 `#filters`（游戏内渲染，不受控制台编码影响）。

## 移动与寻路（客户端内实现）

**为什么不继续在 bot 里做**：bot 要自己复刻碰撞箱、台阶高度（0.6）、水/岩浆、梯子、冰面、击退和自定义方块的碰撞形状，任何一处和服务器算的不一致就是可检测的特征——你那边被踢的几次基本都出自这一类。放进客户端之后，这些全部由 `LocalPlayer#aiStep → Input#tick → travel` 用真实 BlockState 算出来，服务端收到的就是一个普通玩家的输入流。

**铁律：绝不自己发位置包。** 只改按键状态：

```
Minecraft#tick HEAD  →  设置 KeyMapping.setDown(...)
                     →  (同 tick 稍后) LocalPlayer#aiStep → Input#tick 读 options → travel 算物理
                     →  vanilla 自己发 ServerboundMovePlayer 包
```

注意 `LocalPlayer#input` 实际上是一个 `KeyboardInput`，它的 `tick()` 每 tick 都从 `mc.options` 重新推导 `forwardImpulse/leftImpulse`，**直接写 impulse 字段会被覆盖**，所以只能走 `KeyMapping#setDown`。这也是最贴近真人的做法——和真按 W 走的是同一条代码路径。

| 项 | 说明 |
| --- | --- |
| `autoApproach` | 默认 **false**。开启后，射程内没有目标时会走向最近的目标，进入 `approachStopDistance` 就停下开打 |
| 寻路 | A*（8 向 + 上 1 格 + 下 3 格），对角要求两侧都通（不切角），跳过流体与伤害方块，未加载区块当墙 |
| 预算 | `pathMaxNodes`（默认 2500），搜索在预算内没到达目标就算**不可达** |
| 重规划 | 每 `pathRepathMs` 或目标移动超过 1.5 格；2 秒没进展就跳一下重新规划 |

### 硬性中止（Safety Stops）

下面任一条件触发就**全部停下来**：松开按键、丢弃路径、清空目标，并在 3 秒内拒绝新目标（包括 `autoApproach` 重新下达的），同时清空 `#run` 脚本队列。提示走 actionbar + stderr 日志。

| 条件 | 提示 | 说明 |
| --- | --- | --- |
| 路径不可达 | `goal unreachable, closest reachable point is …` | A* 在预算内没拓展到目标块就停，**不再继续走 partial path**——你想的是"到不了就别走" |
| 目标附近无处站立 | `nowhere to stand near the goal` | `standableNear` 半径 3 内找不到可站立方块 |
| 服务器坐标重置包 | `server reset our position` | 注入 `ClientPacketListener#handleMovePlayer`（intermediary `method_11157`）。`/tp`、插件传送、以及**反作弊判定位移非法后的拉回**都走这个包。收到之后继续按键，等于在跟服务端争论"我到底在哪儿"— 那场争论本身就是移动检测要抓的东西 |
| 陷入液体 | `entered water` / `entered lava` | 游泳/气泡柱物理没建模，走下去只会产出没人能做出的运动轨迹。需**连续 0.5 秒**在液体里才触发，涉过一格小溪不会误伤 |
| 长时间无进展 | `no progress for 8s` | 原来每 2 秒只会跳一下再规划，可以无限循环；现在给了一个总上限 |
| 跌出世界底部 | `below the world floor` | `player.getY() < level.getMinBuildHeight()` |
| 切换世界 / 退出 | （无提示） | `Minecraft#setLevel` / `clearLevel` 时清空目标与路径，避免拿旧路径去查已经不存在的方块 |

开关：`abortOnUnreachable`、`stopOnServerTeleport`、`stopOnFluid`（均默认 **true**）、`abortStuckMs`（默认 8000）。一般不需要动。

> 为什么要有那 3 秒拒绝窗口：中止后如果不设冷却，战斗引擎下一 tick 就会重新下达同一个不可达目标，然后又重新规划同一条路径，形成"每 tick 一次失败 A*"的循环——日志刷屏，行为上还是一个卡住的 bot。手动 `#goto` 不受此限制，会立即解除。
| 转向 | 只控制 yaw，每 tick 限幅 `moveMaxYawStepDeg`；**pitch 不碰**，交给玩家 |
| 按键归属 | 记录"这个键是不是我们按下的"，只释放自己按下的，不会抢走你物理按住的 W |

## 索敌名单：白名单制（唯一的目标策略）

**已经删掉了 `includeHostile` / `includePassive` / `includePlayers`。** 可攻击目标**只**由名字名单决定，没有第二条路径：

- `nameFilterMode` 默认 **`WHITELIST`**
- 名单里的每一项是**大小写不敏感的子串**，同时匹配显示名和实体类型 id，所以 `slime` 和 `minecraft:slime` 都行
- **空的 `WHITELIST` = 什么都不打**（fail-closed）。配置刚生成时就是空的，按 R 会直接提示 `nameFilters is empty - nothing will be attacked`，不会误伤任何东西
- 切换成 `BLACKLIST` 时名单语义反转（用来排除 NPC / 宠物 / 召唤物）；`OFF` 表示不过滤（等于原来的"打所有"）

任何时候想知道当前生效的是什么，聊天栏打 **`#filters`**：会打印模式 + 条目数，并把名单按 60 字符一行分页列出来。

### 名单对不上怎么办：`#near`

白名单"不生效"几乎总是同一个原因——配置文件里的名字和实体上的名字**不是同一串字符**。子串匹配对大小写不敏感，但对字符本身是严格的：多一个全角空格、混进一个零宽字符、`§` 颜色码没剥干净、或者编码坏了，都匹配不上，而且**从配置文件里完全看不出来**。

`#near` 直接读活体实体的名字：

```
[ash] within 8 blocks (3):
[ash] HIT   "僵尸" len=2  minecraft:zombie  4.2m  Zombie
[ash] miss  "骷髅 弓手" len=5  minecraft:skeleton  6.1m  Skeleton
[ash] 1 of 3 match the current filter
```

`len` 是故意打印的：名字看起来对但长度不对，就是有隐藏字符。显示在游戏内，所以不受控制台编码影响。**照抄这里引号里的内容**，别照抄扫描文件。

### 怎么把 RPG 服的怪物收进名单

RPG 服的怪物通常什么类型都有，`Enemy` 接口、实体类、`class=` 全都靠不住——**按显示名字匹配最保险**。

1. `#debug` 打开 debug（`scanManualAttacks` 默认 true）。
2. 进游戏，**潜行 + 空手**，左键去打你想收录的怪物。
3. 每次命中写进 `config/ash-entity-scan.txt`：

   ```
   type=minecraft:zombie | name=Dungeon Slime | class=Zombie | hostile=true | hp=20.0
   | box=0.6x1.95 | custom=true | tags=[dungeon, elite]
   ```

   文件末尾汇总成一行"所有出现过的名字"，直接复制。
4. 粘进 `nameFilters`（逗号分隔），然后 `#reload`。
5. 回游戏用 `#near` 复核一遍——**这一步别省**，直接看 `HIT` / `miss`。

引擎自己打的不会进记录（用 `isEngineSwinging` 标志排除），所以开着自动攻击采样也不会污染数据。

> 注意 `attackInvisible` 默认 `false`：隐身实体即使名字命中也会被跳过。如果你的目标怪带隐身，单独开这个。

## 视角：`#see`（远程桌面下唯一可靠的转向）

远程桌面（RDP）里经常出现"晃动鼠标视角不动"。这不是配置问题，是原版输入链路本身被丢弃了：`MouseHandler` 把指针位移累加进 `accumulatedDX/DY`，而 `turnPlayer()` 一进来就

```java
if (!isMouseGrabbed() || !minecraft.isWindowActive()) {
    accumulatedDX = 0;
    accumulatedDY = 0;
    return;          // 偏移量被静默清零，且没有任何提示
}
```

远程会话下这两个条件随时随地不成立，累加值被清零，后面再怎么重算都救不回来——所以 ash 不碰这条链路。

**`#see <yaw> [pitch]` 绕开鼠标，直接把角度写到你想去的地方：**

- 不带参数就打印当前 `yaw / pitch`，照着改数字即可；
- `pitch` 省略则保持当前俯仰（`#see 180` = 原地转身，不改抬头）；
- **限速逼近**，每 tick 最多转 `maxYawStepDeg` / `maxPitchStepDeg`（默认 45° / 30°，和战斗瞄准同一套上限），180° 转身约 4 tick 走完，服务端收到的是一段连续旋转而不是一个突变；
- 转到就撒手，不持续占用视角。

**抢占冲突**：寻路转向（`MovementController`）和战斗瞄准（`AimController`）也是每 tick 写 `yaw`，三者不可能同时有效。`#see` 采取的是"先在手的说了算"：

| 情况 | 行为 |
| --- | --- |
| `#goto` 正在走 / 战斗已锁定目标 | 直接拒绝，回显 `cannot turn: #goto owns the camera right now` |
| 转向途中上面两者之一接管 | 立即放弃本次转向并提示，不与它抢 |

另外 `#stop`、`#reload`、切世界/断线都会取消进行中的转向。

## 自动进食（固定槽位，默认开）

挂机真正的死因不是怪，是饥饿条：站在一个谁都够不到你的高台上，战斗引擎能撑一整夜，饥饿值照样一路走到 0。

**做法刻意做得很笨**：只认一个固定槽位，不找食物、不判断手上的东西能不能吃、没有兜底槽位。

| 配置 | 默认 | 说明 |
| --- | --- | --- |
| `autoEat` | `true` | 总开关 |
| `autoEatSlot` | `8` | 快捷栏槽位，**按屏幕上的 1-9 编号** |
| `autoEatBelowFood` | `2` | 饱食度 ≤ 此值时开吃 |
| `autoEatTimeoutMs` | `8000` | 单次进食硬超时（防止槽位里其实不是食物时卡死） |

流程：饱食度触底 → 记住当前槽位 → 切到食物槽 → 按住右键吃到饱食度满 20 / 槽位吃空 / 超时 → 松开并**切回原槽位**。

几个实现上的点，都是对着 1.20.1 反编译确认过的：

- **切槽不用手工发包。** `MultiPlayerGameMode#tick()` 与 `#useItem()` 的开头都会调 `ensureHasSentCarriedItem()`，它自己比对缓存的 index 并发 `ServerboundSetCarriedItemPacket`。所以这里只写 `Inventory#selected`，切回武器也一样——下一个 tick 包自动补发，顺序还是原版的"先切物品再使用"。
- **必须一直按住右键，不能点一下。** `handleKeybinds` 里是 `keyUse.isDown() && rightClickDelay == 0 && !isUsingItem()` 才调 `startUseItem()`，而 `keyUse.isDown()` 一旦变 false 立刻 `releaseUsingItem()`——中途松手这口就白吃了。
- **"正在使用物品"不是本地状态。** `LocalPlayer#onSyncedDataUpdated` 是从服务端同步的实体 flag 里推出来的，比按键晚一个 tick 左右；持续按住正好盖住这个窗口。
- **吃的时候战斗停手。** 引擎本来在 `isUsingItem()` 变 true 后就会自己放手，但那之前的一两 tick 正是"手里已经换成食物却挥出一刀"的窗口，所以进食期间直接把 `CombatEngine` 压住（`setSuppressed`），吃饱自动解除，攻击开关本身不受影响。
- **打开 GUI 只是暂停，不是放弃。** 原版 `KeyMapping#releaseAll()` 会清掉按键，所以进食会在开背包/聊天框时停下，关掉后接着吃。
- **中途你自己切了槽位就算接管**，进食立刻结束并把槽位还给你。

没有食物时只提示一次（`hotbar slot 8 is empty - starving`），然后 30 秒后再看一眼，不做任何补救——这是设计如此，不是漏掉的功能。

## 两条插件消息通道：功能键与技能键

服务端更新后，**技能键走 `cloudpick:main` 的 type=10 已经失效**——同一个包功能键还响应，技能不触发。实测另一个客户端 mod（heiyahud）用 `hskill:cast` 发包技能正常，ash 因此按用途拆成两条独立通道：

| 用途 | 通道 | 帧 | 配置 | 门禁 |
| --- | --- | --- | --- | --- |
| 功能快捷键 | `cloudpick:main` | `0x40 + int32BE(type=10) + VarInt(len)+key + int32(0)` | `cloudPickKeys` | `cloudPick` 总闸 |
| 技能 | `hskill:cast` | `varint(0) + byte(1) + byte(slot)`（slot 1-6，如 `00 01 03`） | `skillKeys` | 只有全局 `enabled`，**不受 `cloudPick` 总闸约束** |

技能帧是 Forge SimpleChannel 风格：`00` = message id 0（SkillCastPacket），`01` = packet version 1，第三字节是槽号。三个字节，不多不少。

**`skillKeys` 的写法**：逗号分隔的按键名，A-Z / 1-9 / F1-F12，逗号里的**位置就是技能槽号**。默认 `skillKeys=R,F,G,Z,X,C` 表示 R 放 1 号技能、F 放 2 号……第 7 个及以后会被拒绝并打日志（协议只有 1-6）。物理键按下时只入队，下一 tick 统一发包，和云拾按键同一套节奏。

**验证顺序**：进服 → 按功能键确认云拾仍响应 → `#skill cast 1` 看聊天是否出现「释放技能: xxx」→ 再确认按 `skillKeys` 里的物理键也能放。三字节 hex 会由 `#skill cast` 直接回显，不用抓包。

`#cp status` / `#cp keys` 会同时显示两套配置；`#hunt status` 显示的是爆发槽号，不再是键名。

## 定点刷怪循环：`#hunt`

**场景**：某片平地的固定位置，每隔一段时间（例如 3 分钟）刷出一只怪。站桩等刷新 → 锁定爆发秒掉 → 捡掉落 → 走回原位复位视角 → 继续等下一轮。

```
#hunt           以当前站位为锚点，保持发起命令时的朝向
#hunt x y z     盯着 (x,y,z) 那个刷新点，原位不动
#hunt status    当前处于哪个阶段
#hunt off       停止
```

**五个阶段**

| 阶段 | 做什么 |
| --- | --- |
| `IDLE` | 引擎保持开启但无目标，每 tick 扫描；刷新一出，下一 tick 就被选中 |
| `ENGAGE` | 按 `huntBurstKeys` 的槽号顺序逐个往 `hskill:cast` 发单次 cast，间隔随机 |
| `LOOT` | 在击杀点 `huntLootRadius` 半径内找掉落物，由近到远逐个走去捡 |
| `RETURN` | A* 走回发令时的坐标，到位后视角复位 |
| → `IDLE` | 循环继续 |

**三个终止条件**：死亡（含进旁观）、按下任意移动键（`W/A/S/D`、空格、Shift、Ctrl）或鼠标左右键、`#hunt off` / `#stop`。换世界、断线、`#reload` 也会终止。

打开 GUI（背包、聊天框）**不算**介入，不会终止循环——所以仍然可以中途敲 `#hunt status` 看状态。

GUI 打开期间按阶段处理：

| 阶段 | 有 GUI 时 | 原因 |
| --- | --- | --- |
| `IDLE` / `ENGAGE` | 跟随 `combatWhileScreenOpen`（默认 `true` ⇒ **照常索敌、发爆发、挥刀**） | 这两个阶段只依赖战斗引擎，引擎开不开界面打由你自己定，hunt 就跟着同一条规则，不另搞一套 |
| `LOOT` / `RETURN` | **暂停** | 依赖寻路，而 `MovementController` 遇到界面一律松键，没有配置项 |

暂停期间所有超时计时同步顺延，不会出现"打开背包整理一分钟 → 归位超时 → 判定走不回去"这种误杀。`SkillCastController.castSlot()`（爆发走的就是它）不看界面，所以开着背包也能正常发爆发。

注意命令本身就是在聊天框里敲的：`#hunt` 是在 `ClientPacketListener#sendChat` 里同步拦截的，执行那一刻聊天框还开着，所以启动**不看有没有 GUI**（早期版本那句"先关掉界面"直接让 `#hunt` 永远起不来，已删）。

**注意事项**

- 三个爆发槽走的是 `hskill:cast`，和 `#skill cast` 同一条路，**不受 `cloudPick` 总闸约束，也不需要握手**。`huntBurstKeys=1,2,3` 是槽号，不是键名；旧版 `R,G,C` 这种写法会被识别为无效并打日志，不会静默发错。启动时会检查槽号列表非空，空就直接拒绝。
- 物理技能键和爆发槽是两件事：`skillKeys` 决定「按哪个键放哪个技能」，`huntBurstKeys` 决定「循环里按什么顺序放」。两者可以完全不一致。
- 拾取阶段走的是同一个 A*  walker，**它的 6 类中止条件照样生效**。某个掉落物走不到就跳过继续下一个，不会卡死；归位走不回去则终止整个循环。
- **目标必须在攻击距离内才会被选中**（`inReach` / `maxReach`）。`hunt` 不会为追怪而移动——站位靠你自己摆。想让它自动贴近就开 `autoApproach`，但那会和瞄准抢镜头，建议 `rotateToTarget=false` 搭配使用。
- **循环中途饿了会自己吃**：自动进食照常工作，吃的时候战斗停手（`CombatEngine.setSuppressed`），吃完接着打。

## 已知取舍

- 没有配置界面，也不打算加（个人使用，参数定下来就固定了）。
- 快捷键通过 GLFW 键回调边沿触发，**不注册 KeyMapping、不出现在控制菜单里**（避免截图取证）。
- 目标判定只看名字名单，不看实体类别：自定义 RPG 怪物不需要实现 `Enemy` 接口，也不需要额外的"包含被动生物"开关。
- 装载方式只解决"名字/brand"层面的可见性：Fabric 不向服务端上报 mod 列表，服务端能看到的只有 brand 与行为，**行为节奏仍然是唯一的判定面**。

## License

CC0-1.0
